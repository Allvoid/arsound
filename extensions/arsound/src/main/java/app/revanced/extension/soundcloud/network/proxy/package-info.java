/**
 * The manual proxy: one upstream proxy for every request of the app, of any supported type and with or without
 * authentication. Everything here is plain Java (no Android imports), so the protocols and the relay are tested on
 * the JVM.
 *
 * <p>User view: Settings → Arsound → Network → Proxy. The user switches a proxy on and picks HTTP, HTTPS, SOCKS4 or
 * SOCKS5, enters the server and port, and optionally a login and password. "Check the proxy" opens a tunnel and
 * fetches Cloudflare's trace over TLS through it, showing the exit address and country or the reason it failed.
 *
 * <p>Classes:
 * <ul>
 * <li>{@code ProxyType}, {@code ProxyConfig} - the immutable choice: protocol, host, port, login, password, switch;
 * validation and parsing of a pasted {@code scheme://user:password@host:port} link. Secrets never appear in
 * {@code toString()} or the display form.</li>
 * <li>{@code ProxyConnector} - the proxy protocols themselves: HTTP CONNECT, CONNECT over TLS (an HTTPS proxy),
 * SOCKS4a (user id), SOCKS5 (no authentication or username/password, IPv4, IPv6 and remote DNS). Returns a socket
 * already connected to the target; TLS to the target is layered on top by the caller, so it stays end to end.</li>
 * <li>{@code LocalProxyRelay} - a loopback HTTP proxy that every app client is pointed at (through
 * {@code network.ProxyRuntime} and {@code network.RoutingProxySelector}). It forwards CONNECT tunnels (all HTTPS
 * traffic and every SOCKS request) and plain HTTP requests to the configured upstream proxy, adding its
 * credentials. Binding only to 127.0.0.1 on a random port keeps it local to the phone; the runtime closes it when
 * the proxy settings change, dropping the old tunnels.</li>
 * <li>{@code ProxyTester} - the "Check the proxy" action: opens a tunnel with the same connector, performs TLS to
 * {@code www.cloudflare.com}, fetches {@code /cdn-cgi/trace} and reports the stage (works, unreachable, wrong
 * credentials, proxy error, check site failed), the time and the exit IP and country.</li>
 * <li>{@code Base64Encoder} - RFC 4648 Base64 for the HTTP Basic {@code Proxy-Authorization}, independent of the
 * Android API level.</li>
 * </ul>
 *
 * <p>Gotchas:
 * <ul>
 * <li>Never put the password, or the Basic token made from it, into a log line, an exception message or a settings
 * summary. {@code ProxyConfig} only tells whether credentials are set.</li>
 * <li>A plain HTTP request through an HTTP/HTTPS upstream proxy is sent in absolute form with our
 * {@code Proxy-Authorization}; through SOCKS it is sent in origin form to the tunnel. One exchange uses one
 * upstream connection ({@code Connection: close}); tunnels keep their bytes untouched.</li>
 * <li>SOCKS4 has only a user id (sent from the username field); SOCKS5 and HTTP use username and password.</li>
 * </ul>
 */
package app.revanced.extension.soundcloud.network.proxy;
