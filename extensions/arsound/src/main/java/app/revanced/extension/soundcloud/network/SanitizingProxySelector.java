package app.revanced.extension.soundcloud.network;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Drops the proxy that Android invents from a broken system proxy whose port is 0 (#195).
 * <p>
 * A VPN client may publish a {@code ProxyInfo} of {@code 127.0.0.1:0}. Android copies it into the Java
 * properties, and its own {@code ProxySelectorImpl} treats a port of 0 as "no port", substituting the
 * default port of the scheme: every HTTPS request is then sent to {@code 127.0.0.1:443}, which refuses
 * the connection. Chrome ignores such a proxy and uses the VPN directly, so the browser sign-in works
 * while OkHttp inside the app fails with {@code ConnectException}.
 * <p>
 * The filtering itself is plain Java, so it is tested on the JVM: a proxy with no port is dropped, and a
 * proxy on the host of a system proxy with no port is dropped too. A working local proxy (a real port) is
 * left alone. When nothing is left, the request goes direct.
 */
public final class SanitizingProxySelector extends ProxySelector {
    private final ProxySelector delegate;
    private final Supplier<InetSocketAddress> systemProxy;
    private final Consumer<String> warn;
    private volatile boolean warned;

    /**
     * @param delegate    The selector whose answer is filtered; null means "no proxy at all".
     * @param systemProxy The system proxy as it is now, re-read on every request (a VPN may connect later).
     * @param warn        Where one diagnostic line goes when a proxy is dropped.
     */
    public SanitizingProxySelector(ProxySelector delegate, Supplier<InetSocketAddress> systemProxy, Consumer<String> warn) {
        this.delegate = delegate;
        this.systemProxy = systemProxy;
        this.warn = warn;
    }

    /**
     * The system proxy from the Java properties that Android sets from the LinkProperties of the active
     * network. A missing or unparsable port counts as 0: as broken as no port, and a valid port for
     * {@link InetSocketAddress} ({@code -1} would throw).
     */
    public static InetSocketAddress systemProxyFromProperties() {
        String host = System.getProperty("https.proxyHost");
        String port = System.getProperty("https.proxyPort");
        if (host == null || host.isEmpty()) {
            host = System.getProperty("http.proxyHost");
            port = System.getProperty("http.proxyPort");
        }
        if (host == null || host.isEmpty()) return null;
        int number;
        try {
            number = port == null ? 0 : Integer.parseInt(port.trim());
        } catch (NumberFormatException ex) {
            number = 0;
        }
        return InetSocketAddress.createUnresolved(host, number > 0 && number <= 65535 ? number : 0);
    }

    /** Replaces the JVM-wide selector, which {@code HttpURLConnection} uses, unless it is already sanitized. */
    public static void installDefault(Consumer<String> warn) {
        ProxySelector current = ProxySelector.getDefault();
        if (current instanceof SanitizingProxySelector) return;
        ProxySelector.setDefault(new SanitizingProxySelector(
                current, SanitizingProxySelector::systemProxyFromProperties, warn));
    }

    @Override
    public List<Proxy> select(URI uri) {
        List<Proxy> chosen;
        try {
            chosen = delegate == null ? null : delegate.select(uri);
        } catch (RuntimeException ex) {
            chosen = null;
        }
        InetSocketAddress system;
        try {
            system = systemProxy == null ? null : systemProxy.get();
        } catch (RuntimeException ex) {
            system = null;
        }
        return sanitize(chosen, system, defaultPort(uri), this::warnOnce);
    }

    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException failure) {
        if (delegate != null) delegate.connectFailed(uri, address, failure);
    }

    private void warnOnce(String message) {
        if (warned) return;
        warned = true;
        if (warn != null) warn.accept(message);
    }

    /** The port Android's selector substitutes for a proxy without one: the default of the scheme. */
    private static int defaultPort(URI uri) {
        String scheme = uri == null ? null : uri.getScheme();
        return "https".equalsIgnoreCase(scheme) ? 443 : 80;
    }

    /** The pure part of {@link #select}: what to keep from the selector's answer. */
    public static List<Proxy> sanitize(
            List<Proxy> chosen, InetSocketAddress systemProxy, int schemeDefaultPort, Consumer<String> warn) {
        if (chosen == null) return Collections.singletonList(Proxy.NO_PROXY);
        boolean systemHasNoPort = systemProxy != null && systemProxy.getPort() <= 0;
        List<Proxy> kept = new ArrayList<>(chosen.size());
        for (Proxy proxy : chosen) {
            if (proxy == null) continue;
            if (proxy.type() == Proxy.Type.DIRECT) {
                kept.add(proxy);
                continue;
            }
            SocketAddress address = proxy.address();
            if (address instanceof InetSocketAddress) {
                InetSocketAddress socket = (InetSocketAddress) address;
                if (socket.getPort() <= 0) {
                    if (warn != null) warn.accept("Dropping proxy " + proxy + ": it has no port");
                    continue;
                }
                // Only the port Android made up is suspicious; a real local proxy keeps its own port.
                if (systemHasNoPort && socket.getPort() == schemeDefaultPort && sameHost(socket, systemProxy)) {
                    if (warn != null) {
                        warn.accept("Dropping proxy " + proxy + ": the system proxy " + systemProxy + " has no port");
                    }
                    continue;
                }
            }
            kept.add(proxy);
        }
        return kept.isEmpty() ? Collections.singletonList(Proxy.NO_PROXY) : kept;
    }

    private static boolean sameHost(InetSocketAddress first, InetSocketAddress second) {
        if (first.getHostString().equalsIgnoreCase(second.getHostString())) return true;
        return first.getAddress() != null && first.getAddress().equals(second.getAddress());
    }
}
