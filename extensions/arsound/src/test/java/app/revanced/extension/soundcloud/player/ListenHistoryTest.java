package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class ListenHistoryTest {
    private static ListenRecord record(long start, String urn, long played) {
        return new ListenRecord(start, urn, played);
    }

    @Test
    public void newestFirstLimitsTheList() {
        List<ListenRecord> records = Arrays.asList(record(10, "a", 1000), record(30, "b", 2000),
                record(20, "c", 3000));
        List<ListenRecord> recent = ListenHistory.newestFirst(records, 2);
        assertEquals(2, recent.size());
        assertEquals("b", recent.get(0).urn);
        assertEquals("c", recent.get(1).urn);
        assertEquals(3, ListenHistory.newestFirst(records, 0).size());
    }

    @Test
    public void deleteRemovesOnlyTheMatchingEntry() {
        List<ListenRecord> records = new ArrayList<>(Arrays.asList(
                record(10, "a", 1000), record(10, "a", 2000), record(20, "b", 1000)));
        assertTrue(ListenHistory.delete(records, record(10, "a", 1000)));
        assertEquals(2, records.size());
        assertEquals(2000, records.get(0).playedMs);
        assertFalse(ListenHistory.delete(records, record(10, "a", 1000)));
    }

    @Test
    public void editChangesOnlyPlayedTime() {
        List<ListenRecord> records = new ArrayList<>(Arrays.asList(record(10, "a", 1000)));
        assertTrue(ListenHistory.editPlayed(records, record(10, "a", 1000), 45_000));
        assertEquals(45_000, records.get(0).playedMs);
        assertEquals(10, records.get(0).start);
        assertEquals("a", records.get(0).urn);
        assertFalse(ListenHistory.editPlayed(records, record(10, "a", 1000), 5000));
    }

    @Test
    public void timeCanBeTypedAsSecondsOrClock() {
        assertEquals(95_000, ListenHistory.parseTimeMs("95"));
        assertEquals(95_000, ListenHistory.parseTimeMs("1:35"));
        assertEquals(3723_000, ListenHistory.parseTimeMs("1:02:03"));
        assertEquals(-1, ListenHistory.parseTimeMs("1:75"));
        assertEquals(-1, ListenHistory.parseTimeMs("abc"));
        assertEquals("1:02:03", ListenHistory.formatClock(3723_000));
        assertEquals("1:05", ListenHistory.formatClock(65_000));
    }

    @Test
    public void validPlayedRange() {
        assertFalse(ListenHistory.validPlayedMs(999));
        assertTrue(ListenHistory.validPlayedMs(1000));
        assertFalse(ListenHistory.validPlayedMs(25L * 60 * 60 * 1000));
    }
}
