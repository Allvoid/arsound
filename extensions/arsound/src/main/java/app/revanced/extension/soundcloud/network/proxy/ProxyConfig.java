package app.revanced.extension.soundcloud.network.proxy;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

/**
 * One manual proxy as the user entered it. Immutable and free of Android types, so the protocol code and its tests
 * can use it on a plain JVM.
 * <p>
 * {@link #enabled} is the switch in the settings; the other fields are kept while it is off, so turning the proxy
 * off and on again needs no retyping. {@link #error()} says what is wrong with a value before it is saved or dialled;
 * the password is never put into {@link #toString()} or {@link #display()}.
 */
public final class ProxyConfig {
    /** A host name or address as written, without the brackets around an IPv6 address. */
    public final String host;
    public final int port;
    public final ProxyType type;
    public final String username;
    public final String password;
    public final boolean enabled;

    public ProxyConfig(boolean enabled, ProxyType type, String host, int port, String username, String password) {
        this.enabled = enabled;
        this.type = type == null ? ProxyType.HTTP : type;
        String cleanHost = host == null ? "" : host.trim();
        if (cleanHost.length() > 2 && cleanHost.charAt(0) == '[' && cleanHost.charAt(cleanHost.length() - 1) == ']') {
            cleanHost = cleanHost.substring(1, cleanHost.length() - 1);
        }
        this.host = cleanHost;
        this.port = port;
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
    }

    /** A switched-on proxy, for tests and for checking the values typed into the dialog before they are saved. */
    public static ProxyConfig of(ProxyType type, String host, int port, String username, String password) {
        return new ProxyConfig(true, type, host, port, username, password);
    }

    /** The same proxy with the switch set as given. */
    public ProxyConfig withEnabled(boolean enabled) {
        if (enabled == this.enabled) return this;
        return new ProxyConfig(enabled, type, host, port, username, password);
    }

    /** True when the user entered a username or a password. */
    public boolean hasCredentials() {
        return !username.isEmpty() || !password.isEmpty();
    }

    /**
     * What keeps this proxy from being dialled: {@code "host"}, {@code "port"} or {@code "credentials"}; null when
     * the values are usable. The switch is not checked here: a saved proxy can be checked while it is off.
     */
    public String error() {
        if (host.isEmpty()) return "host";
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= ' ' || c == '/' || c == '\\' || c == '@' || c == '?' || c == '#') return "host";
        }
        if (host.indexOf(':') >= 0) {
            // A colon is only an IPv6 address here, not a "host:port" typed into the wrong field.
            try {
                if (!(InetAddress.getByName(host) instanceof Inet6Address)) return "host";
            } catch (Exception ex) {
                return "host";
            }
        }
        if (port < 1 || port > 65535) return "port";

        int userBytes = username.getBytes(StandardCharsets.UTF_8).length;
        int passwordBytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (passwordBytes > 0 && username.isEmpty()) return "credentials";
        if (type == ProxyType.SOCKS5) {
            // RFC 1929: the lengths of the user name and the password are one byte each.
            if (userBytes > 255 || passwordBytes > 255) return "credentials";
        } else if (type == ProxyType.SOCKS4) {
            // RFC 1928's predecessor carries the user id as a NUL-terminated string.
            if (userBytes > 255) return "credentials";
        } else {
            // RFC 7617: the user name cannot contain a colon; keep the header well below any size limit.
            if (username.indexOf(':') >= 0 || userBytes > 1024 || passwordBytes > 1024) return "credentials";
        }
        return null;
    }

    /** True when every value is usable, whether the switch is on or off. */
    public boolean isValid() {
        return error() == null;
    }

    /** {@code host:port}, with an IPv6 address in brackets: the form HTTP and SOCKS requests use. */
    public String authority() {
        return authority(host, port);
    }

    /** The address of a target as an authority: IPv6 literals are bracketed. */
    public static String authority(String host, int port) {
        String clean = host == null ? "" : host;
        if (clean.indexOf(':') >= 0 && !(clean.startsWith("[") && clean.endsWith("]"))) clean = "[" + clean + "]";
        return clean + ":" + port;
    }

    /** The type and address for the settings row; never the login or the password. */
    public String display() {
        if (host.isEmpty()) return type.label();
        return type.label() + " · " + authority() + (hasCredentials() ? " · " + (password.isEmpty() ? "user" : "auth") : "");
    }

    /**
     * Parses a proxy address written as a link: {@code http://user:password@host:8080},
     * {@code https://host:443}, {@code socks4://host:1080}, {@code socks5://user:password@host:1080}. Without a
     * scheme the given type is assumed; without a port the type's usual port is used. Null when the text is not
     * such an address (a path or a query after it, an unknown scheme, an empty host).
     */
    public static ProxyConfig parse(String address, ProxyType typeIfNoScheme, boolean enabled) {
        if (address == null) return null;
        String text = address.trim();
        if (text.isEmpty()) return null;
        ProxyType fallback = typeIfNoScheme == null ? ProxyType.HTTP : typeIfNoScheme;
        if (text.indexOf("://") < 0) text = fallback.stored() + "://" + text;
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException ex) {
            return null;
        }
        ProxyType type = typeOfScheme(uri.getScheme());
        if (type == null) return null;
        String uriHost = uri.getHost();
        if (uriHost == null || uriHost.trim().isEmpty()) return null;
        if (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath())) return null;
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) return null;
        int port = uri.getPort();
        if (port == -1) port = type.defaultPort();
        String userInfo = uri.getUserInfo();
        String username = "";
        String password = "";
        if (userInfo != null) {
            int colon = userInfo.indexOf(':');
            if (colon < 0) {
                username = userInfo;
            } else {
                username = userInfo.substring(0, colon);
                password = userInfo.substring(colon + 1);
            }
        }
        return new ProxyConfig(enabled, type, uriHost, port, username, password);
    }

    /** A pasted authority supplies its own port. Explicit URL credentials replace the entire pair. */
    public ProxyConfig fromEditor(String address, String portText, String user, String secret, boolean passwordEdited) {
        address = address.trim();
        int colon = address.lastIndexOf(':');
        boolean combined = address.contains("://") || address.contains("@")
                || (colon > 0 && (address.indexOf(':') == colon || address.charAt(colon - 1) == ']'));
        ProxyConfig endpoint;
        if (combined) {
            endpoint = parse(address, type, enabled);
            if (endpoint == null || address.contains("@")) return endpoint;
        } else {
            int number;
            try {
                number = portText.trim().isEmpty() ? type.defaultPort() : Integer.parseInt(portText.trim());
            } catch (NumberFormatException invalid) {
                number = -1;
            }
            endpoint = new ProxyConfig(enabled, type, address, number, "", "");
        }
        // Never forward a pre-filled password to another server, even when only the port changed.
        boolean same = endpoint.host.equalsIgnoreCase(host) && endpoint.port == port && endpoint.type == type;
        return new ProxyConfig(enabled, endpoint.type, endpoint.host, endpoint.port, user.trim(),
                same || passwordEdited ? secret : "");
    }

    private static ProxyType typeOfScheme(String scheme) {
        if (scheme == null) return null;
        switch (scheme.toLowerCase(Locale.ROOT)) {
            case "http":
                return ProxyType.HTTP;
            case "https":
                return ProxyType.HTTPS;
            case "socks4":
            case "socks4a":
                return ProxyType.SOCKS4;
            case "socks5":
            case "socks5h":
                return ProxyType.SOCKS5;
            default:
                return null;
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ProxyConfig)) return false;
        ProxyConfig that = (ProxyConfig) other;
        return enabled == that.enabled && port == that.port && type == that.type && host.equals(that.host)
                && username.equals(that.username) && password.equals(that.password);
    }

    @Override
    public int hashCode() {
        return Objects.hash(enabled, type, host, port, username, password);
    }

    /** For logs: whether there is a login and a password, never their text. */
    @Override
    public String toString() {
        return "ProxyConfig{enabled=" + enabled + ", type=" + type + ", host=" + host + ", port=" + port
                + ", username=" + (username.isEmpty() ? "none" : "set")
                + ", password=" + (password.isEmpty() ? "none" : "set") + "}";
    }
}
