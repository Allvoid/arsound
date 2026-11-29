package app.revanced.extension.soundcloud.download;

import java.io.File;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class DownloadQueueStoreTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void unfinishedWorkIsRestoredWithoutPersistingLinksAndDuplicates() throws Exception {
        File directory = temporary.newFolder();
        DownloadQueueStore first = new DownloadQueueStore(directory);
        assertTrue(first.put(new DownloadQueueStore.Task("123", "Music/Arsound/", "456", true)));
        assertFalse(first.put(new DownloadQueueStore.Task("123", "another", null, false)));
        DownloadQueueStore restored = new DownloadQueueStore(directory);
        assertEquals(1, restored.snapshot().size());
        DownloadQueueStore.Task task = restored.snapshot().get(0);
        assertEquals("123", task.id);
        assertEquals("Music/Arsound/", task.location);
        assertEquals("456", task.playlist);
        assertTrue(task.notify);
        String json = new String(Files.readAllBytes(new File(directory, "123.json").toPath()), "UTF-8");
        assertFalse(json.contains("url"));
        assertFalse(json.contains("authorization"));
    }

    @Test public void finishedAndCancelledTracksDoNotReturnAfterRestart() throws Exception {
        File directory = temporary.newFolder();
        DownloadQueueStore queue = new DownloadQueueStore(directory);
        queue.put(new DownloadQueueStore.Task("1", "Music/Arsound/", null, false));
        queue.put(new DownloadQueueStore.Task("2", "Music/Arsound/", null, false));
        queue.remove("1");
        DownloadQueueStore restored = new DownloadQueueStore(directory);
        assertFalse(restored.contains("1"));
        assertTrue(restored.contains("2"));
        restored.remove("2");
        assertTrue(new DownloadQueueStore(directory).isEmpty());
    }

    @Test public void interruptedWriteDoesNotReplaceAPublishedIntention() throws Exception {
        File directory = temporary.newFolder();
        new DownloadQueueStore(directory).put(new DownloadQueueStore.Task("1", "Music/Arsound/", null, false));
        Files.write(new File(directory, "2.part").toPath(), "{broken".getBytes("UTF-8"));
        assertEquals(1, new DownloadQueueStore(directory).snapshot().size());
    }

    @Test public void failedSaveDoesNotAppearInTheQueue() throws Exception {
        File unavailable = temporary.newFile();
        try {
            new DownloadQueueStore(unavailable).put(new DownloadQueueStore.Task("1", "Music/Arsound/", null, false));
            fail("Must report storage failure");
        } catch (java.io.IOException expected) { }
    }

    @Test public void aLateCompletionCannotRemoveANewerRequestForTheSameTrack() throws Exception {
        DownloadQueueStore queue = new DownloadQueueStore(temporary.newFolder());
        DownloadQueueStore.Task old = new DownloadQueueStore.Task("1", "old folder", null, false);
        queue.put(old);
        queue.remove("1");
        DownloadQueueStore.Task replacement = new DownloadQueueStore.Task("1", "new folder", null, true);
        queue.put(replacement);
        assertFalse(queue.contains(old));
        queue.remove(old);
        assertTrue(queue.contains(replacement));
        assertEquals("new folder", queue.snapshot().get(0).location);
    }

    @Test public void corruptedEntryIsSkippedWithoutBreakingValidTasks() throws Exception {
        File directory = temporary.newFolder();
        new DownloadQueueStore(directory).put(new DownloadQueueStore.Task("1", "Music/Arsound/", null, false));
        Files.write(new File(directory, "2.json").toPath(), "{not-valid-json".getBytes("UTF-8"));
        DownloadQueueStore restored = new DownloadQueueStore(directory);
        assertEquals(1, restored.snapshot().size());
        assertTrue(restored.contains("1"));
        assertFalse(new File(directory, "2.json").exists());
    }

    @Test public void playlistOrderSurvivesRestartWithinSameSecond() throws Exception {
        File directory = temporary.newFolder();
        DownloadQueueStore first = new DownloadQueueStore(directory);
        first.put(new DownloadQueueStore.Task("900", "Music/Arsound/", "p1", false));
        first.put(new DownloadQueueStore.Task("200", "Music/Arsound/", "p1", false));
        first.put(new DownloadQueueStore.Task("1000", "Music/Arsound/", "p1", false));
        java.util.List<DownloadQueueStore.Task> restored = new DownloadQueueStore(directory).snapshot();
        assertEquals(3, restored.size());
        assertEquals("900", restored.get(0).id);
        assertEquals("200", restored.get(1).id);
        assertEquals("1000", restored.get(2).id);
    }
}
