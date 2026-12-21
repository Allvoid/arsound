package app.revanced.extension.soundcloud.network.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class LocalProxyRelayTest {
    private static final int TIMEOUT_MS = 4_000;

    @Test
    public void connectTunnelGoesThroughAnAuthenticatedHttpProxy() throws Exception {
        final String[] upstreamHeaders = new String[1];
        try (TestProxyServer upstream = new TestProxyServer(socket -> {
            upstreamHeaders[0] = TestProxyServer.readHeaderBlock(socket.getInputStream());
            TestProxyServer.write(socket, "HTTP/1.1 200 Connection Established\r\n\r\n");
            TestProxyServer.echo(socket);
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", upstream.port(), "user", "pass");
            try (LocalProxyRelay relay = new LocalProxyRelay(config, null)) {
                relay.start();
                try (Socket client = new Socket()) {
                    client.connect(relay.address(), TIMEOUT_MS);
                    client.setSoTimeout(TIMEOUT_MS);
                    OutputStream out = client.getOutputStream();
                    out.write(("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n"
                            + "Proxy-Connection: keep-alive\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    InputStream in = client.getInputStream();
                    String status = ProxyConnector.readLine(in, 1024);
                    assertNotNull(status);
                    assertTrue(status, status.startsWith("HTTP/1.1 200"));
                    readHeaders(in);
                    out.write("through-the-relay".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    assertEquals("through-the-relay", readExactly(in, "through-the-relay".length()));
                }
                upstream.await();
            }
        }
        assertNotNull(upstreamHeaders[0]);
        assertTrue(upstreamHeaders[0].startsWith("CONNECT example.com:443 HTTP/1.1\r\n"));
        assertTrue(upstreamHeaders[0].contains("Proxy-Authorization: Basic dXNlcjpwYXNz\r\n"));
    }

    @Test
    public void plainHttpRequestIsForwardedInAbsoluteFormWithProxyAuthorization() throws Exception {
        final String[] upstreamHeaders = new String[1];
        try (TestProxyServer upstream = new TestProxyServer(socket -> {
            upstreamHeaders[0] = TestProxyServer.readHeaderBlock(socket.getInputStream());
            TestProxyServer.write(socket, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok");
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", upstream.port(), "user", "pass");
            try (LocalProxyRelay relay = new LocalProxyRelay(config, null)) {
                relay.start();
                try (Socket client = new Socket()) {
                    client.connect(relay.address(), TIMEOUT_MS);
                    client.setSoTimeout(TIMEOUT_MS);
                    OutputStream out = client.getOutputStream();
                    out.write(("GET http://example.com/path?q=1 HTTP/1.1\r\nHost: example.com\r\n"
                            + "Proxy-Connection: keep-alive\r\nProxy-Authorization: Basic bG9jYWw=\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    String response = readToEnd(client.getInputStream());
                    assertTrue(response, response.startsWith("HTTP/1.1 200 OK\r\n"));
                    assertTrue(response, response.endsWith("\r\n\r\nok"));
                }
                upstream.await();
            }
        }
        assertNotNull(upstreamHeaders[0]);
        assertTrue(upstreamHeaders[0].startsWith("GET http://example.com/path?q=1 HTTP/1.1\r\n"));
        assertTrue(upstreamHeaders[0].contains("Host: example.com\r\n"));
        assertTrue(upstreamHeaders[0].contains("Proxy-Authorization: Basic dXNlcjpwYXNz\r\n"));
        assertFalse(upstreamHeaders[0].contains("bG9jYWw="));
        assertFalse(upstreamHeaders[0].toLowerCase(java.util.Locale.ROOT).contains("proxy-connection"));
        assertTrue(upstreamHeaders[0].contains("Connection: close\r\n"));
    }

    @Test
    public void plainHttpRequestThroughAuthenticatedSocks5UsesOriginFormAndNoHttpProxyAuth() throws Exception {
        final String[] seen = new String[3];
        final String[] forwarded = new String[1];
        try (TestProxyServer upstream = new TestProxyServer(socket -> {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            assertEquals(5, in.readUnsignedByte());
            assertEquals(2, in.readUnsignedByte());
            assertEquals(0, in.readUnsignedByte());
            assertEquals(2, in.readUnsignedByte());
            out.write(new byte[]{5, 2});
            out.flush();
            assertEquals(1, in.readUnsignedByte());
            int userLength = in.readUnsignedByte();
            byte[] user = new byte[userLength];
            in.readFully(user);
            int passLength = in.readUnsignedByte();
            byte[] pass = new byte[passLength];
            in.readFully(pass);
            seen[0] = new String(user, StandardCharsets.UTF_8);
            seen[1] = new String(pass, StandardCharsets.UTF_8);
            out.write(new byte[]{1, 0});
            out.flush();
            assertEquals(5, in.readUnsignedByte());
            assertEquals(1, in.readUnsignedByte());
            assertEquals(0, in.readUnsignedByte());
            assertEquals(3, in.readUnsignedByte());
            int length = in.readUnsignedByte();
            byte[] host = new byte[length];
            in.readFully(host);
            seen[2] = new String(host, StandardCharsets.US_ASCII) + ":" + in.readUnsignedShort();
            out.write(new byte[]{5, 0, 0, 1, 0, 0, 0, 0, 0, 0});
            out.flush();
            forwarded[0] = TestProxyServer.readHeaderBlock(in);
            TestProxyServer.write(socket, "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n");
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", upstream.port(), "alice", "secret");
            try (LocalProxyRelay relay = new LocalProxyRelay(config, null)) {
                relay.start();
                try (Socket client = new Socket()) {
                    client.connect(relay.address(), TIMEOUT_MS);
                    client.setSoTimeout(TIMEOUT_MS);
                    OutputStream out = client.getOutputStream();
                    out.write(("GET http://example.com/hello HTTP/1.1\r\nHost: example.com\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    String response = readToEnd(client.getInputStream());
                    assertTrue(response, response.startsWith("HTTP/1.1 204 No Content\r\n"));
                }
                upstream.await();
            }
        }
        assertEquals("alice", seen[0]);
        assertEquals("secret", seen[1]);
        assertEquals("example.com:80", seen[2]);
        assertNotNull(forwarded[0]);
        assertTrue(forwarded[0].startsWith("GET /hello HTTP/1.1\r\n"));
        assertTrue(forwarded[0].contains("Host: example.com\r\n"));
        assertFalse(forwarded[0].toLowerCase(java.util.Locale.ROOT).contains("proxy-authorization"));
        assertFalse(forwarded[0].toLowerCase(java.util.Locale.ROOT).contains("proxy-connection"));
        assertTrue(forwarded[0].contains("Connection: close\r\n"));
    }

    @Test
    public void halfClosedClientStillReceivesTheFullUpstreamResponse() throws Exception {
        try (TestProxyServer upstream = new TestProxyServer(socket -> {
            TestProxyServer.readHeaderBlock(socket.getInputStream());
            TestProxyServer.write(socket, "HTTP/1.1 200 Connection Established\r\n\r\n");
            // Wait until the client half-closes its write side, then answer.
            ByteArrayOutputStream req = new ByteArrayOutputStream();
            byte[] buf = new byte[64];
            for (int r; (r = socket.getInputStream().read(buf)) >= 0; ) req.write(buf, 0, r);
            assertEquals("ping", new String(req.toByteArray(), StandardCharsets.US_ASCII));
            TestProxyServer.write(socket, "delayed-reply");
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", upstream.port(), "", "");
            try (LocalProxyRelay relay = new LocalProxyRelay(config, null)) {
                relay.start();
                try (Socket client = new Socket()) {
                    client.connect(relay.address(), TIMEOUT_MS);
                    client.setSoTimeout(TIMEOUT_MS);
                    OutputStream out = client.getOutputStream();
                    out.write("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n"
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    InputStream in = client.getInputStream();
                    assertTrue(ProxyConnector.readLine(in, 1024).startsWith("HTTP/1.1 200"));
                    readHeaders(in);
                    out.write("ping".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    client.shutdownOutput();
                    assertEquals("delayed-reply", readToEnd(in));
                }
                upstream.await();
            }
        }
    }

    @Test
    public void refusedUpstreamAuthenticationBecomesABadGatewayWithoutSecrets() throws Exception {
        try (TestProxyServer upstream = new TestProxyServer(socket -> {
            TestProxyServer.readHeaderBlock(socket.getInputStream());
            TestProxyServer.write(socket, "HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\n\r\n");
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", upstream.port(), "user", "top-secret");
            try (LocalProxyRelay relay = new LocalProxyRelay(config, null)) {
                relay.start();
                try (Socket client = new Socket()) {
                    client.connect(relay.address(), TIMEOUT_MS);
                    client.setSoTimeout(TIMEOUT_MS);
                    OutputStream out = client.getOutputStream();
                    out.write("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n"
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    String response = readToEnd(client.getInputStream());
                    assertTrue(response, response.startsWith("HTTP/1.1 502 Bad Gateway\r\n"));
                    assertTrue(response, response.contains("proxy authentication failed"));
                    assertFalse(response.contains("top-secret"));
                    assertFalse(response.contains("user"));
                }
                upstream.await();
            }
        }
    }

    @Test
    public void closingTheRelayDropsAnActiveTunnelAndStopsListening() throws Exception {
        try (TestProxyServer upstream = new TestProxyServer(socket -> {
            TestProxyServer.readHeaderBlock(socket.getInputStream());
            TestProxyServer.write(socket, "HTTP/1.1 200 Connection Established\r\n\r\n");
            TestProxyServer.echo(socket);
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", upstream.port(), "", "");
            LocalProxyRelay relay = new LocalProxyRelay(config, null);
            relay.start();
            int port = relay.port();
            Socket client = new Socket();
            try {
                client.connect(relay.address(), TIMEOUT_MS);
                client.setSoTimeout(TIMEOUT_MS);
                OutputStream out = client.getOutputStream();
                out.write("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n"
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                InputStream in = client.getInputStream();
                assertTrue(TestProxyServer.readLine(in).startsWith("HTTP/1.1 200"));
                readHeaders(in);
                out.write('x');
                out.flush();
                assertEquals('x', in.read());

                relay.close();
                assertFalse(relay.isRunning());
                assertEquals(-1, in.read());
                try (Socket second = new Socket()) {
                    second.connect(new InetSocketAddress("127.0.0.1", port), 500);
                    throw new AssertionError("Relay still accepts connections after close");
                } catch (IOException expected) {
                    // Connection refused: the listener is gone.
                }
            } finally {
                client.close();
                relay.close();
            }
            upstream.await();
        }
    }

    private static void readHeaders(InputStream in) throws IOException {
        for (int i = 0; i < 100; i++) {
            String line = ProxyConnector.readLine(in, 1024);
            if (line == null) throw new IOException("Ended in headers");
            if (line.isEmpty()) return;
        }
        throw new IOException("Too many headers");
    }

    private static String readExactly(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read < 0) throw new IOException("Ended early");
            offset += read;
        }
        return new String(data, StandardCharsets.US_ASCII);
    }

    private static String readToEnd(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[512];
        for (int read; (read = in.read(buffer)) >= 0; ) {
            bytes.write(buffer, 0, read);
            if (bytes.size() > 64 * 1024) throw new IOException("Too much data");
        }
        return new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1);
    }
}
