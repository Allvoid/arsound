/**
 * Network layer: the manual proxy, custom DNS, the region guard, the network status icon, the bot-protection prompt
 * and shared covers.
 *
 * <p>User view: one manual proxy (HTTP, HTTPS, SOCKS4 or SOCKS5, with or without a login and password) for every
 * request of the app, with a button that checks it and shows the exit IP and country; DNS-over-HTTPS or plain DNS for
 * the whole app; requests to SoundCloud are stopped while the app is online from an IP of a chosen country (Russia by
 * default); a small crossed-out globe above the player says "no
 * network" or "SoundCloud is switched off on this IP"; DataDome's device check asks before it opens; a cover that two
 * image loaders ask for at once is downloaded once.
 *
 * <p>Entry points (Kotlin side: {@code network/NetworkPatch.kt}):
 * <ul>
 * <li>{@code ProxyRuntime.route(ProxyConfig)} / {@code refresh()} - carries the manual proxy settings to the loopback
 * relay ({@code network.proxy.LocalProxyRelay}) and to the WebView proxy override ({@code WebViewProxy}, through
 * AndroidX WebKit when SoundCloud includes it). {@code RoutingProxySelector} returns the relay's loopback HTTP address
 * for every request while a valid proxy is on, and otherwise delegates to the sanitized system selector. It is
 * installed both as the JVM default (HttpURLConnection, ExoPlayer data sources, the extension's own requests) and on
 * every OkHttp builder; the builder's explicit {@code proxy} is cleared so no client can pin itself direct.</li>
 * <li>{@code NetworkPatch.onBuild(Object builder)} - called at the start of {@code OkHttpClient.Builder.build()}, so it
 * reaches every OkHttp client of the app. It adds one named interceptor ({@code RequestGate}: developer delay, then
 * for covers {@code RegionGuard.throwIfBlocked} and {@code SharedArtwork}, with {@code OfflineArtwork} answering from
 * the covers kept on disk when the network fails; for the rest {@code RegionGuard.throwIfBlocked} and
 * {@code power.PowerSavingPatch.isBackgroundReportBlocked}; the answer of a like sent to the server
 * ({@code /likes/tracks|playlists/create|delete}) goes to the log through {@code LikeWrites}, and a refusal in the 400s
 * shows a toast: SoundCloud takes a like back without a word when the server says no) and wraps the {@code Dns} with
 * {@code CustomDns.lookup}. The builder checks for the adapter classes so a client copied with
 * {@code newBuilder()} does not wrap them twice. The interceptor handles cancellation as an {@code IOException}.</li>
 * <li>{@code RegionGuard.isConnected(boolean)} - every {@code return} of SoundCloud's "is the network connected" check
 * passes through it, so the app also sees "offline" while the guard blocks.</li>
 * <li>{@code DataDomePrompt.start(Context, Intent)} - replaces the start of the DataDome check screen.</li>
 * </ul>
 *
 * <p>Main classes: {@code CustomDns} with {@code DohResolver} and {@code PlainDnsResolver} (both extend
 * {@code DnsResolver}; {@code DnsMessage} and {@code DnsLookup} are the wire format); {@code RegionGuard} with
 * {@code RegionState}, {@code CountryTrace} (Cloudflare trace), {@code NetworkWatcher}, {@code IpCountry}, and the
 * messages {@code BlockNotice}; {@code NetworkBanner} with {@code GlobeDrawable}. The manual proxy itself lives in
 * {@code network.proxy}: {@code ProxyConfig}, {@code ProxyType}, {@code ProxyConnector}, {@code LocalProxyRelay} and
 * {@code ProxyTester}.
 *
 * <p>Settings (in {@code settings.Settings}, screens {@code NetworkScreen}, {@code DnsRows}, {@code RegionGuardRows}):
 * {@code proxy_enabled}, {@code proxy_type}, {@code proxy_host}, {@code proxy_port}, {@code proxy_username},
 * {@code proxy_password} (the proxy rows are {@code ProxyRows}); {@code custom_dns}, {@code dns_mode}, {@code dns_preset},
 * {@code custom_doh_url}, {@code custom_dns_servers},
 * {@code region_guard}, {@code region_guard_countries}, {@code region_recheck_on_change},
 * {@code region_recheck_periodic}, {@code network_banner}, {@code datadome_prompt} and the developer option
 * {@code developer_network_delay_seconds}.
 *
 * <p>Gotchas:
 * <ul>
 * <li>OkHttp classes are not on the compile path; everything goes through reflection and {@code Proxy}. An OkHttp
 * interceptor may throw only {@code IOException} or unchecked exceptions; {@code RequestGate.intercept} unwraps
 * everything else, otherwise the app crashes on a cancelled download.</li>
 * <li>While the country check runs, requests wait; they must never go out before the answer.</li>
 * <li>The custom resolver never breaks the network: if the chosen server fails, the system resolver answers.</li>
 * <li>While the manual proxy is on, {@code CustomDns.lookup} returns null: the proxy resolves target names (HTTP
 * CONNECT, SOCKS4a, SOCKS5), so a custom DNS query would only leak the name directly. {@code NetDiagRunner} sends
 * its HTTPS probe through the proxy too.</li>
 * <li>{@code NetworkBanner.onActivityResumed/onActivityPaused} are wired in {@code update.UpdateChecker}'s screen
 * hooks, not by a patch.</li>
 * </ul>
 */
package app.revanced.extension.soundcloud.network;
