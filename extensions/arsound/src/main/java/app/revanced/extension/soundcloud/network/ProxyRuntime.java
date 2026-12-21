package app.revanced.extension.soundcloud.network;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;

import app.revanced.extension.shared.Logger;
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
            synchronized (LOCK) {
                ensureLocked(null);
            }
            return null;
        }
        String problem = config.error();
        if (problem != null) {
            synchronized (LOCK) {
                ensureLocked(null);
            }
            reportProblem("invalid:" + problem, "Manual proxy is on but its settings are incomplete (" + problem + ")");
            return unavailable();
        }
        LocalProxyRelay running;
        synchronized (LOCK) {
            running = ensureLocked(config);
        }
        if (running == null) return unavailable();
        return new Proxy(Proxy.Type.HTTP, running.address());
    }

    /**
     * Applies the saved settings now: starts or restarts the relay and tells the app's WebViews about the new
     * loopback proxy. Called at startup and after the proxy rows of the settings were saved. The network stacks pick
     * the change up by themselves on their next request; this call mainly updates WebView and logs immediately.
     */
    public static void refresh() {
        LocalProxyRelay running;
        synchronized (LOCK) {
            ProxyConfig config = loadConfig();
            if (config.enabled && config.error() == null) {
                running = ensureLocked(config);
                if (running == null) {
                    reportProblem("start-failed", "Manual proxy is on but the loopback relay could not start");
                }
            } else {
                ensureLocked(null);
                running = null;
            }
        }
        if (running != null) WebViewProxy.apply(running.port());
        else WebViewProxy.clear();
    }

    /** Stops the relay and every tunnel, for example when the app ends its process. */
    public static void shutdown() {
        synchronized (LOCK) {
            ensureLocked(null);
        }
        WebViewProxy.clear();
    }

    /** Must hold {@link #LOCK}. Returns the relay for the wanted config (null means none). */
    private static LocalProxyRelay ensureLocked(ProxyConfig config) {
        ProxyConfig wanted = config != null && config.enabled && config.isValid() ? config : null;
        LocalProxyRelay current = relay;
        if (wanted == null) {
            if (current != null) {
                relay = null;
                current.close();
            }
            return null;
        }
        if (current != null && current.isRunning() && current.upstream().equals(wanted)) return current;
        if (current != null) {
            relay = null;
            current.close();
        }
        try {
            LocalProxyRelay next = new LocalProxyRelay(wanted,
                    message -> Logger.printInfo(() -> message));
            next.start();
            relay = next;
            reportedProblem = null;
            Logger.printInfo(() -> "Manual proxy: " + wanted.type.label() + " " + wanted.authority()
                    + (wanted.hasCredentials() ? " with authentication" : "") + " on 127.0.0.1:" + next.port());
            return next;
        } catch (IOException | RuntimeException ex) {
            relay = null;
            reportProblem("start-failed", "Manual proxy: could not start the loopback relay: " + ex);
            return null;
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
