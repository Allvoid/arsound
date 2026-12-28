package app.revanced.extension.soundcloud.lyrics;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReference;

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

        private final String baseId;

        Adjustment(long offsetMs, long[] customTimes) {
            this(offsetMs, customTimes, "");
        }

        private Adjustment(long offsetMs, long[] customTimes, String baseId) {
            this.baseId = baseId;
            this.offsetMs = offsetMs;
            this.customTimes = customTimes == null ? null : Arrays.copyOf(customTimes, customTimes.length);
        }

        static Adjustment edited(Lyrics base, long offset, long[] times) {
            return new Adjustment(offset, times, times == null ? "" : fingerprint(base));
        }

        Adjustment withOffset(long offset) {
            return new Adjustment(offset, customTimes, baseId);
        }

        Adjustment forBase(Lyrics base) {
            if (customTimes == null) return this;
            if (base != null && customTimes.length == base.lines.length && !baseId.isEmpty()
                    && baseId.equals(fingerprint(base))) return this;
            // Legacy files have no trustworthy line identity. Only the track-wide offset survives.
            return offsetMs == 0 ? NONE : new Adjustment(offsetMs, null);
        }

        boolean isEmpty() {
            return offsetMs == 0L && customTimes == null;
        }
    }

    private LyricsTiming() {
    }

    // region Pure timing math

    private static String fingerprint(Lyrics base) {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            ByteBuffer number = ByteBuffer.allocate(8);
            for (String line : base.lines) {
                byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
                hash.update(number.putLong(0, bytes.length).array());
                hash.update(bytes);
            }
            hash.update(number.putLong(0, -1).array());
            if (base.times != null) {
                for (long time : base.times) hash.update(number.putLong(0, time).array());
            }
            return new java.math.BigInteger(1, hash.digest()).toString(16);
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    static Lyrics apply(Lyrics base, Adjustment adjustment) {
        if (base == null || adjustment == null) return base;
        adjustment = adjustment.forBase(base);
        if (adjustment.isEmpty()) return base;
        long[] sourceTimes = null;
        if (adjustment.customTimes != null) {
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

    // A page and its queued work share the same track revision. No page or file is held by the registry.
    private static final WeakHashMap<String, WeakReference<Track>> tracks = new WeakHashMap<>();

    static synchronized Track track(String urn) {
        WeakReference<Track> ref = tracks.get(urn);
        Track track = ref == null ? null : ref.get();
        if (track == null) {
            track = new Track(urn);
            tracks.remove(urn);
            tracks.put(urn, new WeakReference<>(track));
        }
        return track;
    }

    static final class Revision {
        final Adjustment adjustment;

        Revision(Adjustment adjustment) {
            this.adjustment = adjustment;
        }
    }

    static final class Track {
        final String urn;
        private final AtomicReference<Revision> revision = new AtomicReference<>(new Revision(null));

        Track(String urn) {
            this.urn = urn;
        }

        Revision revision() { return revision.get(); }

        synchronized Adjustment load(Lyrics base) {
            File folder = folder();
            Adjustment current = revision.get().adjustment;
            if (current == null) current = folder == null ? Adjustment.NONE : read(folder, urn);
            return current.forBase(base);
        }

        // Called on the UI thread, including for reset. Supersede any read or write already queued.
        Revision edit(Adjustment next) {
            Revision value = new Revision(next);
            revision.set(value);
            return value;
        }

        void discard(Revision previous) {
            if (previous != null) revision.compareAndSet(previous, new Revision(null));
        }

        synchronized void save(Revision expected, File folder) {
            if (folder == null || expected != revision.get() || expected.adjustment == null) return;
            Adjustment adjustment = expected.adjustment;
            try {
                if (adjustment.isEmpty()) {
                    if (!delete(folder, urn)) throw new IOException("Could not clear timing");
                } else write(folder, urn, adjustment);
            } catch (IOException | RuntimeException ex) {
                Logger.printException(() -> "Lyrics: could not save timing adjustment", ex);
            }
        }

        void save(Revision expected) {
            save(expected, folder());
        }

        // Import supersedes even edits of identical words and times, including the global offset.
        synchronized boolean imported(File folder) {
            revision.set(new Revision(null));
            return folder != null && delete(folder, urn);
        }
    }

    static boolean importLyrics(TrackInfo info, String raw, Lyrics lyrics) {
        Track track = track(info.urn);
        synchronized (track) {
            if (PastedLyrics.saveImported(info, raw, lyrics) == null) return false;
            return track.imported(folder());
        }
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
            json.put("version", 2);
            json.put("baseId", adjustment.baseId);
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
            return new Adjustment(offsetMs, customTimes, json.optInt("version") == 2 ? json.optString("baseId") : "");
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
