package app.revanced.extension.soundcloud.local;

import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A rule of a smart playlist: which imported tracks belong to it, in what order and how many. No Android here:
 * {@link SmartPlaylists} reads the tags and the listening statistics and feeds the rule.
 */
public final class SmartPlaylistRule {
    public enum Sort {
        ADDED, TITLE, ARTIST, YEAR, BITRATE, PLAYS, LAST_PLAYED
    }

    public final String title;
    public final String genre;
    public final int yearFrom, yearTo;
    /** 0 for any bit rate. */
    public final int minBitrate;
    public final boolean losslessOnly;
    /** 0 for any age; otherwise tracks added in the last N days. */
    public final int addedWithinDays;
    /** Only tracks that have at least one counted play. */
    public final boolean mostPlayed;
    /** 0 for any; otherwise tracks not played for at least N days (or never played). */
    public final int noPlaysDays;
    /** 0 for no limit. */
    public final int limit;
    public final Sort sort;

    public SmartPlaylistRule(String title, String genre, int yearFrom, int yearTo, int minBitrate,
                             boolean losslessOnly, int addedWithinDays, boolean mostPlayed, int noPlaysDays,
                             int limit, Sort sort) {
        this.title = title == null ? "" : title.trim();
        this.genre = genre == null ? "" : genre.trim();
        this.yearFrom = Math.max(0, yearFrom);
        this.yearTo = Math.max(0, yearTo);
        this.minBitrate = Math.max(0, minBitrate);
        this.losslessOnly = losslessOnly;
        this.addedWithinDays = Math.max(0, addedWithinDays);
        this.mostPlayed = mostPlayed;
        this.noPlaysDays = Math.max(0, noPlaysDays);
        this.limit = Math.max(0, limit);
        this.sort = sort == null ? Sort.ADDED : sort;
    }

    public boolean matches(ImportedQuery.Item item, int plays, Long lastPlay, long now) {
        if (losslessOnly && !item.lossless) return false;
        if (!genre.isEmpty()) {
            String have = item.genre.toLowerCase(Locale.ROOT);
            if (!have.contains(genre.toLowerCase(Locale.ROOT))) return false;
        }
        if (yearFrom > 0 || yearTo > 0) {
            if (item.year <= 0) return false;
            if (yearFrom > 0 && item.year < yearFrom) return false;
            if (yearTo > 0 && item.year > yearTo) return false;
        }
        if (minBitrate > 0 && item.bitRate < minBitrate) return false;
        if (addedWithinDays > 0) {
            long age = now - item.addedMs;
            if (item.addedMs <= 0 || age > addedWithinDays * 86_400_000L) return false;
        }
        if (mostPlayed && plays <= 0) return false;
        if (noPlaysDays > 0 && lastPlay != null && lastPlay > now - noPlaysDays * 86_400_000L) return false;
        return true;
    }

    /**
     * The tracks that match, in the rule's order.
     *
     * @param tracks  The imported tracks.
     * @param plays   Plays of each urn, from listening statistics.
     * @param lastPlay Last listen start of each urn, from listening statistics.
     */
    public List<ImportedQuery.Item> select(List<ImportedQuery.Item> tracks, Map<String, Integer> plays,
                                           Map<String, Long> lastPlay, long now) {
        List<ImportedQuery.Item> kept = new ArrayList<>();
        for (ImportedQuery.Item item : tracks) {
            String key = String.valueOf(item.urn);
            Integer count = plays.get(key);
            if (matches(item, count == null ? 0 : count, lastPlay.get(key), now)) kept.add(item);
        }
        final Collator collator = Collator.getInstance(Locale.getDefault());
        collator.setStrength(Collator.SECONDARY);
        final Map<String, Integer> playMap = plays == null ? java.util.Collections.emptyMap() : plays;
        final Map<String, Long> lastMap = lastPlay == null ? java.util.Collections.emptyMap() : lastPlay;
        kept.sort((a, b) -> {
            int by;
            switch (sort) {
                case TITLE:
                    by = text(collator, a.title, b.title);
                    break;
                case ARTIST:
                    by = text(collator, a.artist, b.artist);
                    if (by == 0) by = text(collator, a.title, b.title);
                    break;
                case YEAR:
                    by = numberDown(a.year, b.year);
                    if (by == 0) by = text(collator, a.title, b.title);
                    break;
                case BITRATE:
                    by = numberDown(a.bitRate, b.bitRate);
                    if (by == 0) by = text(collator, a.title, b.title);
                    break;
                case PLAYS:
                    by = Integer.compare(playsOf(playMap, b), playsOf(playMap, a));
                    if (by == 0) by = text(collator, a.title, b.title);
                    break;
                case LAST_PLAYED:
                    Long la = lastMap.get(String.valueOf(a.urn));
                    Long lb = lastMap.get(String.valueOf(b.urn));
                    long va = la == null ? Long.MIN_VALUE : la;
                    long vb = lb == null ? Long.MIN_VALUE : lb;
                    by = Long.compare(va, vb);
                    if (by == 0) by = text(collator, a.title, b.title);
                    break;
                case ADDED:
                default:
                    by = Long.compare(b.addedMs, a.addedMs);
                    if (by == 0) by = text(collator, a.title, b.title);
                    break;
            }
            return by;
        });
        if (limit > 0 && kept.size() > limit) return new ArrayList<>(kept.subList(0, limit));
        return kept;
    }

    private static int playsOf(Map<String, Integer> plays, ImportedQuery.Item item) {
        Integer value = plays.get(String.valueOf(item.urn));
        return value == null ? 0 : value;
    }

    private static int text(Collator collator, String a, String b) {
        if (a.isEmpty() != b.isEmpty()) return a.isEmpty() ? 1 : -1;
        return collator.compare(a, b);
    }

    private static int numberDown(int a, int b) {
        if ((a <= 0) != (b <= 0)) return a <= 0 ? 1 : -1;
        return Integer.compare(b, a);
    }

    public JSONObject toJson() {
        try {
            return new JSONObject().put("title", title).put("genre", genre).put("yearFrom", yearFrom)
                    .put("yearTo", yearTo).put("minBitrate", minBitrate).put("losslessOnly", losslessOnly)
                    .put("addedWithinDays", addedWithinDays).put("mostPlayed", mostPlayed)
                    .put("noPlaysDays", noPlaysDays).put("limit", limit).put("sort", sort.name());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static SmartPlaylistRule fromJson(JSONObject json) {
        Sort sort;
        try {
            sort = Sort.valueOf(json.optString("sort", Sort.ADDED.name()));
        } catch (IllegalArgumentException ex) {
            sort = Sort.ADDED;
        }
        return new SmartPlaylistRule(json.optString("title", ""), json.optString("genre", ""),
                json.optInt("yearFrom", 0), json.optInt("yearTo", 0), json.optInt("minBitrate", 0),
                json.optBoolean("losslessOnly", false), json.optInt("addedWithinDays", 0),
                json.optBoolean("mostPlayed", false), json.optInt("noPlaysDays", 0), json.optInt("limit", 100),
                sort);
    }
}
