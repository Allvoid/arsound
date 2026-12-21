package app.revanced.extension.soundcloud.network.proxy;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * A tiny HTTP proxy on the loopback interface that forwards every connection through one manual upstream proxy.
 * <p>
 * The app's clients (OkHttp, HttpURLConnection, ExoPlayer's data sources) know how to use a plain HTTP proxy but
 * cannot all speak SOCKS5 with a password or TLS to an HTTPS proxy. They are pointed at this relay instead; it speaks
 * HTTP, HTTPS, SOCKS4a and SOCKS5 with or without authentication to the real proxy through {@link ProxyConnector}.
 * TLS to the actual sites is end to end between the client and the site: the relay only copies bytes of the tunnel.
 * <p>
 * Bound to 127.0.0.1 on a random port, so nothing outside this phone can reach it. {@link #close()} drops the
 * listener and every tunnel; the runtime does that when the proxy settings change, so no connection keeps using the
 * old proxy.
 */
public final class LocalProxyRelay implements Closeable {
    private static final String LOOPBACK = "127.0.0.1";
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int HEADER_TIMEOUT_MS = 20_000;
    private static final int MAX_CONCURRENT_CONNECTIONS = 64;

    private final ProxyConfig upstream;
    private final Consumer<String> log;
    private final Set<Socket> active = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private final Semaphore permits = new Semaphore(MAX_CONCURRENT_CONNECTIONS);
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile ServerSocket server;
    private volatile ExecutorService workers;
    private volatile Thread acceptThread;

    /**
     * @param upstream The real proxy; its switch is ignored, only its type, address and login matter.
     * @param log      Where a failed connection is explained, or null. Never receives the password.
     */
    public LocalProxyRelay(ProxyConfig upstream, Consumer<String> log) {
        if (upstream == null) throw new IllegalArgumentException("upstream == null");
        String problem = upstream.error();
        if (problem != null) throw new IllegalArgumentException("Invalid upstream proxy (" + problem + ")");
        this.upstream = upstream;
        this.log = log;
    }

    /** Starts listening; a second call does nothing. */
    public synchronized void start() throws IOException {
        if (closed.get()) throw new IOException("Relay is closed");
        if (server != null) return;
        ServerSocket listener = new ServerSocket();
        try {
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0), 128);
        } catch (IOException ex) {
            try {
                listener.close();
            } catch (IOException ignored) {
                // The bind failure is the one to report.
            }
            throw ex;
        }
        server = listener;
        // Two threads per active connection at most (handler + downlink pump), capped by permits so traffic spikes
        // cannot exhaust the app's thread budget.
        workers = new ThreadPoolExecutor(0, MAX_CONCURRENT_CONNECTIONS * 2, 30L, TimeUnit.SECONDS,
                new SynchronousQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "arsound-proxy-worker");
            thread.setDaemon(true);
            return thread;
        });
        Thread thread = new Thread(this::acceptLoop, "arsound-proxy-relay");
        thread.setDaemon(true);
        acceptThread = thread;
        thread.start();
    }

    /** The loopback port clients are pointed at. */
    public int port() {
        ServerSocket listener = server;
        if (listener == null) throw new IllegalStateException("Relay is not started");
        return listener.getLocalPort();
    }

    /** The upstream proxy this relay forwards to; two equal configs need no new relay. */
    public ProxyConfig upstream() {
        return upstream;
    }

    public boolean isRunning() {
        ServerSocket listener = server;
        return !closed.get() && listener != null && !listener.isClosed();
    }

    /** The address clients use as their HTTP proxy. */
    public InetSocketAddress address() {
        return new InetSocketAddress(LOOPBACK, port());
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        ServerSocket listener = server;
        if (listener != null) {
            try {
                listener.close();
            } catch (IOException ignored) {
                // Already gone.
            }
        }
        for (Socket socket : active) closeQuietly(socket);
        ExecutorService pool = workers;
        if (pool != null) pool.shutdownNow();
        Thread thread = acceptThread;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(1_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void acceptLoop() {
        while (!closed.get()) {
            try {
                ServerSocket listener = server;
                if (listener == null) return;
                Socket client = listener.accept();
                if (!register(client)) continue;
                ExecutorService pool = workers;
                if (pool == null) {
                    unregister(client);
                    continue;
                }
                if (!permits.tryAcquire()) {
                    try {
                        trySendError(client.getOutputStream(), 503, "Service Unavailable", "Too many concurrent proxy connections");
                    } catch (IOException ignored) {
                        // Best effort before closing.
                    }
                    unregister(client);
                    continue;
                }
                try {
                    pool.execute(() -> handle(client));
                } catch (RejectedExecutionException ex) {
                    permits.release();
                    unregister(client);
                }
            } catch (IOException ex) {
                if (closed.get()) return;
                log("Proxy relay: accept failed: " + ex);
            } catch (RuntimeException ex) {
                if (closed.get()) return;
                log("Proxy relay: accept failed: " + ex);
            }
        }
    }

    private void handle(Socket client) {
        try {
            client.setTcpNoDelay(true);
            client.setSoTimeout(HEADER_TIMEOUT_MS);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            String block = readHeaderBlock(in);
            if (block == null) return;
            String[] lines = block.split("\r?\n", -1);
            if (lines.length == 0 || lines[0].isEmpty()) {
                sendError(out, 400, "Bad Request", "Empty proxy request");
                return;
            }
            String[] first = lines[0].split(" ", 3);
            if (first.length < 3 || !first[2].toUpperCase(Locale.ROOT).startsWith("HTTP/")) {
                sendError(out, 400, "Bad Request", "Not an HTTP proxy request");
                return;
            }
            if ("CONNECT".equalsIgnoreCase(first[0])) {
                handleConnect(client, first[1], out);
            } else {
                handleForward(client, first[0], first[1], first[2], lines, out);
            }
        } catch (IOException | RuntimeException ex) {
            if (!closed.get()) log("Proxy relay: connection failed: " + shortError(ex));
        } finally {
            unregister(client);
            permits.release();
        }
    }

    private void handleConnect(Socket client, String target, OutputStream out) {
        HostPort authority = parseAuthority(target, -1);
        if (authority == null || authority.host.isEmpty()) {
            trySendError(out, 400, "Bad Request", "Bad CONNECT target");
            return;
        }
        Socket upstreamSocket = null;
        boolean established = false;
        try {
            upstreamSocket = ProxyConnector.openTunnel(upstream, authority.host, authority.port, CONNECT_TIMEOUT_MS);
            if (!register(upstreamSocket)) return;
            upstreamSocket.setTcpNoDelay(true);
            client.setSoTimeout(0);
            upstreamSocket.setSoTimeout(0);
            out.write("HTTP/1.1 200 Connection Established\r\nProxy-Agent: Arsound\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            established = true;
            tunnel(client, upstreamSocket);
        } catch (IOException | RuntimeException ex) {
            if (!established) trySendError(out, 502, "Bad Gateway", describe(ex));
            else log("Proxy relay: tunnel failed: " + shortError(ex));
        } finally {
            if (upstreamSocket != null) unregister(upstreamSocket);
        }
    }

    private void handleForward(Socket client, String method, String target, String version, String[] lines, OutputStream out) {
        ForwardTarget forward = parseForwardTarget(target, lines);
        if (forward == null) {
            trySendError(out, 400, "Bad Request", "Bad forward proxy target");
            return;
        }
        boolean viaHttpProxy = upstream.type == ProxyType.HTTP || upstream.type == ProxyType.HTTPS;
        Socket upstreamSocket = null;
        boolean established = false;
        try {
            if (viaHttpProxy) {
                upstreamSocket = ProxyConnector.openProxyConnection(upstream, CONNECT_TIMEOUT_MS);
            } else {
                upstreamSocket = ProxyConnector.openTunnel(upstream, forward.host, forward.port, CONNECT_TIMEOUT_MS);
            }
            if (!register(upstreamSocket)) return;
            upstreamSocket.setTcpNoDelay(true);
            String requestLineTarget = viaHttpProxy ? forward.absoluteTarget : forward.originForm;
            String forwarded = buildForwardRequest(lines, method, version, requestLineTarget, upstream, viaHttpProxy);
            OutputStream upstreamOut = upstreamSocket.getOutputStream();
            upstreamOut.write(forwarded.getBytes(StandardCharsets.ISO_8859_1));
            upstreamOut.flush();
            client.setSoTimeout(0);
            upstreamSocket.setSoTimeout(0);
            established = true;
            tunnel(client, upstreamSocket);
        } catch (IOException | RuntimeException ex) {
            if (!established) trySendError(out, 502, "Bad Gateway", describe(ex));
            else log("Proxy relay: forward failed: " + shortError(ex));
        } finally {
            if (upstreamSocket != null) unregister(upstreamSocket);
        }
    }

    /**
     * The request as it goes to the upstream HTTP proxy (absolute form, with our Proxy-Authorization) or to the
     * origin reached through SOCKS (origin form). The local hop, CONNECT tunnels and the keep-alive of each proxied
     * request are replaced by one exchange per upstream connection.
     */
    private static String buildForwardRequest(String[] lines, String method, String version, String target,
                                              ProxyConfig upstream, boolean viaHttpProxy) {
        StringBuilder request = new StringBuilder();
        request.append(method).append(' ').append(target).append(' ').append(version).append("\r\n");
        boolean upgrade = false;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            if ("proxy-authorization".equals(name) || "proxy-connection".equals(name) || "keep-alive".equals(name)) {
                continue;
            }
            if ("connection".equals(name)) {
                if (line.substring(colon + 1).toLowerCase(Locale.ROOT).contains("upgrade")) upgrade = true;
                continue;
            }
            request.append(line).append("\r\n");
        }
        if (viaHttpProxy) ProxyConnector.appendProxyAuthorization(request, upstream);
        request.append(upgrade ? "Connection: Upgrade\r\n" : "Connection: close\r\n");
        request.append("\r\n");
        return request.toString();
    }

    /**
     * Copies both directions of an established tunnel, preserving TCP half-close: a clean EOF from one side only
     * shuts down output on the other side so an in-flight response can still finish, while an error closes both.
     */
    private void tunnel(Socket client, Socket upstreamSocket) {
        AtomicBoolean ended = new AtomicBoolean();
        Runnable closeBoth = () -> {
            if (ended.compareAndSet(false, true)) {
                closeQuietly(client);
                closeQuietly(upstreamSocket);
            }
        };
        ExecutorService pool = workers;
        Future<?> back;
        if (pool == null) {
            closeBoth.run();
            return;
        }
        try {
            back = pool.submit(() -> pump(upstreamSocket, client, closeBoth));
        } catch (RejectedExecutionException ex) {
            closeBoth.run();
            return;
        }
        boolean cleanUp = false;
        try {
            cleanUp = pump(client, upstreamSocket, closeBoth);
            if (cleanUp) {
                // Client finished sending (e.g. half-closed after request); let the upstream finish sending its reply.
                try {
                    back.get();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException ignored) {
                    // Handled inside pump.
                }
            }
        } finally {
            closeBoth.run();
            if (!cleanUp) {
                try {
                    back.get(1_000, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException | TimeoutException ignored) {
                    back.cancel(true);
                }
            }
        }
    }

    /** @return True on a clean EOF (output half-closed); false if the pump ended with an error. */
    private static boolean pump(Socket from, Socket to, Runnable onError) {
        byte[] buffer = new byte[16 * 1024];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            while (true) {
                int read = in.read(buffer);
                if (read < 0) {
                    shutdownOutputQuietly(to);
                    return true;
                }
                out.write(buffer, 0, read);
                out.flush();
            }
        } catch (IOException | RuntimeException ignored) {
            onError.run();
            return false;
        }
    }

    private static void shutdownOutputQuietly(Socket socket) {
        if (socket == null || socket.isClosed() || socket.isOutputShutdown()) return;
        try {
            socket.shutdownOutput();
        } catch (IOException | RuntimeException ignored) {
            // SSLSocket throws UnsupportedOperationException on shutdownOutput; the final close handles teardown.
        }
    }

    private boolean register(Socket socket) {
        active.add(socket);
        if (closed.get()) {
            unregister(socket);
            return false;
        }
        return true;
    }

    private void unregister(Socket socket) {
        active.remove(socket);
        closeQuietly(socket);
    }

    /** Reads the request line and all headers, one byte at a time so not one byte of the body is consumed. */
    private static String readHeaderBlock(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(512);
        int b;
        while ((b = in.read()) != -1) {
            bytes.write(b);
            if (bytes.size() > MAX_HEADER_BYTES) throw new IOException("Proxy request headers are too large");
            if (b == '\n') {
                byte[] data = bytes.toByteArray();
                int n = data.length;
                if ((n >= 4 && data[n - 4] == '\r' && data[n - 3] == '\n' && data[n - 2] == '\r' && data[n - 1] == '\n')
                        || (n >= 2 && data[n - 2] == '\n' && data[n - 1] == '\n')) {
                    return new String(data, StandardCharsets.ISO_8859_1);
                }
            }
        }
        if (bytes.size() == 0) return null;
        throw new IOException("Connection closed in the middle of the proxy request headers");
    }

    private static final class HostPort {
        final String host;
        final int port;

        HostPort(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    private static HostPort parseAuthority(String authority, int defaultPort) {
        if (authority == null) return null;
        String value = authority.trim();
        int at = value.lastIndexOf('@');
        if (at >= 0) value = value.substring(at + 1);
        if (value.isEmpty()) return null;
        String host;
        int port = defaultPort;
        if (value.charAt(0) == '[') {
            int end = value.indexOf(']');
            if (end < 0) return null;
            host = value.substring(1, end);
            String rest = value.substring(end + 1);
            if (!rest.isEmpty()) {
                if (rest.charAt(0) != ':') return null;
                Integer parsed = parsePort(rest.substring(1));
                if (parsed == null) return null;
                port = parsed;
            }
        } else {
            int colon = value.lastIndexOf(':');
            if (colon >= 0) {
                if (value.indexOf(':') != colon) return null;
                host = value.substring(0, colon);
                Integer parsed = parsePort(value.substring(colon + 1));
                if (parsed == null) return null;
                port = parsed;
            } else {
                host = value;
            }
        }
        if (host.isEmpty() || port < 1 || port > 65535) return null;
        return new HostPort(host, port);
    }

    private static Integer parsePort(String text) {
        if (text == null || text.isEmpty() || text.length() > 5) return null;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static final class ForwardTarget {
        final String host;
        final int port;
        final String originForm;
        final String absoluteTarget;

        ForwardTarget(String host, int port, String originForm, String absoluteTarget) {
            this.host = host;
            this.port = port;
            this.originForm = originForm;
            this.absoluteTarget = absoluteTarget;
        }
    }

    private static ForwardTarget parseForwardTarget(String target, String[] lines) {
        if (target == null || target.isEmpty()) return null;
        if (target.charAt(0) == '/') {
            String hostHeader = headerValue(lines, "host");
            if (hostHeader == null) return null;
            HostPort host = parseAuthority(hostHeader, 80);
            if (host == null) return null;
            return new ForwardTarget(host.host, host.port, target, "http://" + hostHeader + target);
        }
        int schemeEnd = target.indexOf("://");
        if (schemeEnd <= 0) return null;
        String scheme = target.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        int defaultPort;
        if ("http".equals(scheme)) defaultPort = 80;
        else if ("https".equals(scheme)) defaultPort = 443;
        else return null;
        int authorityStart = schemeEnd + 3;
        int pathStart = target.length();
        for (int i = authorityStart; i < target.length(); i++) {
            char c = target.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                pathStart = i;
                break;
            }
        }
        String authority = target.substring(authorityStart, pathStart);
        HostPort host = parseAuthority(authority, defaultPort);
        if (host == null) return null;
        String rest = target.substring(pathStart);
        int hash = rest.indexOf('#');
        if (hash >= 0) rest = rest.substring(0, hash);
        String originForm = rest.isEmpty() ? "/" : (rest.charAt(0) == '?' ? "/" + rest : rest);
        return new ForwardTarget(host.host, host.port, originForm, target);
    }

    private static String headerValue(String[] lines, String wanted) {
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            if (lines[i].substring(0, colon).trim().equalsIgnoreCase(wanted)) {
                return lines[i].substring(colon + 1).trim();
            }
        }
        return null;
    }

    private static void trySendError(OutputStream out, int code, String reason, String message) {
        try {
            sendError(out, code, reason, message);
        } catch (IOException ignored) {
            // The client closed its end already.
        }
    }

    private static void sendError(OutputStream out, int code, String reason, String message) throws IOException {
        byte[] body = ("Arsound proxy: " + message + "\n").getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n"
                + "Proxy-Agent: Arsound\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    /** A short reason for the client's error page; never includes request headers or credentials. */
    private static String describe(Exception ex) {
        if (ex instanceof ProxyConnector.ProxyAuthException) return "proxy authentication failed";
        if (ex instanceof SocketTimeoutException) return "upstream proxy timed out";
        if (ex instanceof UnknownHostException) return "proxy host not found";
        if (ex instanceof ProxyConnector.ProxyException) return ex.getMessage() == null ? "proxy error" : ex.getMessage();
        String message = ex.getMessage();
        if (message == null || message.isEmpty()) return ex.getClass().getSimpleName();
        return message.length() > 160 ? message.substring(0, 160) : message;
    }

    private static String shortError(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isEmpty()) return ex.getClass().getSimpleName();
        String clean = message.replace('\r', ' ').replace('\n', ' ');
        return ex.getClass().getSimpleName() + ": " + (clean.length() > 160 ? clean.substring(0, 160) : clean);
    }

    private void log(String message) {
        if (log == null) return;
        try {
            log.accept(message);
        } catch (RuntimeException ignored) {
            // A logging sink that fails must not take the relay down.
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException | RuntimeException ignored) {
            // Already closed.
        }
    }
}
