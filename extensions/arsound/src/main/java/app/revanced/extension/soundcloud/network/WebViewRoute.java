package app.revanced.extension.soundcloud.network;

import java.util.ArrayList;
import java.util.List;

/** Main-thread state machine for the process-wide override. Only one WebKit call may be in flight. */
final class WebViewRoute {
    static final int DIRECT = 0, BLOCKED = -1;
    interface Driver {
        void start(int port, Runnable done);
        void warn();
        void timeout(Runnable check);
    }

    private final Driver driver;
    private final List<Runnable> waiting = new ArrayList<>();
    private int wanted, applied;
    private Runnable pending;
    private boolean timedOut;
    private boolean warned;

    WebViewRoute(Driver driver) {
        this.driver = driver;
    }

    boolean ready() {
        return pending == null && applied == wanted && wanted != BLOCKED;
    }

    void request(int port, Runnable load, Runnable blocked) {
        if (port != wanted) warned = false;
        wanted = port;
        waiting.add(() -> {
            if (ready()) load.run();
            else blocked.run();
        });
        advance();
    }

    private void advance() {
        if (pending != null) {
            if (timedOut) fail();
            return;
        }
        if (wanted == BLOCKED) {
            fail();
            return;
        }
        if (ready()) {
            drain();
            return;
        }

        int target = wanted;
        Runnable attempt = new Runnable() {
            @Override
            public void run() {
                if (pending != this) return;
                pending = null;
                timedOut = false;
                applied = target;
                advance();
            }
        };
        pending = attempt;
        try {
            driver.start(target, attempt);
        } catch (RuntimeException | LinkageError error) {
            pending = null;
            fail();
            return;
        }
        driver.timeout(() -> {
            // A late completion can still change the global proxy. Never race it with a second override.
            if (pending == attempt) {
                timedOut = true;
                fail();
            }
        });
    }

    private void fail() {
        if (!warned) {
            warned = true;
            driver.warn();
        }
        drain();
    }

    private void drain() {
        List<Runnable> queued = new ArrayList<>(waiting);
        waiting.clear();
        for (Runnable action : queued) action.run();
    }
}
