package app.revanced.extension.soundcloud.lyrics;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.shared.AtomicFiles;

/**
 * Per-track subtitle timing adjustments (global offset and optional per-line timestamps), kept in the app's private
 * files so cache clears or re-fetches never wipe user corrections. Pure math and file I/O take a folder so JVM tests
 * exercise them directly.
 */
final class LyricsTiming {
    private static final String FOLDER = "arsound-lyrics-timing";

    /** Immutable timing adjustment saved for one track. */
    static final class Adjustment {
        static final Adjustment NONE = new Adjustment(0L, null);

        /** Global timing shift in milliseconds: positive shows lyrics later, negative shows lyrics earlier. */
        final long offsetMs;
        /** Optional per-line timestamps (before {@link #offsetMs}); null when only a global offset is stored. */
        final long[] customTimes;

        Adjustment(long offsetMs, long[] customTimes) {
            this.offsetMs = offsetMs;
            this.customTimes = customTimes == null ? null : Arrays.copyOf(customTimes, customTimes.length);
        }

        boolean isEmpty() {
            return offsetMs == 0L && customTimes == null;
        }
    }

    private LyricsTiming() {
    }

    // region Pure timing math

    /**
     * Applies an adjustment to {@code base}. Per-line custom times are used only when their length matches
     * {@code base.lines.length} (otherwise a different lyrics text was loaded and only {@code offsetMs} applies).
     */
    static Lyrics apply(Lyrics base, Adjustment adjustment) {
        if (base == null || adjustment == null || adjustment.isEmpty()) return base;
        long[] sourceTimes = null;
        if (adjustment.customTimes != null && adjustment.customTimes.length == base.lines.length) {
            sourceTimes = adjustment.customTimes;
        } else if (base.isTimed()) {
            sourceTimes = base.times;
        }
        if (sourceTimes == null) return base;
        long[] shifted = new long[sourceTimes.length];
        long prev = 0L;
        for (int i = 0; i < sourceTimes.length; i++) {
            long value = Math.max(0L, sourceTimes[i] + adjustment.offsetMs);
            if (value < prev) value = prev;
            shifted[i] = value;
            prev = value;
        }
        return new Lyrics(base.lines, shifted, base.source);
    }

    /**
     * Starting timestamps for the line editor: the lyrics' own times when timed, or an even spread across the track
     * when the lyrics are plain text so the user can sync them line by line.
     */
    static long[] initialTimes(Lyrics lyrics, long durationMs) {
        if (lyrics == null || lyrics.lines.length == 0) return new long[0];
        if (lyrics.isTimed()) return Arrays.copyOf(lyrics.times, lyrics.times.length);
        int count = lyrics.lines.length;
        long[] spread = new long[count];
        long total = durationMs > 10_000L ? durationMs : count * 3_000L;
        long start = Math.min(4_000L, total / 8L);
        long end = Math.max(start + 1_000L, total - Math.min(4_000L, total / 8L));
        long span = end - start;
        for (int i = 0; i < count; i++) {
            spread[i] = count == 1 ? start : start + (span * i) / (count - 1);
        }
        return spread;
    }

    /**
     * Shifts line {@code index} (and optionally every line after it) by {@code deltaMs}, clamping at 0 and keeping
     * all timestamps non-decreasing so lines never cross each other.
     */
    static long[] shiftLine(long[] times, int index, long deltaMs, boolean shiftFollowing) {
        if (times == null || index < 0 || index >= times.length) {
            return times == null ? new long[0] : Arrays.copyOf(times, times.length);
        }
        long target = Math.max(0L, times[index] + deltaMs);
        return setLineTime(times, index, target, shiftFollowing);
    }

    /**
     * Sets line {@code index} to {@code targetMs} (and optionally shifts following lines by the same delta), keeping
     * the whole array monotonically non-decreasing.
     */
    static long[] setLineTime(long[] times, int index, long targetMs, boolean shiftFollowing) {
        if (times == null || index < 0 || index >= times.length) {
            return times == null ? new long[0] : Arrays.copyOf(times, times.length);
        }
        long[] out = Arrays.copyOf(times, times.length);
        long clamped = Math.max(0L, targetMs);
        long delta = clamped - out[index];
        out[index] = clamped;
        if (shiftFollowing) {
            for (int i = index + 1; i < out.length; i++) {
                out[i] = Math.max(clamped, out[i] + delta);
            }
        }
        // Keep timestamps monotonic around the edited line.
        for (int i = index - 1; i >= 0; i--) {
            if (out[i] > out[i + 1]) out[i] = out[i + 1];
        }
        for (int i = index + 1; i < out.length; i++) {
            if (out[i] < out[i - 1]) out[i] = out[i - 1];
        }
        return out;
    }

    /** Formats a signed offset in seconds to tenths, e.g. {@code "+1.2 с"}, {@code "-0.5 с"}, {@code "0.0 с"}. */
    static String formatOffset(long offsetMs, String unit) {
        long tenths = Math.round(offsetMs / 100.0);
        if (tenths == 0) return "0.0 " + unit;
        String sign = tenths > 0 ? "+" : "−";
        long abs = Math.abs(tenths);
        return String.format(Locale.US, "%s%d.%d %s", sign, abs / 10, abs % 10, unit);
    }

    /** Formats a playback position in milliseconds as {@code mm:ss.t}, e.g. {@code "01:23.4"}. */
    static String formatTime(long ms) {
        long safe = Math.max(0L, ms);
        long totalTenths = safe / 100L;
        long tenths = totalTenths % 10L;
        long totalSeconds = totalTenths / 10L;
        long seconds = totalSeconds % 60L;
        long minutes = totalSeconds / 60L;
        return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths);
    }

    // endregion

    // region Persistence

    static Adjustment load(String urn) {
        File folder = folder();
        return folder == null || urn == null ? Adjustment.NONE : read(folder, urn);
    }

    static boolean save(String urn, Adjustment adjustment) {
        File folder = folder();
        if (folder == null || urn == null) return false;
        if (adjustment == null || adjustment.isEmpty()) return delete(folder, urn);
        try {
            write(folder, urn, adjustment);
            return true;
        } catch (IOException | RuntimeException ex) {
            Logger.printException(() -> "Lyrics: could not save timing adjustment", ex);
            return false;
        }
    }

    static boolean clear(String urn) {
        File folder = folder();
        return folder == null || urn == null || delete(folder, urn);
    }

    private static File folder() {
        Context context = Utils.getContext();
        return context == null ? null : new File(context.getFilesDir(), FOLDER);
    }

    static File fileOf(File folder, String urn) {
        return PastedLyrics.fileOf(folder, urn);
    }

    static void write(File folder, String urn, Adjustment adjustment) throws IOException {
        try {
            JSONObject json = new JSONObject();
            json.put("version", 1);
            json.put("offsetMs", adjustment.offsetMs);
            if (adjustment.customTimes != null) {
                JSONArray array = new JSONArray();
                for (long t : adjustment.customTimes) array.put(t);
                json.put("customTimes", array);
            }
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("No folder " + folder);
            File target = fileOf(folder, urn);
            AtomicFiles.write(new File(target.getPath() + ".part"), target,
                    json.toString().getBytes(StandardCharsets.UTF_8));
        } catch (org.json.JSONException ex) {
            throw new IOException(ex);
        }
    }

    static Adjustment read(File folder, String urn) {
        File file = fileOf(folder, urn);
        if (!file.isFile()) return Adjustment.NONE;
        try (FileInputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8 * 1024];
            for (int read; (read = input.read(buffer)) > 0; ) out.write(buffer, 0, read);
            JSONObject json = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            long offsetMs = json.optLong("offsetMs", 0L);
            long[] customTimes = null;
            JSONArray array = json.optJSONArray("customTimes");
            if (array != null && array.length() > 0) {
                customTimes = new long[array.length()];
                for (int i = 0; i < customTimes.length; i++) customTimes[i] = Math.max(0L, array.getLong(i));
            }
            if (offsetMs == 0L && customTimes == null) return Adjustment.NONE;
            return new Adjustment(offsetMs, customTimes);
        } catch (IOException | org.json.JSONException | RuntimeException ex) {
            return Adjustment.NONE;
        }
    }

    static boolean delete(File folder, String urn) {
        File file = fileOf(folder, urn);
        return file.delete() || !file.exists();
    }

    // endregion
}
