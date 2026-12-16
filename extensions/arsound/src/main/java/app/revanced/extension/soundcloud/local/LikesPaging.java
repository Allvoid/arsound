package app.revanced.extension.soundcloud.local;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Page arithmetic for "Your likes" with imported files placed among the database rows.
 * <p>
 * SoundCloud pages the likes by offset: the next page starts at the number of rows the earlier pages showed.
 * Because imported files are not in the database, each page's database offset is moved back by the cumulative
 * number of imported files placed on all earlier pages, so no real likes are skipped or repeated.
 * <p>
 * The counts are recorded on the first draw of each page, per list (sort order and search text):
 * SoundCloud builds the link to the next page from that first draw only, and files that finish loading later
 * change the list without moving it. No Android here, so it can be tested on the JVM.
 */
final class LikesPaging {
    /**
     * Lists remembered at once: every search text is a list of its own. A list whose number was dropped while it was
     * still paged skipped likes, so the room is ample: an entry is a short text and a small map of page offsets.
     */
    private static final int REMEMBERED_LISTS = 512;

    /** List key to (UI offset -> cumulative imported files placed before that UI offset). */
    private final Map<String, TreeMap<Integer, Integer>> importedBeforeByOffset =
            new LinkedHashMap<String, TreeMap<Integer, Integer>>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, TreeMap<Integer, Integer>> eldest) {
                    return size() > REMEMBERED_LISTS;
                }
            };

    /**
     * The first page of a list is drawn (legacy helper for single-page placement).
     *
     * @param key           The list: sort order and search text.
     * @param importedCount The imported files in it, which the database does not know.
     */
    synchronized void firstPage(String key, int importedCount) {
        TreeMap<Integer, Integer> map = new TreeMap<>();
        map.put(0, importedCount);
        importedBeforeByOffset.put(key, map);
    }

    /**
     * Records a page's first draw: {@code importedCount} imported files and {@code databaseCount} database rows
     * were shown starting at {@code uiOffset}.
     */
    synchronized void page(String key, int uiOffset, int databaseCount, int importedCount) {
        TreeMap<Integer, Integer> map = uiOffset == 0 ? new TreeMap<>() : importedBeforeByOffset.get(key);
        if (map == null) map = new TreeMap<>();
        int before = uiOffset == 0 ? 0 : importedBefore(map, uiOffset);
        map.put(uiOffset, before);
        map.put(uiOffset + databaseCount + importedCount, before + importedCount);
        importedBeforeByOffset.put(key, map);
    }

    /** How many imported files were placed on pages strictly before {@code uiOffset}. */
    synchronized int importedBefore(String key, int uiOffset) {
        if (uiOffset <= 0) return 0;
        TreeMap<Integer, Integer> map = importedBeforeByOffset.get(key);
        return map == null ? 0 : importedBefore(map, uiOffset);
    }

    private static int importedBefore(NavigableMap<Integer, Integer> map, int uiOffset) {
        Map.Entry<Integer, Integer> entry = map.floorEntry(uiOffset);
        return entry == null ? 0 : entry.getValue();
    }

    /**
     * @param key    The list: sort order and search text.
     * @param offset The offset SoundCloud asks for, counting the imported files of earlier pages.
     * @return The offset of the database rows. A list whose earlier pages were not seen has nothing to move back.
     */
    synchronized int databaseOffset(String key, int offset) {
        return Math.max(0, offset - importedBefore(key, offset));
    }
}
