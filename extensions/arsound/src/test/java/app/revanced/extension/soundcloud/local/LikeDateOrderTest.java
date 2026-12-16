package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class LikeDateOrderTest {
    private static final class Row {
        final String id;
        final long time;

        Row(String id, long time) {
            this.id = id;
            this.time = time;
        }
    }

    private static List<String> ids(List<Row> rows) {
        List<String> out = new ArrayList<>(rows.size());
        for (Row r : rows) out.add(r.id);
        return out;
    }

    @Test
    public void newestFirstPlacesImportedAtTheirAddedTimestampNotOnTop() {
        List<Row> imported = Arrays.asList(new Row("imp2", 300), new Row("imp1", 200));
        List<Row> dbPage0 = Arrays.asList(new Row("dbNew", 500), new Row("dbMid", 250), new Row("dbOld", 100));

        LikeDateOrder.PageResult<Row> res = LikeDateOrder.placePage(
                imported, 0, dbPage0, true, LikeDateOrder.Mode.NEWEST_FIRST, r -> r.time);

        assertEquals(2, res.importedPlaced);
        assertEquals(Arrays.asList("dbNew", "imp2", "dbMid", "imp1", "dbOld"), ids(res.items));
    }

    @Test
    public void olderImportedTracksWaitForLaterPageInsteadOfFloatingToPageZero() {
        List<Row> imported = Arrays.asList(new Row("imp2", 350), new Row("imp1", 150));
        List<Row> dbPage0 = Arrays.asList(new Row("db5", 500), new Row("db4", 400));
        List<Row> dbPage1 = Arrays.asList(new Row("db3", 300), new Row("db2", 200));
        List<Row> dbPage2 = Collections.singletonList(new Row("db1", 100));

        LikesPaging paging = new LikesPaging();
        String key = "RECENT|";

        // Page 0: all DB items are newer than imported -> 0 imported placed on page 0.
        LikeDateOrder.PageResult<Row> p0 = LikeDateOrder.placePage(
                imported, paging.importedBefore(key, 0), dbPage0, false, LikeDateOrder.Mode.NEWEST_FIRST, r -> r.time);
        assertEquals(0, p0.importedPlaced);
        assertEquals(Arrays.asList("db5", "db4"), ids(p0.items));
        paging.page(key, 0, dbPage0.size(), p0.importedPlaced);

        // Page 1: uiOffset=2 -> dbOffset=2, imp2 (350) lands here before db3 (300); imp1 (150) waits.
        int uiOffset1 = p0.items.size();
        assertEquals(2, paging.databaseOffset(key, uiOffset1));
        LikeDateOrder.PageResult<Row> p1 = LikeDateOrder.placePage(
                imported, paging.importedBefore(key, uiOffset1), dbPage1, false, LikeDateOrder.Mode.NEWEST_FIRST, r -> r.time);
        assertEquals(1, p1.importedPlaced);
        assertEquals(Arrays.asList("imp2", "db3", "db2"), ids(p1.items));
        paging.page(key, uiOffset1, dbPage1.size(), p1.importedPlaced);

        // Page 2 (last page): uiOffset=5 -> dbOffset=4, imp1 (150) lands before db1 (100).
        int uiOffset2 = uiOffset1 + p1.items.size();
        assertEquals(4, paging.databaseOffset(key, uiOffset2));
        LikeDateOrder.PageResult<Row> p2 = LikeDateOrder.placePage(
                imported, paging.importedBefore(key, uiOffset2), dbPage2, true, LikeDateOrder.Mode.NEWEST_FIRST, r -> r.time);
        assertEquals(1, p2.importedPlaced);
        assertEquals(Arrays.asList("imp1", "db1"), ids(p2.items));
    }

    @Test
    public void oldestFirstDoesNotPinRecentImportsToTop() {
        List<Row> importedNewestFirst = Arrays.asList(new Row("impNew", 900), new Row("impOlder", 800));
        List<Row> dbPage0 = Arrays.asList(new Row("db1", 100), new Row("db2", 200));
        List<Row> dbPage1 = Collections.singletonList(new Row("db3", 850));

        LikeDateOrder.PageResult<Row> p0 = LikeDateOrder.placePage(
                importedNewestFirst, 0, dbPage0, false, LikeDateOrder.Mode.OLDEST_FIRST, r -> r.time);
        assertEquals(0, p0.importedPlaced);
        assertEquals(Arrays.asList("db1", "db2"), ids(p0.items));

        LikeDateOrder.PageResult<Row> p1 = LikeDateOrder.placePage(
                importedNewestFirst, 0, dbPage1, true, LikeDateOrder.Mode.OLDEST_FIRST, r -> r.time);
        assertEquals(2, p1.importedPlaced);
        assertEquals(Arrays.asList("impOlder", "db3", "impNew"), ids(p1.items));
    }

    @Test
    public void nonDateSortDoesNotPinImportsToFirstPage() {
        List<Row> imported = Collections.singletonList(new Row("imp", 900));
        List<Row> dbPage0 = Arrays.asList(new Row("a", 500), new Row("b", 100));
        List<Row> dbPage1 = Collections.singletonList(new Row("z", 300));

        LikeDateOrder.PageResult<Row> p0 = LikeDateOrder.placePage(
                imported, 0, dbPage0, false, LikeDateOrder.Mode.NON_DATE, r -> r.time);
        assertEquals(0, p0.importedPlaced);
        assertEquals(Arrays.asList("a", "b"), ids(p0.items));

        LikeDateOrder.PageResult<Row> p1 = LikeDateOrder.placePage(
                imported, 0, dbPage1, true, LikeDateOrder.Mode.NON_DATE, r -> r.time);
        assertEquals(1, p1.importedPlaced);
        assertEquals(Arrays.asList("z", "imp"), ids(p1.items));
    }

    @Test
    public void detectsSortModeFromTimestampsWhenEnumNameIsObfuscated() {
        assertEquals(LikeDateOrder.Mode.NEWEST_FIRST, LikeDateOrder.detectMode("a",
                Arrays.asList(new Row("1", 300), new Row("2", 200), new Row("3", 100)), r -> r.time));
        assertEquals(LikeDateOrder.Mode.OLDEST_FIRST, LikeDateOrder.detectMode("b",
                Arrays.asList(new Row("1", 100), new Row("2", 200), new Row("3", 300)), r -> r.time));
        assertEquals(LikeDateOrder.Mode.NON_DATE, LikeDateOrder.detectMode("c",
                Arrays.asList(new Row("1", 200), new Row("2", 500), new Row("3", 100)), r -> r.time));
    }

    @Test
    public void playItemsFollowChronologicalPosition() {
        List<String> imported = Arrays.asList("imp2", "imp1");
        List<Long> impTimes = Arrays.asList(300L, 150L);
        List<String> stored = Arrays.asList("dbNew", "dbMid", "dbOld");
        List<Long> storedTimes = Arrays.asList(500L, 250L, 100L);

        List<String> merged = LikeDateOrder.placePlayItems(
                imported, impTimes, stored, storedTimes, LikeDateOrder.Mode.NEWEST_FIRST);

        assertEquals(Arrays.asList("dbNew", "imp2", "dbMid", "imp1", "dbOld"), merged);
    }
}
