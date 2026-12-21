package app.revanced.extension.soundcloud.network.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/** A one-connection proxy or target on the loopback interface, for the protocol tests. */
final class TestProxyServer implements AutoCloseable {
    interface Handler {
        void handle(Socket socket) throws Exception;
    }

    private final ServerSocket server;
    private final Thread thread;
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private volatile boolean closing;

    TestProxyServer(Handler handler) throws IOException {
        server = new ServerSocket(0, 1, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
        thread = new Thread(() -> {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(4_000);
                handler.handle(socket);
            } catch (SocketException ex) {
                if (!closing) failure.set(ex);
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                try {
                    server.close();
                } catch (IOException ignored) {
                    // Done with the listener.
                }
            }
        }, "test-proxy-server");
        thread.setDaemon(true);
        thread.start();
    }

    int port() {
        return server.getLocalPort();
    }

    /** Waits for the handler and rethrows what it failed on, so an assertion inside it fails the test. */
    void await() throws Exception {
        thread.join(6_000);
        if (thread.isAlive()) throw new AssertionError("Test proxy server did not finish");
        Throwable problem = failure.get();
        if (problem == null) return;
        if (problem instanceof Exception) throw (Exception) problem;
        if (problem instanceof Error) throw (Error) problem;
        throw new AssertionError(problem);
    }

    @Override
    public void close() throws Exception {
        closing = true;
        try {
            server.close();
        } catch (IOException ignored) {
            // Already closed.
        }
        thread.join(2_000);
        Throwable problem = failure.get();
        if (problem instanceof Error) throw (Error) problem;
        if (problem instanceof Exception) throw (Exception) problem;
    }

    /** Reads a request head byte by byte, so no body or tunnel bytes are taken with it. */
    static String readHeaderBlock(InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        String line;
        while ((line = ProxyConnector.readLine(in, 16 * 1024)) != null) {
            text.append(line).append("\r\n");
            if (line.isEmpty()) return text.toString();
            if (text.length() > 64 * 1024) throw new IOException("Headers too large");
        }
        throw new IOException("Connection ended in headers");
    }

    /** Echoes one line back, for a tunnel that passed the proxy. */
    static void echo(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        OutputStream out = socket.getOutputStream();
        byte[] buffer = new byte[256];
        int read = in.read(buffer);
        if (read > 0) {
            out.write(buffer, 0, read);
            out.flush();
        }
    }

    static String readLine(InputStream in) throws IOException {
        String line = ProxyConnector.readLine(in, 16 * 1024);
        if (line == null) throw new IOException("Connection ended");
        return line;
    }

    static void write(Socket socket, String text) throws IOException {
        OutputStream out = socket.getOutputStream();
        out.write(text.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }
}
