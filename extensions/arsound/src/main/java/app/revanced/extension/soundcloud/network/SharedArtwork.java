package app.revanced.extension.soundcloud.network;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.shared.Reflect;

/**
 * One download per cover.
 * <p>
 * When a track starts, the player page and the notification load the same 500x500 cover at the same moment, through
 * two image loaders (Coil and Picasso) with caches of their own, and the lists load the small one again. On a slow
 * connection every cover then came twice. Here the first request of a cover downloads it, a request for the same
 * cover made meanwhile waits for it, and a request made shortly after is answered from memory: all of them get the
 * same bytes and headers. Covers on sndcdn.com never change under the same address, so this cannot show a stale one.
 */
final class SharedArtwork {
    /** Covers are answered from memory this long after their download; the loaders' own caches take over after. */
    private static final long KEEP_MS = 60_000;
    /** A request for a cover that is downloading waits at most this long, then downloads it itself. */
    private static final long WAIT_MS = 20_000;
    /** Bigger answers are not kept: covers are a few tens of kilobytes. */
    private static final long MAX_BYTES = 2_000_000;
    private static final int MAX_KEPT = 12;

    interface Call {
        Object proceed() throws Throwable;
    }

    private static final class Entry {
        final CountDownLatch done = new CountDownLatch(1);
        volatile Object response;
        volatile Object mediaType;
        volatile byte[] body;
        volatile long at;
    }

    /** By address, oldest first; guarded by itself. */
    private static final Map<String, Entry> entries = new LinkedHashMap<>(16, .75f, true);

    private static volatile Field codeField, bodyField, builderRequestField, builderBodyField;
    private static volatile Method contentLength, contentType, bytes, newBuilder, build, bufferWrite;
    private static volatile Constructor<?> asResponseBodyCtor, bufferCtor;

    private SharedArtwork() {
    }

    /** Covers of tracks, playlists and users. */
    static boolean applies(String host, String path) {
        return host.endsWith(".sndcdn.com") && (path.startsWith("/artworks-") || path.startsWith("/avatars-"));
    }

    /**
     * @param url     The cover's address, the key.
     * @param path    The path of the address: a downloaded cover is also kept for offline use under it
     *                ({@link OfflineArtwork}).
     * @param request The {@code okhttp3.Request} of the caller, put into a shared answer.
     * @param call    Sends the request on along the chain.
     * @return The {@code okhttp3.Response}.
     */
    static Object load(String url, String path, Object request, Call call) throws Throwable {
        Entry entry;
        boolean first;
        synchronized (entries) {
            entry = entries.get(url);
            if (entry != null && entry.body != null && System.currentTimeMillis() - entry.at > KEEP_MS) {
                entries.remove(url);
                entry = null;
            }
            first = entry == null;
            if (first) {
                entry = new Entry();
                entries.put(url, entry);
                trim();
            }
        }

        if (!first) {
            if (entry.body == null) {
                try {
                    entry.done.await(WAIT_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    // OkHttp interrupts a cancelled call.
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException("Canceled");
                }
            }
            if (entry.body != null) {
                Entry shared = entry;
                Logger.printInfo(() -> "Cover shared, not downloaded again: " + url);
                return copy(shared, request);
            }
            return call.proceed();
        }

        boolean kept = false;
        try {
            Object response = call.proceed();
            byte[] data = read(entry, response);
            if (data == null) return response;
            // A failure of the offline copy fails nothing else: the answer goes on to the screen.
            try {
                OfflineArtwork.keep(path, data);
            } catch (RuntimeException ex) {
                Logger.printException(() -> "Offline covers: could not keep " + path, ex);
            }
            entry.response = response;
            entry.at = System.currentTimeMillis();
            // Last, and volatile: a waiter that sees the body also sees the response, the type and the time.
            entry.body = data;
            kept = true;
            return copy(entry, request);
        } finally {
            if (!kept) {
                synchronized (entries) {
                    entries.remove(url, entry);
                }
            }
            entry.done.countDown();
        }
    }

    /**
     * Drops the answers kept longer than {@link #KEEP_MS}, then the oldest finished ones while there are too many. An
     * entry still loading has waiters and is never dropped: dropped, the same cover was downloaded twice.
     */
    private static void trim() {
        long now = System.currentTimeMillis();
        Iterator<Entry> iterator = entries.values().iterator();
        while (iterator.hasNext()) {
            Entry entry = iterator.next();
            if (entry.body != null && now - entry.at > KEEP_MS) iterator.remove();
        }
        iterator = entries.values().iterator();
        while (entries.size() > MAX_KEPT && iterator.hasNext()) {
            Entry entry = iterator.next();
            if (entry.body != null) iterator.remove();
        }
    }

    /**
     * Reads the body of a successful answer; the caller publishes it. Null leaves the answer untouched: an error, or
     * too big.
     */
    private static byte[] read(Entry entry, Object response) throws Throwable {
        lookUp(response);
        if (codeField.getInt(response) != 200) return null;
        Object responseBody = bodyField.get(response);
        if (responseBody == null) return null;
        long length = (long) contentLength.invoke(responseBody);
        // No length (-1) is not read either: bytes() would take the whole body into memory with no limit,
        // and a body read here in part could not be given back untouched to the caller.
        if (length < 0 || length > MAX_BYTES) return null;
        entry.mediaType = contentType.invoke(responseBody);
        // Reading the whole body also completes the loader's own disk cache entry.
        return (byte[]) bytes.invoke(responseBody);
    }

    /** The kept answer with a fresh body, for the given request. */
    private static Object copy(Entry entry, Object request) throws Throwable {
        Object builder = newBuilder.invoke(entry.response);
        builderRequestField.set(builder, request);
        Object buf = bufferCtor.newInstance();
        bufferWrite.invoke(buf, (Object) entry.body);
        Object responseBody = asResponseBodyCtor.newInstance(entry.mediaType, (long) entry.body.length, buf);
        builderBodyField.set(builder, responseBody);
        return build.invoke(builder);
    }

    /** Looks up OkHttp fields/methods by type and signature so R8 obfuscation cannot break it. */
    private static void lookUp(Object response) throws Exception {
        if (asResponseBodyCtor != null) return;
        ClassLoader loader = response.getClass().getClassLoader();
        Class<?> responseClass = Class.forName("okhttp3.Response", false, loader);
        Class<?> bodyClass = Class.forName("okhttp3.ResponseBody", false, loader);
        Class<?> requestClass = Class.forName("okhttp3.Request", false, loader);
        Class<?> mediaTypeClass = Class.forName("okhttp3.MediaType", false, loader);
        Class<?> builderClass = Class.forName("okhttp3.Response$Builder", false, loader);
        Class<?> bufferClass = Class.forName("okio.Buffer", false, loader);
        Class<?> asBodyClass = Class.forName("okhttp3.ResponseBody$Companion$asResponseBody$1", false, loader);

        codeField = Reflect.field(responseClass, f -> f.getType() == int.class && !Modifier.isStatic(f.getModifiers()));
        bodyField = Reflect.field(responseClass, f -> f.getType() == bodyClass && !Modifier.isStatic(f.getModifiers()));
        newBuilder = Reflect.method(responseClass, m -> m.getParameterTypes().length == 0 && m.getReturnType() == builderClass);
        contentLength = Reflect.method(bodyClass, m -> m.getParameterTypes().length == 0 && m.getReturnType() == long.class);
        contentType = Reflect.method(bodyClass, m -> m.getParameterTypes().length == 0 && m.getReturnType() == mediaTypeClass);
        bytes = Reflect.method(bodyClass, m -> m.getParameterTypes().length == 0 && m.getReturnType() == byte[].class);
        builderRequestField = Reflect.field(builderClass, f -> f.getType() == requestClass && !Modifier.isStatic(f.getModifiers()));
        builderBodyField = Reflect.field(builderClass, f -> f.getType() == bodyClass && !Modifier.isStatic(f.getModifiers()));
        build = Reflect.method(builderClass, m -> m.getParameterTypes().length == 0 && m.getReturnType() == responseClass);
        bufferCtor = bufferClass.getConstructor();
        bufferWrite = Reflect.method(bufferClass, m -> m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == byte[].class);
        asResponseBodyCtor = asBodyClass.getConstructor(mediaTypeClass, long.class, bufferClass);
    }
}
