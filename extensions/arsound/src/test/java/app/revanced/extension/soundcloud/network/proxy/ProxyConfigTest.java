package app.revanced.extension.soundcloud.network.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class ProxyConfigTest {
    @Test
    public void addressAndSeparateCredentialsRoundTrip() {
        ProxyConfig saved = ProxyConfig.of(ProxyType.HTTP, "old.example", 8080, "alice", "old");
        for (String address : new String[]{"proxy.example", "proxy.example:8111", "http://proxy.example:8111",
                "[2001:db8::1]", "[2001:db8::1]:8111"}) {
            ProxyConfig value = saved.fromEditor(address, "8111", "bob", "new", true);
            assertTrue(value.isValid());
            assertEquals(8111, value.port);
            assertEquals("bob", value.username);
            assertEquals("new", value.password);
            assertEquals("", saved.fromEditor(address, "8111", "alice", "old", false).password);
            assertEquals(value, value.fromEditor(value.host, "8111", "bob", "new", false));
            assertEquals("", value.fromEditor(address, "8111", "bob", "", true).password);
        }
        assertEquals(saved, saved.fromEditor("old.example:8080", "", "alice", "old", false));
        assertEquals("", saved.fromEditor("old.example:9999", "", "alice", "old", false).password);
        assertEquals(ProxyConfig.of(ProxyType.SOCKS5, "proxy.example", 1080, "url", "p@ss"),
                saved.fromEditor("socks5://url:p%40ss@proxy.example", "8111", "form", "secret", true));
        assertEquals("", saved.fromEditor("http://url@proxy.example", "", "form", "secret", true).password);
        assertNull(saved.fromEditor("https://bad host", "", "", "", false));
    }

    @Test
    public void everyProxyTypeHasItsStoredNameDefaultPortAndLabel() {
        assertEquals("http", ProxyType.HTTP.stored());
        assertEquals("https", ProxyType.HTTPS.stored());
        assertEquals("socks4", ProxyType.SOCKS4.stored());
        assertEquals("socks5", ProxyType.SOCKS5.stored());
        assertEquals(8080, ProxyType.HTTP.defaultPort());
        assertEquals(443, ProxyType.HTTPS.defaultPort());
        assertEquals(1080, ProxyType.SOCKS4.defaultPort());
        assertEquals(1080, ProxyType.SOCKS5.defaultPort());
        assertEquals("SOCKS5", ProxyType.SOCKS5.label());
        assertTrue(ProxyType.SOCKS4.isSocks());
        assertFalse(ProxyType.HTTPS.isSocks());
        assertEquals(ProxyType.SOCKS4, ProxyType.fromStored("SOCKS4A"));
        assertEquals(ProxyType.SOCKS5, ProxyType.fromStored("socks5h"));
        assertEquals(ProxyType.HTTP, ProxyType.fromStored("something unknown"));
    }

    @Test
    public void validConfigurationsForAllTypesAndAuthentications() {
        assertTrue(ProxyConfig.of(ProxyType.HTTP, "proxy.example", 8080, "", "").isValid());
        assertTrue(ProxyConfig.of(ProxyType.HTTPS, "proxy.example", 443, "user", "secret").isValid());
        assertTrue(ProxyConfig.of(ProxyType.SOCKS4, "192.0.2.10", 1080, "user-id", "").isValid());
        assertTrue(ProxyConfig.of(ProxyType.SOCKS5, "2001:db8::1", 1080, "user", "p@ss:word").isValid());
        assertTrue(ProxyConfig.of(ProxyType.SOCKS5, "proxy.example", 1080, "", "").isValid());
    }

    @Test
    public void invalidHostPortAndCredentialsAreNamed() {
        assertEquals("host", ProxyConfig.of(ProxyType.HTTP, "", 8080, "", "").error());
        assertEquals("host", ProxyConfig.of(ProxyType.HTTP, "proxy example", 8080, "", "").error());
        assertEquals("host", ProxyConfig.of(ProxyType.HTTP, "http://proxy.example", 8080, "", "").error());
        assertEquals("host", ProxyConfig.of(ProxyType.HTTP, "proxy.example:8080", 8080, "", "").error());
        assertEquals("host", ProxyConfig.of(ProxyType.SOCKS5, "not:an:ipv6", 1080, "", "").error());
        assertEquals("port", ProxyConfig.of(ProxyType.HTTP, "proxy.example", 0, "", "").error());
        assertEquals("port", ProxyConfig.of(ProxyType.HTTP, "proxy.example", 65536, "", "").error());
        assertEquals("credentials", ProxyConfig.of(ProxyType.HTTP, "proxy.example", 8080, "", "only-password").error());
        assertEquals("credentials", ProxyConfig.of(ProxyType.HTTP, "proxy.example", 8080, "bad:name", "secret").error());
        assertEquals("credentials", ProxyConfig.of(ProxyType.SOCKS5, "proxy.example", 1080, "user", repeat('x', 256)).error());
        assertNull(ProxyConfig.of(ProxyType.SOCKS4, "proxy.example", 1080, "user", repeat('x', 300)).error());
    }

    @Test
    public void bracketsAroundAnIpv6ProxyAreNotPartOfItsAddress() {
        ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "[2001:db8::1]", 1080, "", "");
        assertEquals("2001:db8::1", config.host);
        assertEquals("[2001:db8::1]:1080", config.authority());
        assertEquals("[2001:db8::1]:1080", ProxyConfig.authority("2001:db8::1", 1080));
        assertEquals("proxy.example:8080", ProxyConfig.authority("proxy.example", 8080));
    }

    @Test
    public void pastedLinksGiveTypeHostPortAndCredentials() {
        ProxyConfig http = ProxyConfig.parse("http://user:p%40ss@proxy.example:3128", ProxyType.SOCKS5, true);
        assertNotNull(http);
        assertEquals(ProxyType.HTTP, http.type);
        assertEquals("proxy.example", http.host);
        assertEquals(3128, http.port);
        assertEquals("user", http.username);
        assertEquals("p@ss", http.password);
        assertTrue(http.enabled);

        ProxyConfig https = ProxyConfig.parse("https://proxy.example", null, false);
        assertNotNull(https);
        assertEquals(ProxyType.HTTPS, https.type);
        assertEquals(443, https.port);
        assertFalse(https.enabled);

        ProxyConfig socks4 = ProxyConfig.parse("socks4://alice@192.0.2.1:1081", ProxyType.HTTP, true);
        assertNotNull(socks4);
        assertEquals(ProxyType.SOCKS4, socks4.type);
        assertEquals("alice", socks4.username);
        assertEquals("", socks4.password);
        assertEquals(1081, socks4.port);

        ProxyConfig withoutScheme = ProxyConfig.parse("bob:secret@proxy.example", ProxyType.SOCKS5, true);
        assertNotNull(withoutScheme);
        assertEquals(ProxyType.SOCKS5, withoutScheme.type);
        assertEquals(1080, withoutScheme.port);
        assertEquals("bob", withoutScheme.username);
        assertEquals("secret", withoutScheme.password);

        ProxyConfig ipv6 = ProxyConfig.parse("socks5://[2001:db8::2]:1080", ProxyType.HTTP, true);
        assertNotNull(ipv6);
        assertEquals("2001:db8::2", ipv6.host);
        assertEquals(1080, ipv6.port);
    }

    @Test
    public void addressesThatAreNotPlainProxyLinksAreRefused() {
        assertNull(ProxyConfig.parse("", ProxyType.HTTP, true));
        assertNull(ProxyConfig.parse("ftp://proxy.example:21", ProxyType.HTTP, true));
        assertNull(ProxyConfig.parse("http://proxy.example:8080/path", ProxyType.HTTP, true));
        assertNull(ProxyConfig.parse("http://proxy.example:8080/?x=1", ProxyType.HTTP, true));
        assertNull(ProxyConfig.parse("http://", ProxyType.HTTP, true));
        assertNull(ProxyConfig.parse("http://bad host:8080", ProxyType.HTTP, true));
    }

    @Test
    public void secretsNeverAppearInTheSummaryOrToString() {
        ProxyConfig config = ProxyConfig.of(ProxyType.SOCKS5, "proxy.example", 1080, "alice", "super-secret-password");
        assertFalse(config.display().contains("super-secret-password"));
        assertFalse(config.display().contains("alice"));
        assertFalse(config.toString().contains("super-secret-password"));
        assertFalse(config.toString().contains("alice"));
        assertTrue(config.display().contains("SOCKS5"));
        assertTrue(config.display().contains("proxy.example:1080"));

        ProxyConfig other = new ProxyConfig(true, ProxyType.SOCKS5, "proxy.example", 1080, "alice", "other");
        assertFalse(config.equals(other));
        assertEquals(config, new ProxyConfig(true, ProxyType.SOCKS5, "proxy.example", 1080, "alice", "super-secret-password"));
        assertEquals(config, config.withEnabled(true));
        assertFalse(config.withEnabled(false).enabled);
        assertEquals(config, config.withEnabled(false).withEnabled(true));
    }

    @Test
    public void base64ForBasicAuthenticationIsStandardAndPadded() {
        assertEquals("dXNlcjpwYXNz", Base64Encoder.encode("user:pass".getBytes(StandardCharsets.UTF_8)));
        assertEquals("YWxpY2U6", Base64Encoder.encode("alice:".getBytes(StandardCharsets.UTF_8)));
        assertEquals("YWJj", Base64Encoder.encode("abc".getBytes(StandardCharsets.UTF_8)));
        assertEquals("YQ==", Base64Encoder.encode("a".getBytes(StandardCharsets.UTF_8)));
        assertEquals("YWI=", Base64Encoder.encode("ab".getBytes(StandardCharsets.UTF_8)));
        assertEquals("", Base64Encoder.encode(new byte[0]));
        // Non-ASCII credentials are sent as UTF-8, as RFC 7617 recommends.
        assertEquals("0J/RgNC40LLQtdGC", Base64Encoder.encode("Привет".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void traceValueFindsTheExitAddressAndCountry() {
        String trace = "fl=123\nh=www.cloudflare.com\nip=203.0.113.7\nloc=NL\ntls=TLSv1.3\n";
        assertEquals("203.0.113.7", ProxyTester.traceValue(trace, "ip"));
        assertEquals("NL", ProxyTester.traceValue(trace, "loc"));
        assertEquals("", ProxyTester.traceValue(trace, "missing"));
        assertEquals("", ProxyTester.traceValue(null, "ip"));
    }

    private static String repeat(char c, int count) {
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) out.append(c);
        return out.toString();
    }
}
