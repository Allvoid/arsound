package app.revanced.extension.soundcloud.local;

import android.graphics.Bitmap;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import app.revanced.extension.shared.Logger;

/**
 * The covers the user set on playlists, as small pictures for the settings backup. The file of a cover can be a megapixel
 * picture; the backup carries a thumbnail of each playlist cover. Covers of imported tracks belong to files of one phone.
 * <p>
 * The text of the pictures (base64) and the file's JSON are the settings screen's ({@code settings.PlaylistCoversMerge});
 * this class only turns covers into pictures and back. Both calls read and write the disk: off the main thread.
 */
public final class PlaylistCoverBackup {
    /** The side of the picture in the backup; the library shows a cover far smaller, the playlist header at most this big. */
    static final int SIDE = 400;
    private static final int QUALITY = 82;
    /** Base64 budget for the covers, leaving room for the rest of the settings. */
    private static final int BUDGET_CHARS = 2_400_000;

    public static final class TooLargeException extends IOException {
        private TooLargeException() {
            super("Playlist covers exceed the settings backup budget");
        }
    }

    private PlaylistCoverBackup() {
    }

    /** Playlist urn to its cover as base64 of a small JPEG. */
    public static Map<String, String> snapshot() throws IOException {
        Map<String, String> pictures = new LinkedHashMap<>();
        int remaining = BUDGET_CHARS;
        for (Map.Entry<String, File> cover : new TreeMap<>(LocalCovers.playlistCoverFiles()).entrySet()) {
            String picture;
            try {
                byte[] small = small(read(cover.getValue()));
                if (small == null || small.length == 0) throw new IOException("The cover could not be decoded");
                picture = Base64.encodeToString(small, Base64.NO_WRAP);
            } catch (IOException | RuntimeException ex) {
                throw new IOException("Could not export the cover of " + cover.getKey(), ex);
            }
            if (picture.length() > remaining) throw new TooLargeException();
            remaining -= picture.length();
            pictures.put(cover.getKey(), picture);
        }
        return pictures;
    }

    /** Sets the covers of the backup on their playlists, and reports files that could not be restored. */
    public static int restore(Map<String, String> pictures) throws IOException {
        java.util.List<String> failed = new java.util.ArrayList<>();
        int set = 0;
        for (Map.Entry<String, String> picture : pictures.entrySet()) {
            try {
                byte[] bytes = Base64.decode(picture.getValue(), Base64.DEFAULT);
                if (bytes.length > 0 && isPicture(bytes) && LocalCovers.setPlaylistCover(picture.getKey(), bytes)) {
                    set++;
                    continue;
                }
            } catch (RuntimeException ex) {
                Logger.printException(() -> "A cover in the backup is not readable: " + picture.getKey(), ex);
            }
            failed.add(picture.getKey());
        }
        if (!failed.isEmpty()) throw new IOException("Restored " + set + " covers; could not restore " + String.join(", ", failed));
        return set;
    }

    private static boolean isPicture(byte[] bytes) {
        Bitmap bitmap = CoverImages.decodeThumbnail(bytes, SIDE);
        if (bitmap == null) return false;
        bitmap.recycle();
        return true;
    }

    /** The bytes of a file; {@code java.nio.file.Files} needs Android 8, and the app starts at 7. */
    private static byte[] read(File file) throws java.io.IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max(file.length(), 1024), 8 * 1024 * 1024));
            byte[] buffer = new byte[16 * 1024];
            for (int count; (count = in.read(buffer)) > 0; ) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    /** The picture cut down to {@link #SIDE}, or null when it cannot be read. */
    private static byte[] small(byte[] stored) {
        Bitmap bitmap = CoverImages.decodeThumbnail(stored, SIDE);
        if (bitmap == null) return null;
        try {
            Bitmap scaled = bitmap;
            int longest = Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (longest > SIDE) {
                float scale = SIDE / (float) longest;
                scaled = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                        Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out);
            if (scaled != bitmap) scaled.recycle();
            return out.toByteArray();
        } finally {
            bitmap.recycle();
        }
    }
}
