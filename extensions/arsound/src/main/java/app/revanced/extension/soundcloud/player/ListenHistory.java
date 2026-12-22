package app.revanced.extension.soundcloud.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Pure edits and views of the stored listens. The history file keeps the original line format; this class works on
 * parsed records only, so deleting or correcting an entry can be tested without Android.
 */
final class ListenHistory {
    private ListenHistory() {
    }

    /** Newest first, stable for listens with the same start time. */
    static List<ListenRecord> newestFirst(List<ListenRecord> records, int limit) {
        List<ListenRecord> sorted = new ArrayList<>(records);
        Collections.sort(sorted, new Comparator<ListenRecord>() {
            @Override
            public int compare(ListenRecord a, ListenRecord b) {
                return Long.compare(b.start, a.start);
            }
        });
        if (limit > 0 && sorted.size() > limit) return new ArrayList<>(sorted.subList(0, limit));
        return sorted;
    }

    /** Removes the first record equal in its stored fields to {@code target}. */
    static boolean delete(List<ListenRecord> records, ListenRecord target) {
        int index = indexOf(records, target);
        if (index < 0) return false;
        records.remove(index);
        return true;
    }

    /** Corrects the time played of the first record equal in its stored fields to {@code target}. */
    static boolean editPlayed(List<ListenRecord> records, ListenRecord target, long playedMs) {
        int index = indexOf(records, target);
        if (index < 0) return false;
        records.set(index, new ListenRecord(target.start, target.urn, Math.max(0, playedMs)));
        return true;
    }

    /** The index of a record with the same start, track and played time. */
    static int indexOf(List<ListenRecord> records, ListenRecord target) {
        if (target == null) return -1;
        for (int i = 0; i < records.size(); i++) {
            ListenRecord record = records.get(i);
            if (record.start == target.start && record.playedMs == target.playedMs
                    && record.urn.equals(target.urn)) {
                return i;
            }
        }
        return -1;
    }

    /** Whether a played time is a sensible correction: at least one second, and not longer than a day. */
    static boolean validPlayedMs(long playedMs) {
        return playedMs >= ListeningStats.MIN_LISTEN_MS && playedMs <= 24L * 60 * 60 * 1000;
    }

    /**
     * Reads a played time typed by the user: seconds ("95") or a clock form ("1:35", "1:02:03").
     *
     * @return Milliseconds, or -1 when the text is not a time.
     */
    static long parseTimeMs(String text) {
        if (text == null) return -1;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return -1;
        String[] parts = trimmed.split(":");
        if (parts.length > 3) return -1;
        try {
            long seconds = 0;
            for (int i = 0; i < parts.length; i++) {
                String part = parts[i].trim();
                if (part.isEmpty()) return -1;
                long value = Long.parseLong(part);
                if (value < 0) return -1;
                if (i > 0 && value >= 60) return -1;
                seconds = seconds * 60 + value;
            }
            return seconds * 1000;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    /** Milliseconds as "m:ss" or "h:mm:ss" for the editor. */
    static String formatClock(long ms) {
        long total = Math.max(0, ms) / 1000;
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long seconds = total % 60;
        if (hours > 0) return hours + ":" + two(minutes) + ":" + two(seconds);
        return minutes + ":" + two(seconds);
    }

    private static String two(long value) {
        return value < 10 ? "0" + value : String.valueOf(value);
    }
}
