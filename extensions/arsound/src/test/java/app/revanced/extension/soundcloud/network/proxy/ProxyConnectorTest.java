package app.revanced.extension.soundcloud.network.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class ProxyConnectorTest {
    private static final int TIMEOUT_MS = 3_000;

    @Test
    public void httpProxyTunnelWithoutCredentials() throws Exception {
        final String[] seen = new String[1];
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            String headers = TestProxyServer.readHeaderBlock(socket.getInputStream());
            seen[0] = headers;
            TestProxyServer.write(socket, "HTTP/1.1 200 Connection Established\r\nProxy-Agent: test\r\n\r\n");
            TestProxyServer.echo(socket);
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", proxy.port(), "", "");
            try (Socket tunnel = ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS)) {
                assertEquals("ping", roundTrip(tunnel, "ping"));
            }
            proxy.await();
        }
        assertNotNull(seen[0]);
        assertTrue(seen[0].startsWith("CONNECT example.com:443 HTTP/1.1\r\n"));
        assertTrue(seen[0].contains("Host: example.com:443\r\n"));
        assertFalse(seen[0].contains("Proxy-Authorization"));
    }

    @Test
    public void httpProxySendsBasicAuthorizationFromLoginAndPassword() throws Exception {
        final String[] authorization = new String[1];
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            String headers = TestProxyServer.readHeaderBlock(socket.getInputStream());
            for (String line : headers.split("\r\n")) {
                if (line.toLowerCase(java.util.Locale.ROOT).startsWith("proxy-authorization:")) {
                    authorization[0] = line.substring(line.indexOf(':') + 1).trim();
                }
            }
            TestProxyServer.write(socket, "HTTP/1.1 200 Connection Established\r\n\r\n");
            TestProxyServer.echo(socket);
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", proxy.port(), "user", "p@ss:word");
            try (Socket tunnel = ProxyConnector.openTunnel(config, "2001:db8::5", 8443, TIMEOUT_MS)) {
                assertEquals("ok", roundTrip(tunnel, "ok"));
            }
            proxy.await();
        }
        assertEquals("Basic dXNlcjpwQHNzOndvcmQ=", authorization[0]);
    }

    @Test
    public void httpProxyRefusingCredentialsIsAnAuthenticationFailure() throws Exception {
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            TestProxyServer.readHeaderBlock(socket.getInputStream());
            TestProxyServer.write(socket, "HTTP/1.1 407 Proxy Authentication Required\r\n"
                    + "Proxy-Authenticate: Basic realm=\"test\"\r\nContent-Length: 0\r\n\r\n");
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", proxy.port(), "user", "wrong");
            try {
                ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS);
                fail("Expected a ProxyAuthException");
            } catch (ProxyConnector.ProxyAuthException expected) {
                assertTrue(expected.getMessage().contains("407"));
                assertFalse(expected.getMessage().contains("wrong"));
            }
            proxy.await();
        }
    }

    @Test
    public void httpProxyRefusalIsAProtocolFailure() throws Exception {
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            TestProxyServer.readHeaderBlock(socket.getInputStream());
            TestProxyServer.write(socket, "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n");
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", proxy.port(), "", "");
            try {
                ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS);
                fail("Expected a ProxyException");
            } catch (ProxyConnector.ProxyAuthException unexpected) {
                fail("A 403 is not an authentication failure");
            } catch (ProxyConnector.ProxyException expected) {
                assertTrue(expected.getMessage().contains("403"));
            }
            proxy.await();
        }
    }

    @Test
    public void socks4aSendsTheDomainAndUserIdAndReadsTheReply() throws Exception {
        final int[] seen = new int[2];
        final String[] strings = new String[2];
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            assertEquals(4, in.readUnsignedByte());
            assertEquals(1, in.readUnsignedByte());
            seen[0] = in.readUnsignedShort();
            byte[] ip = new byte[4];
            in.readFully(ip);
            byte[] expected = {0, 0, 0, 1};
            for (int i = 0; i < 4; i++) assertEquals("SOCKS4a made-up address byte " + i, expected[i], ip[i]);
            strings[0] = readCString(in);
            strings[1] = readCString(in);
            out(socket).write(new byte[]{0, 90, 0, 0, 0, 0, 0, 0});
            out(socket).flush();
            TestProxyServer.echo(socket);
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS4, "127.0.0.1", proxy.port(), "alice", "ignored");
            try (Socket tunnel = ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS)) {
                assertEquals("hello", roundTrip(tunnel, "hello"));
            }
            proxy.await();
        }
        assertEquals(443, seen[0]);
        assertEquals("alice", strings[0]);
        assertEquals("example.com", strings[1]);
    }

    @Test
    public void socks4WithAnIpv4LiteralSendsItsFourBytesWithoutADomain() throws Exception {
        final byte[][] seenIp = new byte[1][];
        final int[] seenPort = new int[1];
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            assertEquals(4, in.readUnsignedByte());
            assertEquals(1, in.readUnsignedByte());
            seenPort[0] = in.readUnsignedShort();
            byte[] ip = new byte[4];
            in.readFully(ip);
            seenIp[0] = ip;
            assertEquals("", readCString(in));
            out(socket).write(new byte[]{0, 90, 0, 0, 0, 0, 0, 0});
            out(socket).flush();
            TestProxyServer.echo(socket);
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS4, "127.0.0.1", proxy.port(), "", "");
            try (Socket tunnel = ProxyConnector.openTunnel(config, "203.0.113.9", 8080, TIMEOUT_MS)) {
                assertEquals("ip", roundTrip(tunnel, "ip"));
            }
            proxy.await();
        }
        assertEquals(8080, seenPort[0]);
        assertEquals(203, seenIp[0][0] & 0xFF);
        assertEquals(0, seenIp[0][1] & 0xFF);
        assertEquals(113, seenIp[0][2] & 0xFF);
        assertEquals(9, seenIp[0][3] & 0xFF);
    }

    @Test
    public void socks4RejectedUserIdIsAnAuthenticationFailure() throws Exception {
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            readSocks4Request(socket);
            out(socket).write(new byte[]{0, 93, 0, 0, 0, 0, 0, 0});
            out(socket).flush();
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS4, "127.0.0.1", proxy.port(), "unknown", "");
            try {
                ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS);
                fail("Expected a ProxyAuthException");
            } catch (ProxyConnector.ProxyAuthException expected) {
                assertTrue(expected.getMessage().contains("93"));
            }
            proxy.await();
        }
    }

    @Test
    public void socks5WithoutCredentialsSendsTheDomainAndNoAuthentication() throws Exception {
        final String[] seen = new String[3];
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            assertEquals(5, in.readUnsignedByte());
            assertEquals(1, in.readUnsignedByte());
            assertEquals(0, in.readUnsignedByte());
            out.write(new byte[]{5, 0});
            out.flush();
            readSocks5Connect(in, out, seen);
            TestProxyServer.echo(socket);
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", proxy.port(), "", "");
            try (Socket tunnel = ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS)) {
                assertEquals("five", roundTrip(tunnel, "five"));
            }
            proxy.await();
        }
        assertEquals("3", seen[0]);
        assertEquals("443", seen[1]);
        assertEquals("example.com", seen[2]);
    }

    @Test
    public void socks5UsernamePasswordAuthenticationAndIpv6Target() throws Exception {
        final String[] seen = new String[5];
        final byte[][] seenIpv6 = new byte[1][];
        final int[] seenPort = new int[1];
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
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
            assertEquals("IPv6 address type", 4, in.readUnsignedByte());
            byte[] ipv6 = new byte[16];
            in.readFully(ipv6);
            seenIpv6[0] = ipv6;
            seenPort[0] = in.readUnsignedShort();
            out.write(new byte[]{5, 0, 0, 1, 127, 0, 0, 1, 0x1f, (byte) 0x90});
            out.flush();
            TestProxyServer.echo(socket);
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", proxy.port(), "alice", "p@ss:word");
            try (Socket tunnel = ProxyConnector.openTunnel(config, "2001:db8::5", 8443, TIMEOUT_MS)) {
                assertEquals("six", roundTrip(tunnel, "six"));
            }
            proxy.await();
        }
        assertEquals("alice", seen[0]);
        assertEquals("p@ss:word", seen[1]);
        assertEquals(8443, seenPort[0]);
        assertNotNull(seenIpv6[0]);
        assertEquals(0x20, seenIpv6[0][0] & 0xFF);
        assertEquals(0x01, seenIpv6[0][1] & 0xFF);
        assertEquals((byte) 0x0d, seenIpv6[0][2]);
        assertEquals((byte) 0xb8, seenIpv6[0][3]);
        assertEquals(0x05, seenIpv6[0][15] & 0xFF);
    }

    @Test
    public void socks5RejectedPasswordIsAnAuthenticationFailure() throws Exception {
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            assertEquals(5, in.readUnsignedByte());
            assertEquals(2, in.readUnsignedByte());
            in.readUnsignedByte();
            in.readUnsignedByte();
            out.write(new byte[]{5, 2});
            out.flush();
            assertEquals(1, in.readUnsignedByte());
            int userLength = in.readUnsignedByte();
            in.readFully(new byte[userLength]);
            int passLength = in.readUnsignedByte();
            in.readFully(new byte[passLength]);
            out.write(new byte[]{1, 1});
            out.flush();
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", proxy.port(), "alice", "wrong");
            try {
                ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS);
                fail("Expected a ProxyAuthException");
            } catch (ProxyConnector.ProxyAuthException expected) {
                assertTrue(expected.getMessage().contains("rejected"));
            }
            proxy.await();
        }
    }

    @Test
    public void socks5ProxyRequiringAuthenticationWhenNoneWasGivenIsAnAuthenticationFailure() throws Exception {
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            assertEquals(5, in.readUnsignedByte());
            assertEquals(1, in.readUnsignedByte());
            assertEquals(0, in.readUnsignedByte());
            socket.getOutputStream().write(new byte[]{5, (byte) 0xFF});
            socket.getOutputStream().flush();
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", proxy.port(), "", "");
            try {
                ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS);
                fail("Expected a ProxyAuthException");
            } catch (ProxyConnector.ProxyAuthException expected) {
                assertTrue(expected.getMessage().contains("requires a login"));
            }
            proxy.await();
        }
    }

    @Test
    public void aSocks5RefusalNamesItsReason() throws Exception {
        try (TestProxyServer proxy = new TestProxyServer(socket -> {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            in.readUnsignedByte();
            in.readUnsignedByte();
            in.readUnsignedByte();
            out.write(new byte[]{5, 0});
            out.flush();
            assertEquals(5, in.readUnsignedByte());
            assertEquals(1, in.readUnsignedByte());
            in.readUnsignedByte();
            int type = in.readUnsignedByte();
            if (type == 3) {
                int length = in.readUnsignedByte();
                in.readFully(new byte[length]);
            } else {
                in.readFully(new byte[4]);
            }
            in.readUnsignedShort();
            out.write(new byte[]{5, 5, 0, 1, 0, 0, 0, 0, 0, 0});
            out.flush();
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", proxy.port(), "", "");
            try {
                ProxyConnector.openTunnel(config, "example.com", 443, TIMEOUT_MS);
                fail("Expected a ProxyException");
            } catch (ProxyConnector.ProxyException expected) {
                assertTrue(expected.getMessage().contains("refused"));
                assertTrue(expected.getMessage().contains("5"));
            }
            proxy.await();
        }
    }

    @Test
    public void invalidConfigurationsNeverTryToConnect() throws Exception {
        ProxyConfig noPort = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", 0, "", "");
        try {
            ProxyConnector.openTunnel(noPort, "example.com", 443, TIMEOUT_MS);
            fail("Expected a ProxyException");
        } catch (ProxyConnector.ProxyException expected) {
            assertTrue(expected.getMessage().contains("port"));
        }
    }

    @Test
    public void targetHostWithControlOrSpaceCharactersIsRejected() throws Exception {
        ProxyConfig valid = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", 8080, "", "");
        for (String bad : new String[]{"example.com\r\nX-Injected: 1", "example.com 443", "example.com/path", ""}) {
            try {
                ProxyConnector.openTunnel(valid, bad, 443, TIMEOUT_MS);
                fail("Expected ProxyException for target host: " + bad);
            } catch (ProxyConnector.ProxyException expected) {
                assertTrue(expected.getMessage().contains("target host"));
            }
        }
    }

    private static String roundTrip(Socket socket, String text) throws IOException {
        socket.setSoTimeout(TIMEOUT_MS);
        OutputStream out = socket.getOutputStream();
        out.write(text.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        InputStream in = socket.getInputStream();
        ByteArrayOutputStream received = new ByteArrayOutputStream();
        byte[] buffer = new byte[64];
        while (received.size() < text.length()) {
            int read = in.read(buffer);
            if (read < 0) break;
            received.write(buffer, 0, read);
        }
        return new String(received.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static OutputStream out(Socket socket) throws IOException {
        return socket.getOutputStream();
    }

    private static String readCString(DataInputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) > 0) bytes.write(b);
        if (b < 0) throw new IOException("Ended inside a NUL-terminated string");
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void readSocks4Request(Socket socket) throws IOException {
        DataInputStream in = new DataInputStream(socket.getInputStream());
        in.readUnsignedByte();
        in.readUnsignedByte();
        in.readUnsignedShort();
        byte[] ip = new byte[4];
        in.readFully(ip);
        readCString(in);
        if (ip[0] == 0 && ip[1] == 0 && ip[2] == 0 && ip[3] != 0) readCString(in);
    }

    /** Reads a SOCKS5 CONNECT with a domain or an IP, answers success, and reports what it saw. */
    private static void readSocks5Connect(DataInputStream in, OutputStream out, String[] seen) throws IOException {
        assertEquals(5, in.readUnsignedByte());
        assertEquals(1, in.readUnsignedByte());
        assertEquals(0, in.readUnsignedByte());
        int type = in.readUnsignedByte();
        seen[0] = String.valueOf(type);
        if (type == 3) {
            int length = in.readUnsignedByte();
            byte[] host = new byte[length];
            in.readFully(host);
            seen[2] = new String(host, StandardCharsets.US_ASCII);
        } else if (type == 1) {
            byte[] ip = new byte[4];
            in.readFully(ip);
            seen[2] = (ip[0] & 0xFF) + "." + (ip[1] & 0xFF) + "." + (ip[2] & 0xFF) + "." + (ip[3] & 0xFF);
        } else {
            byte[] ip = new byte[16];
            in.readFully(ip);
            seen[2] = "ipv6";
        }
        seen[1] = String.valueOf(in.readUnsignedShort());
        out.write(new byte[]{5, 0, 0, 1, 0, 0, 0, 0, 0, 0});
        out.flush();
    }
}
