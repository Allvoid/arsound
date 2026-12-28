package app.revanced.extension.soundcloud.network;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class WebViewRouteTest implements WebViewRoute.Driver {
    private final WebViewRoute route = new WebViewRoute(this);
    private final List<Integer> starts = new ArrayList<>();
    private Runnable done, timeout;
    private int loads, failures, warnings;
    private boolean unsupported;

    @Override public void start(int port, Runnable callback) {
        starts.add(port);
        if (unsupported) throw new UnsupportedOperationException();
        done = callback;
    }
    @Override public void timeout(Runnable check) { timeout = check; }
    @Override public void warn() { warnings++; }

    private void load(int port) {
        route.request(port, () -> loads++, () -> failures++);
    }

    @Test public void delayedSwitchAndClearAreSerialized() {
        load(8001);
        Runnable first = done;
        load(8002);
        assertEquals(List.of(8001), starts);
        first.run();
        first.run();
        assertEquals(0, loads);
        assertEquals(List.of(8001, 8002), starts);
        done.run();
        assertEquals(2, loads);
        load(0);
        assertEquals(2, loads);
        done.run();
        assertEquals(3, loads);
        assertEquals(List.of(8001, 8002, 0), starts);
    }

    @Test public void unsupportedOrMissingRelayFailsClosed() {
        unsupported = true;
        load(8001);
        load(8001);
        assertEquals(1, warnings);
        load(WebViewRoute.BLOCKED);
        assertEquals(3, failures);
        assertEquals(0, loads);
        load(0);
        assertEquals(1, loads);
    }

    @Test public void timeoutRejectsLoadsEvenWhenLateOverrideCompletes() {
        load(8001);
        timeout.run();
        load(0);
        assertEquals(2, failures);
        assertEquals(0, loads);
        done.run();
        assertEquals(List.of(8001, 0), starts);
        done.run();
        assertEquals(0, loads);
        assertTrue(route.ready());
    }
}
