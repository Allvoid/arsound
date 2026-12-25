package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

public class LocalTrackCacheTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private final LocalTrackCache cache = new LocalTrackCache(2);

    @Test
    public void playerLookupsEvictTheLeastRecentlyUsedTrackAndItsFileStamp() throws Exception {
        Object first = new Object();
        cache.put("a", first, folder.newFile(), false);
        cache.put("b", new Object(), folder.newFile(), false);
        assertSame(first, cache.get("a", false));
        cache.put("c", new Object(), folder.newFile(), false);
        assertFalse(cache.contains("b"));
        assertNull(cache.get("b", false));
        assertSame(first, cache.get("a", false));
        assertTrue(cache.contains("c"));
    }

    @Test
    public void longListsStayCompleteWhilePlayerEntriesRotate() throws Exception {
        File first = folder.newFile();
        cache.put("a", first, first, false);
        assertSame(first, cache.get("a", true));
        cache.put("b", "b", folder.newFile(), true);
        cache.put("c", "c", folder.newFile(), true);
        for (int i = 0; i < 10; i++) cache.put("p" + i, new Object(), folder.newFile(), false);
        assertSame(first, cache.get("a", true));
        assertSame("b", cache.get("b", true));
        assertSame("c", cache.get("c", true));
        assertFalse(cache.contains("p7"));
        cache.forget(first);
        assertFalse(cache.contains("a"));
        assertTrue(cache.contains("b"));
    }

    @Test
    public void staleAndMissingFilesCannotLeaveOrphanedTracks() throws Exception {
        File file = folder.newFile();
        cache.put("list", new Object(), file, true);
        cache.put("player", new Object(), file, false);
        assertTrue(file.delete());
        cache.forgetStale();
        assertFalse(cache.put("missing", new Object(), file, false));
        assertFalse(cache.put("missing", new Object(), file, true));
        assertFalse(cache.contains("list"));
        assertFalse(cache.contains("player"));
        assertFalse(cache.contains("missing"));
    }
}
