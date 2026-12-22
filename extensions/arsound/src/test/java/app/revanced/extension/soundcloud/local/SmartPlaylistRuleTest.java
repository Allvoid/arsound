package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SmartPlaylistRuleTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long DAY = 86_400_000L;

    private static ImportedQuery.Item item(String urn, String title, String genre, int year, int bitrate,
                                           boolean lossless, long addedMs) {
        return new ImportedQuery.Item(urn, true, title, "Artist", "Album", title + ".mp3", year, 1, bitrate,
                lossless, 180_000, genre, addedMs);
    }

    private static final ImportedQuery.Item A = item("a", "Alpha", "Rock", 2020, 320_000, false, NOW - 2 * DAY);
    private static final ImportedQuery.Item B = item("b", "Beta", "Jazz", 2015, 900_000, true, NOW - 60 * DAY);
    private static final ImportedQuery.Item C = item("c", "Gamma", "Rock, Indie", 2024, 1000_000, true, NOW - 1 * DAY);
    private static final List<ImportedQuery.Item> ALL = Arrays.asList(A, B, C);

    private static List<Object> select(SmartPlaylistRule rule, Map<String, Integer> plays, Map<String, Long> last) {
        List<Object> result = new java.util.ArrayList<>();
        for (ImportedQuery.Item item : rule.select(ALL, plays, last, NOW)) result.add(item.urn);
        return result;
    }

    @Test
    public void genreYearAndBitrateFiltersCombine() {
        SmartPlaylistRule rule = new SmartPlaylistRule("r", "rock", 2019, 2025, 320_000, false, 0,
                false, 0, 0, SmartPlaylistRule.Sort.TITLE);
        assertEquals(Arrays.<Object>asList("a", "c"), select(rule, new HashMap<>(), new HashMap<>()));
        SmartPlaylistRule high = new SmartPlaylistRule("r", "", 0, 0, 900_000, true, 0,
                false, 0, 0, SmartPlaylistRule.Sort.BITRATE);
        assertEquals(Arrays.<Object>asList("c", "b"), select(high, new HashMap<>(), new HashMap<>()));
    }

    @Test
    public void recentlyAddedTakesNewestFirstAndHonoursDays() {
        SmartPlaylistRule rule = new SmartPlaylistRule("r", "", 0, 0, 0, false, 7, false, 0,
                10, SmartPlaylistRule.Sort.ADDED);
        assertEquals(Arrays.<Object>asList("c", "a"), select(rule, new HashMap<>(), new HashMap<>()));
    }

    @Test
    public void mostPlayedNeedsPlaysAndOrdersByCount() {
        Map<String, Integer> plays = new HashMap<>();
        plays.put("b", 5);
        plays.put("a", 2);
        SmartPlaylistRule rule = new SmartPlaylistRule("r", "", 0, 0, 0, false, 0, true, 0,
                0, SmartPlaylistRule.Sort.PLAYS);
        assertEquals(Arrays.<Object>asList("b", "a"), select(rule, plays, new HashMap<>()));
    }

    @Test
    public void notPlayedForNDaysKeepsUnplayedAndOldestFirst() {
        Map<String, Long> last = new HashMap<>();
        last.put("a", NOW - 1 * DAY);
        last.put("c", NOW - 100 * DAY);
        SmartPlaylistRule rule = new SmartPlaylistRule("r", "", 0, 0, 0, false, 0, false, 30,
                0, SmartPlaylistRule.Sort.LAST_PLAYED);
        // b was never played and comes before c, which was played long ago; a was played recently.
        assertEquals(Arrays.<Object>asList("b", "c"), select(rule, new HashMap<>(), last));
    }

    @Test
    public void losslessAndLimit() {
        SmartPlaylistRule rule = new SmartPlaylistRule("r", "", 0, 0, 0, true, 0, false, 0,
                1, SmartPlaylistRule.Sort.TITLE);
        List<Object> result = select(rule, new HashMap<>(), new HashMap<>());
        assertEquals(1, result.size());
        assertTrue(result.get(0).equals("b") || result.get(0).equals("c"));
    }

    @Test
    public void ruleSurvivesJson() {
        SmartPlaylistRule rule = new SmartPlaylistRule("Night", "Synth", 1980, 1989, 256_000, true,
                14, true, 7, 50, SmartPlaylistRule.Sort.PLAYS);
        SmartPlaylistRule back = SmartPlaylistRule.fromJson(rule.toJson());
        assertEquals("Night", back.title);
        assertEquals("Synth", back.genre);
        assertEquals(1980, back.yearFrom);
        assertEquals(1989, back.yearTo);
        assertEquals(256_000, back.minBitrate);
        assertTrue(back.losslessOnly);
        assertEquals(14, back.addedWithinDays);
        assertTrue(back.mostPlayed);
        assertEquals(7, back.noPlaysDays);
        assertEquals(50, back.limit);
        assertEquals(SmartPlaylistRule.Sort.PLAYS, back.sort);
        assertFalse(new SmartPlaylistRule("x", "", 0, 0, 0, false, 0, false, 0, 0, null).mostPlayed);
    }
}
