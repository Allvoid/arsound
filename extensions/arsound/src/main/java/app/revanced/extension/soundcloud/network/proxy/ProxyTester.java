package app.revanced.extension.soundcloud.network.proxy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Checks a manual proxy by opening the same kind of tunnel the app uses and fetching a small page over TLS through
 * it. The page is Cloudflare's trace, which also names the address and country the site sees, so the settings can
 * say not only "the proxy answers" but which exit the traffic actually takes.
 * <p>
 * Blocks the calling thread (network timeouts of twelve seconds at most); the settings call it off the main thread.
 * The checks are split into stages so the UI can tell a wrong login from an unreachable proxy and from a proxy that
 * works but cannot open the check site.
 */
public final class ProxyTester {
    public enum Stage {
        /** The tunnel was opened, the check page was fetched over TLS and answered 200. */
        OK,
        /** The proxy's host or port could not be reached, or did not answer in time. */
        PROXY_UNREACHABLE,
        /** The proxy asked for a login and did not accept the one given. */
        PROXY_AUTH,
        /** The proxy answered, but refused the tunnel or spoke the protocol wrongly. */
        PROXY_ERROR,
        /** The proxy tunnel is up, but the check page did not load through it. */
        TARGET_ERROR
    }

    public static final class Result {
        public final Stage stage;
        public final long elapsedMs;
        /** The address Cloudflare saw, or "" when the check did not get that far. */
        public final String exitIp;
        /** The two-letter country Cloudflare reported, or "". */
        public final String country;
        /** A short technical reason for a failure, or "" on success. */
        public final String detail;

        Result(Stage stage, long elapsedMs, String exitIp, String country, String detail) {
            this.stage = stage;
            this.elapsedMs = elapsedMs;
            this.exitIp = exitIp == null ? "" : exitIp;
            this.country = country == null ? "" : country;
            this.detail = detail == null ? "" : detail;
        }

        public boolean isOk() {
            return stage == Stage.OK;
        }
    }

    public static final String CHECK_HOST = "www.cloudflare.com";
    public static final int CHECK_PORT = 443;
    public static final String CHECK_PATH = "/cdn-cgi/trace";
    public static final int CHECK_TIMEOUT_MS = 12_000;
    private static final int MAX_BODY = 64 * 1024;

    private ProxyTester() {
    }

    /** Checks the proxy described by {@code config}, whether or not its settings switch is on. */
    public static Result check(ProxyConfig config) {
        return check(config, CHECK_HOST, CHECK_PORT, CHECK_PATH, CHECK_TIMEOUT_MS);
    }

    /** The same for another TLS site; package-private for tests and future checks. */
    static Result check(ProxyConfig config, String host, int port, String path, int timeoutMs) {
        long started = System.nanoTime();
        if (config == null) return failure(Stage.PROXY_ERROR, started, "", "", "invalid configuration");
        String problem = config.error();
        if (problem != null) return failure(Stage.PROXY_ERROR, started, "", "", "invalid configuration (" + problem + ")");

        Socket socket = null;
        boolean tunnelReady = false;
        try {
            socket = ProxyConnector.openTunnel(config, host, port, timeoutMs);
            tunnelReady = true;
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket tls = (SSLSocket) factory.createSocket(socket, host, port, true);
            socket = tls;
            tls.setSoTimeout(timeoutMs);
            // Verify the check site's certificate and host name inside the handshake, as HTTPS requires.
            SSLParameters parameters = tls.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            tls.setSSLParameters(parameters);
            tls.startHandshake();
            OutputStream out = tls.getOutputStream();
            String request = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + host + "\r\n"
                    + "User-Agent: Arsound-proxy-check\r\n"
                    + "Accept: text/plain\r\n"
                    + "Accept-Encoding: identity\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            InputStream in = tls.getInputStream();
            String statusLine = ProxyConnector.readLine(in, 8 * 1024);
            if (statusLine == null) throw new IOException("The check site closed the connection without an answer");
            int status = statusOf(statusLine);
            Map<String, String> headers = readHeaders(in);
            if (status != 200) {
                return failure(Stage.TARGET_ERROR, started, "", "", "check site answered " + statusLine.trim());
            }
            byte[] body = readBody(in, headers);
            String text = new String(body, StandardCharsets.UTF_8);
            String ip = traceValue(text, "ip");
            String country = traceValue(text, "loc");
            return new Result(Stage.OK, elapsedMs(started), ip, country, "");
        } catch (ProxyConnector.ProxyAuthException ex) {
            return failure(Stage.PROXY_AUTH, started, "", "", shortDetail(ex));
        } catch (ProxyConnector.ProxyException ex) {
            return failure(Stage.PROXY_ERROR, started, "", "", shortDetail(ex));
        } catch (SocketTimeoutException ex) {
            return failure(tunnelReady ? Stage.TARGET_ERROR : Stage.PROXY_UNREACHABLE, started, "", "", "timed out");
        } catch (UnknownHostException | ConnectException | NoRouteToHostException ex) {
            return failure(tunnelReady ? Stage.TARGET_ERROR : Stage.PROXY_UNREACHABLE, started, "", "", shortDetail(ex));
        } catch (SSLPeerUnverifiedException ex) {
            return failure(tunnelReady ? Stage.TARGET_ERROR : Stage.PROXY_ERROR, started, "", "", shortDetail(ex));
        } catch (SSLException ex) {
            return failure(tunnelReady ? Stage.TARGET_ERROR : Stage.PROXY_ERROR, started, "", "", shortDetail(ex));
        } catch (IOException ex) {
            Stage stage = tunnelReady ? Stage.TARGET_ERROR : Stage.PROXY_UNREACHABLE;
            // A proxy that accepted TCP and then broke the protocol is a proxy error, not an unreachable host.
            if (!tunnelReady && ex.getClass() == IOException.class) stage = Stage.PROXY_ERROR;
            return failure(stage, started, "", "", shortDetail(ex));
        } catch (RuntimeException ex) {
            return failure(tunnelReady ? Stage.TARGET_ERROR : Stage.PROXY_ERROR, started, "", "", shortDetail(ex));
        } finally {
            ProxyConnector.closeQuietly(socket);
        }
    }

    private static Result failure(Stage stage, long started, String ip, String country, String detail) {
        return new Result(stage, elapsedMs(started), ip, country, detail);
    }

    private static long elapsedMs(long startedNanos) {
        return Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000);
    }

    private static String shortDetail(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.trim().isEmpty()) return ex.getClass().getSimpleName();
        String clean = message.replace('\r', ' ').replace('\n', ' ');
        return clean.length() > 180 ? clean.substring(0, 180) : clean;
    }

    private static int statusOf(String line) throws IOException {
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 2 || !parts[0].toUpperCase(Locale.ROOT).startsWith("HTTP/") || parts[1].length() != 3) {
            throw new IOException("Unexpected answer of the check site");
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException ex) {
            throw new IOException("Unexpected answer of the check site");
        }
    }

    private static Map<String, String> readHeaders(InputStream in) throws IOException {
        Map<String, String> headers = new HashMap<>();
        int total = 0;
        for (int i = 0; i < 256; i++) {
            String line = ProxyConnector.readLine(in, 16 * 1024);
            if (line == null) throw new IOException("The connection closed in the headers of the check site");
            if (line.isEmpty()) return headers;
            total += line.length();
            if (total > MAX_BODY) throw new IOException("Too many headers from the check site");
            int colon = line.indexOf(':');
            if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
        }
        throw new IOException("Too many headers from the check site");
    }

    private static byte[] readBody(InputStream in, Map<String, String> headers) throws IOException {
        String encoding = headers.get("transfer-encoding");
        if (encoding != null && encoding.toLowerCase(Locale.ROOT).contains("chunked")) return readChunked(in);
        String lengthText = headers.get("content-length");
        if (lengthText != null) {
            int length;
            try {
                length = Integer.parseInt(lengthText.trim());
            } catch (NumberFormatException ex) {
                throw new IOException("Bad Content-Length from the check site");
            }
            if (length < 0 || length > MAX_BODY) throw new IOException("The check page is too large");
            return readExactly(in, length);
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int read; (read = in.read(buffer)) > 0; ) {
            if (body.size() + read > MAX_BODY) throw new IOException("The check page is too large");
            body.write(buffer, 0, read);
        }
        return body.toByteArray();
    }

    private static byte[] readExactly(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read < 0) throw new IOException("The check page ended early");
            offset += read;
        }
        return data;
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        while (true) {
            String line = ProxyConnector.readLine(in, 1024);
            if (line == null) throw new IOException("The check page ended early");
            int semicolon = line.indexOf(';');
            String hex = (semicolon >= 0 ? line.substring(0, semicolon) : line).trim();
            int size;
            try {
                size = Integer.parseInt(hex, 16);
            } catch (NumberFormatException ex) {
                throw new IOException("Bad chunk size in the check page");
            }
            if (size < 0 || body.size() + size > MAX_BODY) throw new IOException("The check page is too large");
            if (size == 0) break;
            body.write(readExactly(in, size));
            ProxyConnector.readLine(in, 16);
        }
        return body.toByteArray();
    }

    /** The value after {@code key=} in a Cloudflare trace, or "". */
    static String traceValue(String trace, String key) {
        if (trace == null) return "";
        String prefix = key + "=";
        for (String line : trace.split("\r?\n")) {
            if (line.startsWith(prefix)) return line.substring(prefix.length()).trim();
        }
        return "";
    }
}
