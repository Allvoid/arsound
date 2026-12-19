package app.revanced.extension.soundcloud.player;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;

/**
 * SoundCloud requests a preload just after READY, often several times for the same track.
 * Its 1920-byte progressive cache entry cannot serve an HLS start. Prime only the opening
 * of the selected HLS rendition, through the player's own cache, before a quick swipe.
 */
public final class HlsStartPreload {
    private static final int MANIFEST_LIMIT = 64 * 1024;
    private static final int MEDIA_LIMIT = 256 * 1024;
    private static final Pattern TRACK = Pattern.compile("/media/soundcloud:tracks:([0-9]+)/[^/]+/stream/hls");
    private static final Pattern MAP = Pattern.compile("(?:^|,)URI=\"([^\"]+)\"");
    private static final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> {
                Thread thread = new Thread(task, "arsound-hls-start");
                thread.setDaemon(true);
                thread.setPriority(Thread.MIN_PRIORITY);
                return thread;
            }, new ThreadPoolExecutor.DiscardOldestPolicy());
    static {
        worker.allowCoreThreadTimeOut(true);
    }

    private static volatile Object generation = new Object();
    // Read and written only by the single worker. Never retain signed URLs.
    private static String lastPath;
    private static long lastAttempt;

    private HlsStartPreload() {
    }

    static void onTrackChanged() {
        generation = new Object();
    }

    /** Injection point in DefaultExoPlayerPreloader. No network, disk or reflection on the caller. */
    public static void onPreload(Object preloader, Object item) {
        Object current = generation;
        try {
            worker.execute(() -> warm(preloader, item, current));
        } catch (RuntimeException ignored) {
            // Playback can continue without speculation.
        }
    }

    private static boolean allowed(Context context, Object current) {
        return current == generation && context != null && NextTrackPreload.mode() != NextTrackPreload.OFF
                && !NextTrackPreload.isMetered(context);
    }

    private static void warm(Object preloader, Object item, Object current) {
        try {
            Context context = Utils.getContext();
            if (!allowed(context, current)) return;
            Object stream = item.getClass().getMethod("a2").invoke(item);
            Class<?> type = stream.getClass();
            if (!type.getName().endsWith(".Stream$WebStream") || type.getMethod("a").invoke(stream) != null) return;
            Object metadata = type.getMethod("c").invoke(stream);
            if (!metadata.getClass().getName().endsWith(".Metadata$Known")
                    || metadata.getClass().getField("d").getBoolean(metadata)) return;
            URI uri = URI.create((String) type.getMethod("d").invoke(stream));
            String id = trackId(uri);
            if (id == null) return;
            long now = SystemClock.elapsedRealtime();
            if (uri.getPath().equals(lastPath) && now - lastAttempt < 15_000) return;
            if (DownloadTrackPatch.playableSource(id) != null || !id.equals(NextTrackPreload.nextTrackId())) return;
            lastPath = uri.getPath();
            lastAttempt = now;
            Object provider = providerOf(preloader);
            if (provider == null) return;
            Cache cache = new Cache(provider, uri);
            if (!allowed(context, current)) return;
            ByteArrayOutputStream manifest = new ByteArrayOutputStream();
            if (cache.read(uri, MANIFEST_LIMIT, current, manifest) <= 0) return;
            int remaining = MEDIA_LIMIT;
            List<URI> parts = opening(uri, manifest.toString("UTF-8"));
            if (parts.isEmpty()) {
                Logger.printInfo(() -> "HLS start: playlist only for " + id);
                return;
            }
            for (URI part : parts) {
                if (remaining <= 0 || !allowed(context, current)) return;
                int count = cache.read(part, remaining, current, null);
                if (count <= 0) return;
                remaining -= count;
            }
            if (current == generation && remaining < MEDIA_LIMIT) {
                int bytes = MEDIA_LIMIT - remaining;
                Logger.printInfo(() -> "HLS start cached for " + id + ": " + bytes + " bytes");
            }
        } catch (Exception | LinkageError ex) {
            // The normal preload and playback do not depend on this optional read.
            Logger.printInfo(() -> "HLS start skipped: " + ex.getClass().getSimpleName());
        }
    }

    /**
     * The DataSourceFactoryProvider held by the preloader. Its field name is obfuscated, so it is found by type:
     * the preloader keeps exactly one.
     */
    private static Object providerOf(Object preloader) throws IllegalAccessException {
        for (Class<?> type = preloader.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType().getName().endsWith(".DataSourceFactoryProvider")) {
                    field.setAccessible(true);
                    return field.get(preloader);
                }
            }
        }
        return null;
    }

    static String trackId(URI uri) {
        if (!"https".equals(uri.getScheme()) || !"api-mobile.soundcloud.com".equals(uri.getHost())
                || uri.getRawUserInfo() != null || uri.getPort() != -1) return null;
        Matcher match = TRACK.matcher(uri.getPath());
        return match.matches() ? match.group(1) : null;
    }

    /** Only ordinary VOD playlists. Leave keys, byte ranges and variant selection to Media3. */
    static List<URI> opening(URI manifest, String text) {
        if (!text.startsWith("#EXTM3U") || !text.contains("#EXT-X-ENDLIST") || text.contains("#EXT-X-KEY")
                || text.contains("#EXT-X-STREAM-INF") || text.contains("BYTERANGE")) return Collections.emptyList();
        List<URI> parts = new ArrayList<>(2);
        boolean segment = false;
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            boolean init = line.startsWith("#EXT-X-MAP:");
            if (init) {
                Matcher match = MAP.matcher(line.substring("#EXT-X-MAP:".length()));
                if (!parts.isEmpty() || !match.find()) return Collections.emptyList();
                line = match.group(1);
            } else if (line.startsWith("#")) {
                if (line.startsWith("#EXTINF:")) segment = true;
                continue;
            } else if (!segment) return Collections.emptyList();
            URI part;
            try {
                part = manifest.resolve(line);
            } catch (IllegalArgumentException invalid) {
                return Collections.emptyList();
            }
            String host = part.getHost();
            if (!"https".equals(part.getScheme()) || host == null
                    || !(host.endsWith(".sndcdn.com") || host.endsWith(".media-streaming.soundcloud.cloud"))
                    || part.getRawUserInfo() != null || part.getPort() != -1) return Collections.emptyList();
            parts.add(part);
            if (!init) return parts;
        }
        return Collections.emptyList();
    }

    /** The same DataSourceFactoryProvider and DataSpec as SoundCloud 2026.12.04 uses for HLS. */
    private static final class Cache {
        final Object factory;
        final Class<?> spec;

        Cache(Object provider, URI uri) throws Exception {
            ClassLoader loader = provider.getClass().getClassLoader();
            Class<?> builder = Class.forName("androidx.media3.common.MediaItem$Builder", false, loader);
            Object instance = builder.getConstructor().newInstance();
            builder.getField("b").set(instance, Uri.parse(uri.toString()));
            Object media = builder.getMethod("a").invoke(instance);
            factory = provider.getClass().getMethod("a", media.getClass()).invoke(provider, media);
            spec = Class.forName("androidx.media3.datasource.DataSpec", false, loader);
        }

        int read(URI uri, int limit, Object current, ByteArrayOutputStream output) throws Exception {
            Object request = spec.getConstructor(Uri.class).newInstance(Uri.parse(uri.toString()));
            Object source = factory.getClass().getMethod("b").invoke(factory);
            Class<?> type = source.getClass();
            try {
                type.getMethod("a", spec).invoke(source, request);
                Method read = type.getMethod("read", byte[].class, int.class, int.class);
                return drain((buffer, size) -> (Integer) read.invoke(source, buffer, 0, size),
                        limit, () -> current == generation, output);
            } finally {
                type.getMethod("close").invoke(source);
            }
        }
    }

    interface Reader {
        int read(byte[] buffer, int size) throws Exception;
    }

    /** A truncated manifest is unusable. Audio can still be played from a partial cache entry. */
    static int drain(Reader reader, int limit, BooleanSupplier current, ByteArrayOutputStream manifest)
            throws Exception {
        byte[] buffer = new byte[16 * 1024];
        int total = 0;
        while (current.getAsBoolean()) {
            int room = limit - total;
            if (room <= 0) {
                // Exactly at the limit: a manifest must know it ended there, one more byte tells;
                // audio can be played from what was read.
                return manifest == null || reader.read(buffer, 1) < 0 ? total : -1;
            }
            int count = reader.read(buffer, Math.min(buffer.length, room));
            if (count < 0) return total;
            if (count == 0) return -1;
            total += count;
            if (manifest != null) manifest.write(buffer, 0, count);
        }
        return manifest == null && current.getAsBoolean() ? total : -1;
    }
}
