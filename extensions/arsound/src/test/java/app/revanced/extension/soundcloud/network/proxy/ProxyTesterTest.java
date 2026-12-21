package app.revanced.extension.soundcloud.network.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.net.InetAddress;
import java.net.ServerSocket;

public class ProxyTesterTest {
    @Test
    public void incompleteSettingsAreReportedAsAProxyErrorWithoutConnecting() {
        ProxyTester.Result result = ProxyTester.check(ProxyConfig.of(ProxyType.HTTP, "", 8080, "", ""));
        assertEquals(ProxyTester.Stage.PROXY_ERROR, result.stage);
        assertFalse(result.isOk());
        assertTrue(result.detail.contains("invalid configuration"));
        assertEquals("", result.exitIp);
        assertEquals("", result.country);
    }

    @Test
    public void wrongCredentialsAreReportedAsAnAuthenticationFailure() throws Exception {
        try (TestProxyServer upstream = new TestProxyServer(socket -> {
            String head = TestProxyServer.readHeaderBlock(socket.getInputStream());
            assertTrue(head.startsWith("CONNECT www.cloudflare.com:443 HTTP/1.1\r\n"));
            TestProxyServer.write(socket, "HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\n\r\n");
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.HTTP, "127.0.0.1", upstream.port(), "user", "wrong-password");
            ProxyTester.Result result = ProxyTester.check(config);
            upstream.await();
            assertEquals(ProxyTester.Stage.PROXY_AUTH, result.stage);
            assertFalse(result.isOk());
            assertFalse(result.detail.contains("wrong-password"));
            assertTrue(result.elapsedMs >= 0);
        }
    }

    @Test
    public void aRefusedProxyIsReportedAsUnreachable() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}))) {
            closedPort = socket.getLocalPort();
        }
        ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", closedPort, "", "");
        ProxyTester.Result result = ProxyTester.check(config);
        assertEquals(ProxyTester.Stage.PROXY_UNREACHABLE, result.stage);
        assertFalse(result.isOk());
        assertFalse(result.detail.isEmpty());
    }

    @Test
    public void aSocksProxyRequiringCredentialsIsReportedAsAnAuthenticationFailure() throws Exception {
        try (TestProxyServer upstream = new TestProxyServer(socket -> {
            java.io.DataInputStream in = new java.io.DataInputStream(socket.getInputStream());
            assertEquals(5, in.readUnsignedByte());
            assertEquals(1, in.readUnsignedByte());
            assertEquals(0, in.readUnsignedByte());
            socket.getOutputStream().write(new byte[]{5, (byte) 0xFF});
            socket.getOutputStream().flush();
        })) {
            ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "127.0.0.1", upstream.port(), "", "");
            ProxyTester.Result result = ProxyTester.check(config);
            upstream.await();
            assertEquals(ProxyTester.Stage.PROXY_AUTH, result.stage);
            assertTrue(result.detail.contains("requires a login"));
        }
    }
}
