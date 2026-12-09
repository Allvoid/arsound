package app.revanced.extension.soundcloud.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class SanitizingProxySelectorTest {
    private static final InetSocketAddress BROKEN_SYSTEM_PROXY =
            InetSocketAddress.createUnresolved("127.0.0.1", 0);
    private static final InetSocketAddress WORKING_SYSTEM_PROXY =
            InetSocketAddress.createUnresolved("127.0.0.1", 7890);

    private static Proxy http(String host, int port) {
        return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port));
    }

    private static List<Proxy> sanitize(List<Proxy> chosen, InetSocketAddress systemProxy) {
        List<String> warnings = new ArrayList<>();
        List<Proxy> result = SanitizingProxySelector.sanitize(chosen, systemProxy, 443, warnings::add);
        assertTrue("more than one warning: " + warnings, warnings.size() <= 1);
        return result;
    }

    @Test
    public void theProxyBuiltFromAPortlessSystemProxyIsDropped() {
        // ProxySelectorImpl turns 127.0.0.1:0 into 127.0.0.1:443 for HTTPS.
        List<Proxy> result = sanitize(Collections.singletonList(http("127.0.0.1", 443)), BROKEN_SYSTEM_PROXY);
        assertEquals(Collections.singletonList(Proxy.NO_PROXY), result);
    }

    @Test
    public void aWorkingLocalProxyIsKept() {
        Proxy working = http("127.0.0.1", 7890);
        List<Proxy> result = sanitize(Collections.singletonList(working), BROKEN_SYSTEM_PROXY);
        assertEquals(Collections.singletonList(working), result);
    }

    @Test
    public void aProxyOfAnotherHostIsKept() {
        Proxy remote = http("proxy.example", 8080);
        List<Proxy> result = sanitize(Collections.singletonList(remote), BROKEN_SYSTEM_PROXY);
        assertEquals(Collections.singletonList(remote), result);
    }

    @Test
    public void aWorkingSystemProxyIsNotSecondGuessed() {
        List<Proxy> chosen = Arrays.asList(http("127.0.0.1", 7890), http("proxy.example", 8080));
        assertEquals(chosen, sanitize(chosen, WORKING_SYSTEM_PROXY));
    }

    @Test
    public void aProxyWithoutAnyPortIsAlwaysDropped() {
        List<Proxy> result = sanitize(Collections.singletonList(http("127.0.0.1", 0)), null);
        assertEquals(Collections.singletonList(Proxy.NO_PROXY), result);
    }

    @Test
    public void directStays() {
        assertSame(Proxy.NO_PROXY, sanitize(Collections.singletonList(Proxy.NO_PROXY), BROKEN_SYSTEM_PROXY).get(0));
    }

    @Test
    public void anEmptyAnswerBecomesDirect() {
        assertEquals(Collections.singletonList(Proxy.NO_PROXY), sanitize(Collections.emptyList(), null));
        assertEquals(Collections.singletonList(Proxy.NO_PROXY), sanitize(null, null));
    }

    @Test
    public void everyDroppedProxyIsExplained() {
        List<String> warnings = new ArrayList<>();
        SanitizingProxySelector.sanitize(
                Arrays.asList(http("127.0.0.1", 0), http("proxy.example", 0)), null, 443, warnings::add);
        assertEquals(2, warnings.size());
    }
}
