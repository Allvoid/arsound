package app.revanced.extension.soundcloud.network.proxy;

import java.util.Locale;

/**
 * The proxy protocols a user can choose. The stored names are part of the settings; they must not change.
 * <p>
 * HTTP and HTTPS are proxies spoken to in HTTP (HTTPS encrypts the connection to the proxy itself with TLS).
 * SOCKS4 is used as SOCKS4a when the target is a name, so the proxy resolves it; SOCKS5 always sends a name as a
 * name. Both SOCKS versions keep the target name out of the phone's DNS.
 */
public enum ProxyType {
    HTTP("http", 8080),
    HTTPS("https", 443),
    SOCKS4("socks4", 1080),
    SOCKS5("socks5", 1080);

    private final String stored;
    private final int defaultPort;

    ProxyType(String stored, int defaultPort) {
        this.stored = stored;
        this.defaultPort = defaultPort;
    }

    /** The value saved in the preferences. */
    public String stored() {
        return stored;
    }

    /** The port assumed when the user leaves it out, as in an address pasted with no port. */
    public int defaultPort() {
        return defaultPort;
    }

    public boolean isSocks() {
        return this == SOCKS4 || this == SOCKS5;
    }

    /** The name shown in the settings: HTTP, HTTPS, SOCKS4 or SOCKS5. */
    public String label() {
        return stored.toUpperCase(Locale.ROOT);
    }

    /**
     * The type stored under {@code stored}; HTTP for a missing or unknown value, as a hand-edited settings file
     * could hold one. {@code socks4a} and {@code socks5h} are accepted as aliases: they mean the same here.
     */
    public static ProxyType fromStored(String stored) {
        if (stored == null) return HTTP;
        switch (stored.trim().toLowerCase(Locale.ROOT)) {
            case "https":
                return HTTPS;
            case "socks4":
            case "socks4a":
                return SOCKS4;
            case "socks5":
            case "socks5h":
                return SOCKS5;
            case "http":
            default:
                return HTTP;
        }
    }
}
