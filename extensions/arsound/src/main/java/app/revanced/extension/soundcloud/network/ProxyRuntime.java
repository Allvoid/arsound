package app.revanced.extension.soundcloud.network;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.network.proxy.LocalProxyRelay;
import app.revanced.extension.soundcloud.network.proxy.ProxyConfig;
import app.revanced.extension.soundcloud.network.proxy.ProxyType;
import app.revanced.extension.soundcloud.settings.Settings;

/**
 * Connects the saved manual proxy settings to the loopback relay and to every network stack of the app.
 * <p>
 * {@link RoutingProxySelector} asks {@link #route(ProxyConfig)} for every request: while a valid proxy is switched
 * on it answers with the relay's loopback HTTP address, so OkHttp and HttpURLConnection (and through it ExoPlayer
 * and the extension's own requests) all go there. While the switch is off, or the stored address is unusable, it
 * answers null and the ordinary system proxy route is used. A changed setting restarts the relay and drops the old
 * tunnels, so no connection keeps using the previous proxy.
 */
public final class ProxyRuntime {
    /** A closed loopback port; a request with an unusable enabled proxy fails here instead of leaking out directly. */
    private static final int UNAVAILABLE_PORT = 1;
    private static final Object LOCK = new Object();
    private static LocalProxyRelay relay;
    private static String reportedProblem;

    private ProxyRuntime() {
    }

    /** Re-check under the relay lock on the main thread. An obsolete worker update must never clear a newer route. */
    static int webViewPort() {
        synchronized (LOCK) {
            ProxyConfig config = loadConfig();
            if (!config.enabled) return WebViewRoute.DIRECT;
            if (relay == null || !relay.isRunning() || !relay.upstream().equals(config)) return WebViewRoute.BLOCKED;
            return relay.port();
        }
    }

    /** The proxy saved in the preferences, including the switch. */
    public static ProxyConfig loadConfig() {
        return new ProxyConfig(
                Settings.isProxyEnabled(),
                ProxyType.fromStored(Settings.getProxyType()),
                Settings.getProxyHost(),
                Settings.getProxyPort(),
                Settings.getProxyUsername(),
                Settings.getProxyPassword());
    }

    /**
     * The proxy OkHttp or HttpURLConnection must use for the next request, or null to use the ordinary system route.
     * Called on network threads; starts, keeps or stops the loopback relay to match {@code config}.
     */
    public static Proxy route(ProxyConfig config) {
        if (config == null || !config.enabled) {
            RelayUpdate update;
            synchronized (LOCK) {
                update = ensureLocked(null);
            }
            finishAsync(update);
            return null;
        }
        String problem = config.error();
        if (problem != null) {
            RelayUpdate update;
            synchronized (LOCK) {
                update = ensureLocked(null);
            }
            finishAsync(update);
            reportProblem("invalid:" + problem, "Manual proxy is on but its settings are incomplete (" + problem + ")");
            return unavailable();
        }
        RelayUpdate update;
        synchronized (LOCK) {
            update = ensureLocked(config);
        }
        finishAsync(update);
        if (update.running == null) return unavailable();
        return new Proxy(Proxy.Type.HTTP, update.running.address());
    }

    /**
     * Applies the saved settings now: starts or restarts the relay and tells the app's WebViews about the new
     * loopback proxy. Called at startup and after the proxy rows of the settings were saved. The network stacks pick
     * the change up by themselves on their next request; this call mainly updates WebView and logs immediately.
     */
    public static void refresh() {
        RelayUpdate update;
        synchronized (LOCK) {
            ProxyConfig config = loadConfig();
            if (config.enabled && config.error() == null) {
                update = ensureLocked(config);
                if (update.running == null) {
                    reportProblem("start-failed", "Manual proxy is on but the loopback relay could not start");
                }
            } else {
                update = ensureLocked(null);
            }
        }
        closeAsync(update.stopped);
        WebViewProxy.refresh();
    }

    /**
     * Called when the user changes a proxy setting in the UI: applies the new relay/WebView configuration and tells
     * {@link RegionGuard} to forget the previous route's country immediately.
     */
    public static void onSettingsChanged() {
        refresh();
        RegionGuard.onRouteChanged();
    }

    /** Stops the relay and every tunnel synchronously, for example when the app ends its process. */
    public static void shutdown() {
        RelayUpdate update;
        synchronized (LOCK) {
            update = ensureLocked(null);
        }
        if (update.stopped != null) update.stopped.close();
        WebViewProxy.refresh();
    }

    private static final class RelayUpdate {
        final LocalProxyRelay running;
        final LocalProxyRelay stopped;
        final boolean changed;

        RelayUpdate(LocalProxyRelay running, LocalProxyRelay stopped, boolean changed) {
            this.running = running;
            this.stopped = stopped;
            this.changed = changed;
        }
    }

    /** Must hold {@link #LOCK}. Returns the relay for the wanted config and any old relay to close outside the lock. */
    private static RelayUpdate ensureLocked(ProxyConfig config) {
        ProxyConfig wanted = config != null && config.enabled && config.isValid() ? config : null;
        LocalProxyRelay current = relay;
        if (wanted == null) {
            if (current != null) {
                relay = null;
                return new RelayUpdate(null, current, true);
            }
            return new RelayUpdate(null, null, false);
        }
        if (current != null && current.isRunning() && current.upstream().equals(wanted)) {
            return new RelayUpdate(current, null, false);
        }
        LocalProxyRelay old = current;
        if (current != null) relay = null;
        try {
            LocalProxyRelay next = new LocalProxyRelay(wanted,
                    message -> Logger.printInfo(() -> message));
            next.start();
            relay = next;
            reportedProblem = null;
            Logger.printInfo(() -> "Manual proxy: " + wanted.type.label() + " " + wanted.authority()
                    + (wanted.hasCredentials() ? " with authentication" : "") + " on 127.0.0.1:" + next.port());
            return new RelayUpdate(next, old, true);
        } catch (IOException | RuntimeException ex) {
            relay = null;
            reportProblem("start-failed", "Manual proxy: could not start the loopback relay: " + ex);
            return new RelayUpdate(null, old, old != null);
        }
    }

    private static void finishAsync(RelayUpdate update) {
        closeAsync(update.stopped);
        if (!update.changed) return;
        WebViewProxy.refresh();
    }

    /** Stops an old relay off the caller's thread so UI interactions never wait on accept-thread shutdown. */
    private static void closeAsync(LocalProxyRelay stopped) {
        if (stopped == null) return;
        try {
            Utils.runOnBackgroundThread(stopped::close);
        } catch (RuntimeException ex) {
            stopped.close();
        }
    }

    private static Proxy unavailable() {
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", UNAVAILABLE_PORT));
    }

    private static void reportProblem(String key, String message) {
        if (key.equals(reportedProblem)) return;
        reportedProblem = key;
        Logger.printInfo(() -> message);
    }
}
