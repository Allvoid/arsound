package app.revanced.extension.soundcloud.widget;

import android.content.Context;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileInputStream;

/** The covers of the "Your likes" widget that Arsound keeps itself: where they lie, which files are pictures, what is kept. */
final class CoverFiles {
    /** Covers of the widget downloaded here, when the HTTP cache has no picture for them. */
    private static final String CACHE_FOLDER = "arsound-widget";
    /** The widget shows ten tracks in three sizes; older covers beyond this are deleted. */
    private static final int MAX_FILES = 60;
    /** A cover the server refused (a missing avatar answers 404) is not asked for again for this long. */
    private static final long MISS_KEPT_MS = 6 * 60 * 60 * 1000L;

    private CoverFiles() {
    }

    /** The place of the cover of this address. */
    static File of(Context context, String url) {
        // The hash of the whole address, not String.hashCode(): two addresses can share that one (32 bits
        // is short), and the second track would then show the first one's cover and never fetch its own.
        String name;
        try {
            StringBuilder hex = new StringBuilder();
            for (byte b : java.security.MessageDigest.getInstance("SHA-1").digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                hex.append(String.format(java.util.Locale.ROOT, "%02x", b));
            }
            name = hex.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            name = Integer.toHexString(url.hashCode());
        }
        return new File(new File(context.getCacheDir(), CACHE_FOLDER), name + ".img");
    }

    /** True when the file holds a picture that can be decoded. */
    static boolean isPicture(File file) {
        if (file == null || !file.isFile() || file.length() == 0) return false;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        return options.outWidth > 0 && options.outHeight > 0;
    }

    /** The mark of a cover the server refused, next to the place of the cover. */
    static File missMark(File target) {
        return new File(target.getPath() + ".miss");
    }

    /** True while the server's refusal of this cover is recent enough not to ask again. */
    static boolean recentlyRefused(File miss) {
        return miss.isFile() && System.currentTimeMillis() - miss.lastModified() < MISS_KEPT_MS;
    }

    static void markMiss(File miss) {
        try {
            if (!miss.createNewFile()) {
                //noinspection ResultOfMethodCallIgnored
                miss.setLastModified(System.currentTimeMillis());
            }
        } catch (Throwable ignored) {
            // Asked for again at the next update.
        }
    }

    /** Deletes the oldest covers beyond the number that is kept. */
    static void trim(File folder) {
        File[] files = folder == null ? null : folder.listFiles();
        if (files == null) return;
        int covers = 0;
        for (File file : files) if (file.getName().endsWith(".img")) covers++;
        if (covers <= MAX_FILES) return;
        final long[] mtimes = new long[files.length];
        Integer[] order = new Integer[files.length];
        for (int i = 0; i < files.length; i++) {
            mtimes[i] = files[i].lastModified();
            order[i] = i;
        }
        java.util.Arrays.sort(order, (a, b) -> Long.compare(mtimes[a], mtimes[b]));
        int left = covers;
        for (int i = 0; i < files.length && left > MAX_FILES; i++) {
            File file = files[order[i]];
            // Only whole covers: a ".part" of a download in flight (or a ".miss" mark) is not an old cover,
            // and deleting it made the download fail without a message.
            if (!file.getName().endsWith(".img")) continue;
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            left--;
        }
    }

    /** The path, the size and the first bytes of the file, to tell an empty entry from a page or an unknown format. */
    static String describe(String path) {
        try {
            File file = new File(path);
            if (!file.isFile()) return path + " (no file)";
            byte[] head = new byte[16];
            int read;
            try (FileInputStream input = new FileInputStream(file)) {
                read = Math.max(0, input.read(head));
            }
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < read; i++) hex.append(String.format("%02x", head[i]));
            return path + " (" + file.length() + " bytes, starts with " + hex + ")";
        } catch (Throwable ex) {
            return path + " (unreadable: " + ex + ")";
        }
    }
}
