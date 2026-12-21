package app.revanced.extension.soundcloud.network;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import app.revanced.extension.soundcloud.network.proxy.ProxyConfig;

/**
 * The JVM-wide and per-OkHttp-client proxy selector. While the user's manual proxy is on, every URI gets the
 * loopback relay as its HTTP proxy; while it is off, the answer is the sanitized system proxy as before
 * ({@link SanitizingProxySelector} drops broken port-0 system proxies).
 * <p>
 * A fresh manual proxy is read on every selection, so changing or importing the settings and turning the switch off
 * apply to existing clients without rebuilding them. One instance is kept per client (and as the JVM default), never
 * stacked.
 */
public final class RoutingProxySelector extends ProxySelector {
    private final ProxySelector fallback;

    private RoutingProxySelector(ProxySelector fallback) {
        this.fallback = fallback;
    }

    /** Wraps a client's selector unless it is already a routing one. */
    public static ProxySelector wrap(ProxySelector current,
                                     Supplier<InetSocketAddress> systemProxy, Consumer<String> warn) {
        if (current instanceof RoutingProxySelector) return current;
        ProxySelector fallback = current instanceof SanitizingProxySelector
                ? current
                : new SanitizingProxySelector(current, systemProxy, warn);
        return new RoutingProxySelector(fallback);
    }

    /** Replaces the JVM-wide selector (used by HttpURLConnection) unless a routing one is installed already. */
    public static void installDefault(Consumer<String> warn) {
        ProxySelector current = ProxySelector.getDefault();
        if (current instanceof RoutingProxySelector) return;
        ProxySelector.setDefault(wrap(current, SanitizingProxySelector::systemProxyFromProperties, warn));
    }

    @Override
    public List<Proxy> select(URI uri) {
        Proxy configured = ProxyRuntime.route(ProxyRuntime.loadConfig());
        if (configured != null) return Collections.singletonList(configured);
        if (fallback == null) return Collections.singletonList(Proxy.NO_PROXY);
        try {
            List<Proxy> chosen = fallback.select(uri);
            return chosen == null ? Collections.singletonList(Proxy.NO_PROXY) : chosen;
        } catch (RuntimeException ex) {
            return Collections.singletonList(Proxy.NO_PROXY);
        }
    }

    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException failure) {
        if (fallback != null) fallback.connectFailed(uri, address, failure);
    }
}
