package app.revanced.extension.soundcloud.local;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.ToLongFunction;

/**
 * Places imported files among the likes read from SoundCloud's database at the chronological position
 * of when they were added, instead of pinning them on top of newer likes or other sort orders.
 * <p>
 * Pure: no Android, so every paging and sort case is tested on the JVM.
 */
final class LikeDateOrder {
    enum Mode {
        /** "Recently added": newest first (descending by date). */
        NEWEST_FIRST,
        /** "Oldest first": oldest first (ascending by date). */
        OLDEST_FIRST,
        /** Non-date sort (e.g. Title, Artist): never pinned to the top; placed on the last page. */
        NON_DATE
    }

    static final class PageResult<T> {
        final List<T> items;
        final int importedPlaced;

        PageResult(List<T> items, int importedPlaced) {
            this.items = items;
            this.importedPlaced = importedPlaced;
        }
    }

    private LikeDateOrder() {
    }

    /**
     * Determines the sort mode from SoundCloud's sort object and the timestamps of the database page.
     * Inspecting the page timestamps makes this resilient even if SoundCloud obfuscates the sort enum.
     */
    static <T> Mode detectMode(Object sort, List<T> stored, ToLongFunction<T> timestampOf) {
        return detectMode(sort, stored, Mode.NEWEST_FIRST, timestampOf);
    }

    /**
     * As above; a page too short to tell the order (0 or 1 rows) keeps [fallback], the mode found on an earlier page,
     * instead of resetting it to newest first.
     */
    static <T> Mode detectMode(Object sort, List<T> stored, Mode fallback, ToLongFunction<T> timestampOf) {
        Mode fromName = modeFromSortName(sort);
        if (fromName != null) return fromName;
        if (stored.size() >= 2) {
            boolean nonIncreasing = true;
            boolean nonDecreasing = true;
            long prev = timestampOf.applyAsLong(stored.get(0));
            for (int i = 1; i < stored.size(); i++) {
                long cur = timestampOf.applyAsLong(stored.get(i));
                if (cur > prev) nonIncreasing = false;
                if (cur < prev) nonDecreasing = false;
                prev = cur;
            }
            if (nonIncreasing && !nonDecreasing) return Mode.NEWEST_FIRST;
            if (nonDecreasing && !nonIncreasing) return Mode.OLDEST_FIRST;
            if (!nonIncreasing && !nonDecreasing) return Mode.NON_DATE;
        }
        return fallback;
    }

    /** Parses known sort enum names when they are not obfuscated; returns null if unknown. */
    static Mode modeFromSortName(Object sort) {
        if (sort == null) return null;
        String name = String.valueOf(sort).toUpperCase(Locale.ROOT);
        if (name.contains("TITLE") || name.contains("NAME") || name.contains("ARTIST") || name.contains("CREATOR")) {
            return Mode.NON_DATE;
        }
        if (name.contains("OLDEST") || name.contains("ASC")) {
            return Mode.OLDEST_FIRST;
        }
        if (name.contains("RECENT") || name.contains("NEWEST") || name.contains("ADDED") || name.contains("DESC")) {
            return Mode.NEWEST_FIRST;
        }
        return null;
    }

    /**
     * Merges the slice of imported likes that belong on this page into {@code stored}.
     *
     * @param importedNewestFirst All imported likes matching the query, ordered newest first.
     * @param importedBefore      How many imported likes were already placed on earlier pages.
     * @param stored              The database rows of this page.
     * @param isLastPage          True when the database returned fewer rows than requested ({@code stored.size() < limit}).
     * @param mode                The sort mode of this list.
     * @param timestampOf         Extracts the creation timestamp (millis) of an item.
     */
    static <T> PageResult<T> placePage(
            List<T> importedNewestFirst,
            int importedBefore,
            List<T> stored,
            boolean isLastPage,
            Mode mode,
            ToLongFunction<T> timestampOf) {
        if (importedNewestFirst.isEmpty() || importedBefore >= importedNewestFirst.size()) {
            return new PageResult<>(new ArrayList<>(stored), 0);
        }

        List<T> ordered = importedNewestFirst;
        if (mode == Mode.OLDEST_FIRST) {
            ordered = new ArrayList<>(importedNewestFirst);
            Collections.reverse(ordered);
        }

        int start = Math.max(0, importedBefore);
        int end;
        if (mode == Mode.NON_DATE) {
            if (!isLastPage) return new PageResult<>(new ArrayList<>(stored), 0);
            List<T> result = new ArrayList<>(stored.size() + (ordered.size() - start));
            result.addAll(stored);
            for (int i = start; i < ordered.size(); i++) result.add(ordered.get(i));
            return new PageResult<>(result, ordered.size() - start);
        }

        if (isLastPage || stored.isEmpty()) {
            end = ordered.size();
        } else {
            long cutoff = timestampOf.applyAsLong(stored.get(stored.size() - 1));
            end = start;
            while (end < ordered.size()) {
                long time = timestampOf.applyAsLong(ordered.get(end));
                boolean fits = mode == Mode.NEWEST_FIRST ? time >= cutoff : time <= cutoff;
                if (!fits) break;
                end++;
            }
        }

        int placed = end - start;
        if (placed == 0) {
            return new PageResult<>(new ArrayList<>(stored), 0);
        }

        List<T> result = new ArrayList<>(stored.size() + placed);
        int i = start;
        int j = 0;
        while (i < end && j < stored.size()) {
            long impTime = timestampOf.applyAsLong(ordered.get(i));
            long dbTime = timestampOf.applyAsLong(stored.get(j));
            boolean takeImported = mode == Mode.NEWEST_FIRST ? impTime >= dbTime : impTime <= dbTime;
            if (takeImported) result.add(ordered.get(i++));
            else result.add(stored.get(j++));
        }
        while (i < end) result.add(ordered.get(i++));
        while (j < stored.size()) result.add(stored.get(j++));
        return new PageResult<>(result, placed);
    }

    /**
     * Merges imported play items into the full list of database play items using known timestamps
     * (from pages already seen). Items whose timestamp is unknown keep their relative position.
     */
    static <T> List<T> placePlayItems(
            List<T> importedNewestFirst,
            List<Long> importedTimesNewestFirst,
            List<T> stored,
            List<Long> storedKnownTimes,
            Mode mode) {
        if (importedNewestFirst.isEmpty()) return new ArrayList<>(stored);
        if (mode == Mode.NON_DATE) {
            List<T> result = new ArrayList<>(stored.size() + importedNewestFirst.size());
            result.addAll(stored);
            result.addAll(importedNewestFirst);
            return result;
        }
        List<T> imp = new ArrayList<>(importedNewestFirst);
        List<Long> impTimes = new ArrayList<>(importedTimesNewestFirst);
        if (mode == Mode.OLDEST_FIRST) {
            Collections.reverse(imp);
            Collections.reverse(impTimes);
        }
        List<T> result = new ArrayList<>(stored.size() + imp.size());
        int i = 0;
        int j = 0;
        while (i < imp.size() && j < stored.size()) {
            Long dbTime = storedKnownTimes.get(j);
            if (dbTime == null) {
                result.add(stored.get(j++));
                continue;
            }
            long impTime = impTimes.get(i);
            boolean takeImported = mode == Mode.NEWEST_FIRST ? impTime >= dbTime : impTime <= dbTime;
            if (takeImported) result.add(imp.get(i++));
            else result.add(stored.get(j++));
        }
        while (j < stored.size()) result.add(stored.get(j++));
        while (i < imp.size()) result.add(imp.get(i++));
        return result;
    }
}
