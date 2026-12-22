package app.revanced.extension.soundcloud.network;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;

import okhttp3.Dns;
import okhttp3.Interceptor;
import okhttp3.Response;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.power.PowerSavingPatch;
import app.revanced.extension.soundcloud.settings.Settings;
import app.revanced.extension.soundcloud.shared.Reflect;

/**
 * Entry point injected into {@code OkHttpClient.Builder.build()}, so it reaches every OkHttp client
 * of SoundCloud: API, streaming, images and downloads.
 * <p>
 * It adds the developer options that make the network worse (offline, bad, slow, a free delay), to reproduce a poor
 * connection on a fast network, the region guard, the custom DNS, and one shared download per cover ({@link SharedArtwork}).
 */
@SuppressWarnings("unused")
public final class NetworkPatch {
    private static final String INTERCEPTOR_NAME = "ArsoundNetworkInterceptor";
    private static final String DNS_NAME = "ArsoundDns";
    /** Decides which requests fail in the simulated bad network; the same seed as on the desktop. */
    private static final java.util.Random FAULT_RANDOM = new java.util.Random(1);

    private NetworkPatch() {
    }

    /**
     * Wraps the resolver of the client. The custom server is checked on every lookup, so the option
     * applies without a restart; while it is off, or fails, the original resolver answers.
     */
    private static void installDns(Object builder, ClassLoader loader) throws Exception {
        Class<?> dnsClass = Class.forName("okhttp3.Dns", false, loader);
        Field dnsField = Reflect.field(builder.getClass(), f -> f.getType() == dnsClass && !Modifier.isStatic(f.getModifiers()));
        if (dnsField == null) throw new NoSuchFieldException("OkHttpClient.Builder.dns");
        Object original = dnsField.get(builder);
        if (original instanceof CustomDnsAdapter) return;
        Field systemField = Reflect.field(dnsClass, f -> f.getType() == dnsClass && Modifier.isStatic(f.getModifiers()));
        Dns fallback = (Dns) (original != null ? original : (systemField != null ? systemField.get(null) : null));
        dnsField.set(builder, new CustomDnsAdapter(fallback));
    }

    /**
     * Wraps the proxy selector of the client: the user's manual proxy first (through the loopback relay), otherwise
     * the system proxy, without the broken port-0 system proxy (#195). See {@link RoutingProxySelector} and
     * {@link SanitizingProxySelector}. The builder's explicit proxy is cleared so that every client follows the
     * selector, including one that called {@code proxy(Proxy.NO_PROXY)} and clients built before the setting changed.
     */
    private static void installProxySelector(Object builder) throws Exception {
        Field proxyField = Reflect.field(builder.getClass(),
                f -> f.getType() == ProxySelector.class && !Modifier.isStatic(f.getModifiers()));
        if (proxyField == null) throw new NoSuchFieldException("OkHttpClient.Builder.proxySelector");
        ProxySelector current = (ProxySelector) proxyField.get(builder);
        // A fresh Builder leaves the field null, and OkHttp itself would then fall back to the system
        // selector: wrap that one instead of turning every request into a direct one.
        if (current == null) current = ProxySelector.getDefault();
        ProxySelector routing = RoutingProxySelector.wrap(
                current, SanitizingProxySelector::systemProxyFromProperties,
                message -> Logger.printInfo(() -> message));
        proxyField.set(builder, routing);
        Field explicitProxy = Reflect.field(builder.getClass(),
                f -> f.getType() == Proxy.class && !Modifier.isStatic(f.getModifiers()));
        if (explicitProxy != null) explicitProxy.set(builder, null);
    }

    /**
     * Injection point: the start of the app. Installs the manual/system routing selector for
     * {@code HttpURLConnection} (which does not go through OkHttp: the update check, ExoPlayer's data sources and
     * the extension's own requests) and starts the manual proxy relay if it is switched on.
     */
    public static void onApplicationCreate() {
        RoutingProxySelector.installDefault(message -> Logger.printInfo(() -> message));
        ProxyRuntime.refresh();
    }

    private static final class CustomDnsAdapter implements Dns {
        private final Dns fallback;

        CustomDnsAdapter(Dns fallback) {
            this.fallback = fallback;
        }

        @Override
        public List<InetAddress> lookup(String hostname) throws UnknownHostException {
            List<InetAddress> custom = CustomDns.lookup(hostname);
            if (custom != null) return custom;
            if (fallback != null) return fallback.lookup(hostname);
            throw new UnknownHostException(hostname);
        }

        @Override
        public String toString() {
            return DNS_NAME;
        }
    }

    private static final class GateInterceptor implements Interceptor {
        private final RequestGate gate;

        GateInterceptor(RequestGate gate) {
            this.gate = gate;
        }

        @Override
        public Response intercept(Chain chain) throws IOException {
            try {
                return (Response) gate.intercept(chain);
            } catch (IOException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Error err) {
                throw err;
            } catch (Throwable ex) {
                throw new IOException(ex);
            }
        }

        @Override
        public String toString() {
            return INTERCEPTOR_NAME;
        }
    }

    /** The exception an OkHttp interceptor may throw: IOException and unchecked ones as they are, others wrapped. */
    private static Throwable unwrap(Throwable ex) {
        while (ex instanceof InvocationTargetException && ex.getCause() != null) ex = ex.getCause();
        if (ex instanceof IOException || ex instanceof RuntimeException || ex instanceof Error) return ex;
        return new IOException(ex);
    }

    @SuppressWarnings("unchecked")
    public static void onBuild(Object builder) {
        try {
            ClassLoader loader = builder.getClass().getClassLoader();

            // OkHttpClient.Builder's first List/ArrayList field is interceptors (the second is networkInterceptors).
            Field interceptorsField = Reflect.field(builder.getClass(),
                    f -> List.class.isAssignableFrom(f.getType()) && !Modifier.isStatic(f.getModifiers()));
            if (interceptorsField == null) throw new NoSuchFieldException("OkHttpClient.Builder.interceptors");
            List<Object> interceptors = (List<Object>) interceptorsField.get(builder);
            if (interceptors == null) return;

            // Always wrap the proxy selector and clear any explicit proxy (e.g. client.newBuilder().proxy(NO_PROXY)),
            // even on derived builders that already carry the interceptor.
            installProxySelector(builder);

            // Builders copied with newBuilder() already carry the interceptor; do not stack delays.
            for (Object existing : interceptors) {
                if (existing instanceof GateInterceptor) return;
            }

            RequestGate gate = new RequestGate(loader);
            interceptors.add(new GateInterceptor(gate));
            installDns(builder, loader);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not configure OkHttp client", ex);
        }
    }

    /**
     * What happens to each request on its way out, in this order: the developer delay, then for covers the region
     * guard, the shared download and the kept copy when there is no network, for the rest the region guard and the
     * power saving block of background reports.
     */
    private static final class RequestGate {
        // Looked up once per client: the interceptor runs for every request, reflection lookups there cost battery.
        private final Method requestMethod;
        private final Method proceedMethod;
        private final Field urlField;

        RequestGate(ClassLoader loader) throws Exception {
            Class<?> chainClass = Class.forName("okhttp3.Interceptor$Chain", false, loader);
            Class<?> requestClass = Class.forName("okhttp3.Request", false, loader);
            Class<?> responseClass = Class.forName("okhttp3.Response", false, loader);
            Class<?> httpUrlClass = Class.forName("okhttp3.HttpUrl", false, loader);
            requestMethod = Reflect.method(chainClass, m -> m.getParameterTypes().length == 0 && m.getReturnType() == requestClass);
            proceedMethod = Reflect.method(chainClass, m -> {
                Class<?>[] p = m.getParameterTypes();
                return p.length == 1 && p[0] == requestClass && m.getReturnType() == responseClass;
            });
            urlField = Reflect.field(requestClass, f -> f.getType() == httpUrlClass && !Modifier.isStatic(f.getModifiers()));
            if (requestMethod == null || proceedMethod == null || urlField == null) {
                throw new NoSuchMethodException("OkHttp Interceptor.Chain/Request API missing");
            }
        }

        /** @param chain The {@code okhttp3.Interceptor.Chain}. @return The {@code okhttp3.Response}. */
        Object intercept(Object chain) throws Throwable {
            // OkHttp's Interceptor may only throw IOException. Any other checked exception, such as the wrapper
            // reflection puts around a cancelled download, became UndeclaredThrowableException on OkHttp's thread
            // and closed the app (a cover cancelled while a track was downloaded or a list was scrolled).
            try {
                Object request = requestMethod.invoke(chain);
                IOException simulated = simulateFault(request);

                Object url = urlField.get(request);
                URI uri = URI.create(String.valueOf(url));
                String host = uri.getHost() != null ? uri.getHost() : "";
                String path = uri.getRawPath() != null ? uri.getRawPath() : "";
                SharedArtwork.Call call = () -> {
                    // The simulated outage ends the request where the real one would: after the guards, where the
                    // network is used, so a kept cover and a queued like behave as they do without a network.
                    if (simulated != null) throw simulated;
                    try {
                        return proceedMethod.invoke(chain, request);
                    } catch (InvocationTargetException ex) {
                        // Rethrow the original IOException, OkHttp handles it.
                        throw ex.getCause();
                    }
                };
                if (SharedArtwork.applies(host, path)) {
                    try {
                        RegionGuard.throwIfBlocked(host);
                        return SharedArtwork.load(url.toString(), path, request, call);
                    } catch (IOException ex) {
                        if (ex instanceof java.io.InterruptedIOException || Thread.currentThread().isInterrupted()) throw ex;
                        // No network, or SoundCloud switched off: a cover kept from an earlier download.
                        Object kept = OfflineArtwork.answer(path, request);
                        if (kept != null) return kept;
                        throw ex;
                    }
                }

                RegionGuard.throwIfBlocked(host);
                if (PowerSavingPatch.isBackgroundReportBlocked(host, path)) {
                    throw new IOException("Arsound: background report blocked to save power");
                }
                Object response;
                try {
                    response = call.proceed();
                } catch (IOException ex) {
                    LikeWrites.failed(host, path, request, ex);
                    throw ex;
                }
                LikeWrites.watch(host, path, request, response);
                CloudFrontBlock.watch(host, path, response);
                return response;
            } catch (InvocationTargetException ex) {
                throw unwrap(ex.getCause());
            } catch (IOException | RuntimeException | Error ex) {
                throw ex;
            } catch (Throwable ex) {
                throw unwrap(ex);
            }
        }

        /**
         * The developer options that make the network worse: waits as long as the mode and the free delay say, and
         * returns the failure the request must end with, or null.
         */
        private static IOException simulateFault(Object request) {
            if (Settings.isOfflineModeEnabled()) {
                return new IOException("Arsound: offline mode");
            }
            long delayMs = Settings.getDeveloperRequestDelayMs();
            String mode = Settings.getDeveloperFaultMode();
            if (delayMs <= 0 && FaultSimulation.NONE.equals(mode)) return null;
            FaultSimulation.Verdict verdict = FaultSimulation.decide(mode, delayMs, FAULT_RANDOM.nextDouble());
            if (verdict.delayMs > 0) {
                // Debug level: a slow-network delay hits every image and HLS request, and an info line for each would
                // push the older lines out of the log ring.
                Logger.printDebug(() -> "Delaying request by " + verdict.delayMs + " ms (" + mode + "): " + request);
                try {
                    Thread.sleep(verdict.delayMs);
                } catch (InterruptedException ex) {
                    // OkHttp interrupts calls that were cancelled; let the chain report it.
                    Thread.currentThread().interrupt();
                }
            }
            return verdict.failure == null ? null : new IOException(verdict.failure);
        }
    }
}
