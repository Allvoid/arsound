package app.revanced.extension.soundcloud.widget;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.shared.Reflect;

/**
 * Downloads a cover of the widget with SoundCloud's own OkHttp. It is reached by reflection: the library is in the
 * app but not among the stubs the extension is compiled against.
 */
final class CoverDownloader {
    /** Covers are tens of kilobytes; anything far bigger is not a cover. */
    private static final int MAX_BYTES = 4_000_000;

    /** SoundCloud's HTTP client with the Arsound network rules, made once. */
    private static volatile Object client;

    /** The whole call of one cover, connection to last byte: a slow network held the widget's update for long. */
    private static final long CALL_TIMEOUT_SECONDS = 8;
    /** A cover that failed for a passing reason (network, 5xx, 408, 429) is not asked for again this long. */
    private static final long RETRY_AFTER_MS = 10 * 60 * 1000L;
    /**
     * After a network error no cover is asked for this long: the covers of one update were asked one after another,
     * and each waited for the network that was not there.
     */
    private static final long NETWORK_PAUSE_MS = 60 * 1000L;
    private static final Map<String, Long> failedAt = new ConcurrentHashMap<>();
    private static volatile long networkFailedAt;

    /** Remembers a failed cover, keeping the map small: entries past their retry time no longer block anything. */
    private static void rememberFailure(String url, long now) {
        if (failedAt.size() > 512) failedAt.entrySet().removeIf(entry -> now - entry.getValue() >= RETRY_AFTER_MS);
        failedAt.put(url, now);
    }

    private CoverDownloader() {
    }

    /**
     * An OkHttp client of the app's own library, built through its builder: the network patch adds to it the custom
     * DNS and the block by IP country, as to every client of SoundCloud.
     */
    private static Object client() throws Exception {
        Object known = client;
        if (known != null) return known;
        synchronized (CoverDownloader.class) {
            if (client == null) {
                ClassLoader loader = CoverDownloader.class.getClassLoader();
                Class<?> builderClass = Class.forName("okhttp3.OkHttpClient$Builder", true, loader);
                Class<?> clientClass = Class.forName("okhttp3.OkHttpClient", true, loader);
                Object builder = builderClass.getConstructor().newInstance();
                client = clientClass.getConstructor(builderClass).newInstance(builder);
            }
            return client;
        }
    }

    /**
     * Downloads a cover into {@code target}, through a temporary file so a half-written one is never used. A cover
     * the server refused is marked, so the widget's every update does not ask for it again.
     */
    static boolean download(String url, File target) {
        File part = new File(target.getPath() + ".part");
        File miss = CoverFiles.missMark(target);
        if (CoverFiles.recentlyRefused(miss)) return false;
        long now = System.currentTimeMillis();
        if (now - networkFailedAt < NETWORK_PAUSE_MS) return false;
        Long failed = failedAt.get(url);
        if (failed != null && now - failed < RETRY_AFTER_MS) return false;
        Closeable response = null;
        try {
            File folder = target.getParentFile();
            if (folder != null && !folder.isDirectory() && !folder.mkdirs()) return false;
            response = execute(url);
            Field codeField = Reflect.field(response.getClass(), f -> f.getType() == int.class && !Modifier.isStatic(f.getModifiers()));
            int code = codeField != null ? codeField.getInt(response) : -1;
            if (code != 200) {
                Logger.printInfo(() -> "Widget: cover answered " + code + ": " + url);
                if (code >= 400 && code < 500 && code != 408 && code != 429) CoverFiles.markMiss(miss);
                else rememberFailure(url, System.currentTimeMillis());
                return false;
            }
            if (!copyBody(response, part)) {
                rememberFailure(url, System.currentTimeMillis());
                return false;
            }
            if (!CoverFiles.isPicture(part)) {
                Logger.printInfo(() -> "Widget: the download is not a picture: " + CoverFiles.describe(part.getPath()));
                rememberFailure(url, System.currentTimeMillis());
                return false;
            }
            if (!part.renameTo(target)) return false;
            //noinspection ResultOfMethodCallIgnored
            miss.delete();
            failedAt.remove(url);
            CoverFiles.trim(folder);
            return true;
        } catch (Throwable ex) {
            // A network error, a timeout or the country block: the covers wait a minute, this one ten.
            Throwable cause = ex instanceof InvocationTargetException && ex.getCause() != null ? ex.getCause() : ex;
            Logger.printInfo(() -> "Widget: could not download the cover " + url + ": " + cause);
            long failedNow = System.currentTimeMillis();
            rememberFailure(url, failedNow);
            if (cause instanceof java.io.IOException) networkFailedAt = failedNow;
            return false;
        } finally {
            if (response != null) {
                try {
                    response.close();
                } catch (Throwable ignored) {
                    // Closed with its body.
                }
            }
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    /** Asks for the address; the answer (OkHttp's {@code Response}) is closed by the caller. */
    private static Closeable execute(String url) throws Exception {
        ClassLoader loader = CoverDownloader.class.getClassLoader();
        Class<?> requestClass = Class.forName("okhttp3.Request", true, loader);
        Class<?> requestBuilderClass = Class.forName("okhttp3.Request$Builder", true, loader);
        Class<?> responseClass = Class.forName("okhttp3.Response", true, loader);
        Class<?> callClass = Class.forName("okhttp3.Call", true, loader);
        Object requestBuilder = requestBuilderClass.getConstructor().newInstance();
        Method setUrl = Reflect.method(requestBuilderClass,
                m -> m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == String.class);
        setUrl.invoke(requestBuilder, url);
        Object request = requestClass.getConstructor(requestBuilderClass).newInstance(requestBuilder);
        Object http = client();
        Method newCall = Reflect.method(http.getClass(),
                m -> m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == requestClass
                        && callClass.isAssignableFrom(m.getReturnType()));
        Object call = newCall.invoke(http, request);
        Method executeMethod = Reflect.method(callClass,
                m -> m.getParameterTypes().length == 0 && m.getReturnType() == responseClass);
        return (Closeable) executeMethod.invoke(call);
    }

    /** Writes the body of the answer to the file; false when it is bigger than any cover. */
    private static boolean copyBody(Closeable response, File part) throws Exception {
        Class<?> bodyClass = Class.forName("okhttp3.ResponseBody", true, response.getClass().getClassLoader());
        Field bodyField = Reflect.field(response.getClass(), f -> f.getType() == bodyClass && !Modifier.isStatic(f.getModifiers()));
        Object body = bodyField != null ? bodyField.get(response) : null;
        if (body == null) return false;
        Method streamMethod = Reflect.method(bodyClass,
                m -> m.getParameterTypes().length == 0 && m.getReturnType() == InputStream.class);
        try (InputStream input = (InputStream) streamMethod.invoke(body);
             FileOutputStream output = new FileOutputStream(part)) {
            byte[] buffer = new byte[16 * 1024];
            int total = 0;
            for (int read; (read = input.read(buffer)) != -1; ) {
                total += read;
                if (total > MAX_BYTES) return false;
                output.write(buffer, 0, read);
            }
        }
        return true;
    }
}
