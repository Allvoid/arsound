package app.revanced.extension.soundcloud.settings;

import android.os.SystemClock;

import app.revanced.extension.soundcloud.player.StreamCache;

/**
 * The space the caches take, counted at most once a minute. The main screen, the storage bar and the cache row each
 * walked the whole cache folder, on every opening of the settings.
 */
final class CacheSize {
    private static final long FRESH_MS = 60_000;
    private static volatile long bytes = -1;
    /** The part of {@link #bytes} that is pictures: the catalogue's and the covers kept for playing offline. */
    private static volatile long imageBytes;
    private static long countedAt;
    /** Grows when the caches are emptied, so a count that was running then does not publish its old total. */
    private static final java.util.concurrent.atomic.AtomicLong generation = new java.util.concurrent.atomic.AtomicLong();

    private CacheSize() {
    }

    /** Blocks while counting. Callers at the same time wait for the one count instead of walking the folder too. */
    static synchronized long get() {
        count();
        return bytes;
    }

    /** The parts of tracks streamed from the network. Blocks while counting. */
    static synchronized long streamBytes() {
        count();
        return bytes - imageBytes;
    }

    /** The pictures Arsound keeps (the wallpaper catalogue, the covers for playing offline). Blocks while counting. */
    static synchronized long imageBytes() {
        count();
        return imageBytes;
    }

    private static void count() {
        long now = SystemClock.elapsedRealtime();
        if (bytes < 0 || now - countedAt > FRESH_MS) {
            long seen = generation.get();
            long images = StreamCache.otherCachesBytes();
            long used = StreamCache.usedBytes() + images;
            imageBytes = images;
            countedAt = now;
            bytes = used;
            // The caches may have been emptied while they were counted: that answer is old already.
            if (generation.get() != seen) bytes = -1;
        }
    }

    /**
     * The caches were emptied: the next ask counts again. Not under the lock of {@link #get}: this is called on the main
     * thread (the "Clear cache" row), which would wait there for a count under way to walk the whole cache folder.
     */
    static void forget() {
        generation.incrementAndGet();
        bytes = -1;
    }
}
