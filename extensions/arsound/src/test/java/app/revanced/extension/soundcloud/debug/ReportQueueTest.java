package app.revanced.extension.soundcloud.debug;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

public class ReportQueueTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private ReportQueue queue() throws Exception {
        return new ReportQueue(folder.newFolder());
    }

    private static File draft(ReportQueue queue, String body) throws Exception {
        File draft = queue.newDraft();
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("kind", "crash");
        metadata.put("version", "1.3.6");
        metadata.put("device", "Test Phone");
        metadata.put("os", "17");
        metadata.put("build", "123");
        try (FileOutputStream out = new FileOutputStream(draft)) {
            ReportQueue.writeHeader(out, metadata);
            out.write(body.getBytes(StandardCharsets.UTF_8));
        }
        return draft;
    }

    private static String body(File report) throws Exception {
        byte[] all = ReportQueue.readBytes(report);
        int start = ReportQueue.bodyStart(all);
        return new String(all, start, all.length - start, StandardCharsets.UTF_8);
    }

    @Test
    public void aPublishedReportKeepsItsHeaderAndBody() throws Exception {
        ReportQueue queue = queue();
        ReportQueue.Entry entry = queue.publish(draft(queue, "line one\nline two\n"), "my comment", "tag1");
        assertNotNull(entry);
        assertEquals(1, queue.count());
        assertEquals("crash", ReportQueue.readMetadata(entry.file).get("kind"));
        assertEquals("1.3.6", ReportQueue.readMetadata(entry.file).get("version"));
        assertEquals("my comment", entry.comment());
        assertEquals("line one\nline two\n", body(entry.baseFile()));
    }

    @Test
    public void theSameTagIsQueuedOnce() throws Exception {
        ReportQueue queue = queue();
        queue.publish(draft(queue, "first"), "", "tag1");
        queue.publish(draft(queue, "second"), "", "tag1");
        assertEquals(1, queue.count());
        assertEquals("first", body(queue.entries().get(0).baseFile()));
    }

    @Test
    public void theOldestReportComesFirst() throws Exception {
        ReportQueue queue = queue();
        queue.publish(draft(queue, "old"), "", "tag1");
        Thread.sleep(5);
        queue.publish(draft(queue, "new"), "", "tag2");
        assertEquals("old", body(queue.entries().get(0).baseFile()));
    }

    @Test
    public void aClaimedReportWaitsOutOfTheQueueAndComesBackOnRetry() throws Exception {
        ReportQueue queue = queue();
        ReportQueue.Entry entry = queue.publish(draft(queue, "text"), "", "tag1");
        File claimed = entry.claim();
        assertNotNull(claimed);
        assertTrue(claimed.getName().endsWith(".sending"));
        assertEquals(0, queue.count());

        entry.retry(claimed, 3, 123456789L);
        ReportQueue.Entry after = queue.entries().get(0);
        assertEquals(3, after.attempts);
        assertEquals(123456789L, after.nextAt);
        assertEquals("tag1", after.tag);
        assertEquals("text", body(after.baseFile()));
    }

    @Test
    public void aSecondClaimOfTheSameReportFails() throws Exception {
        ReportQueue queue = queue();
        ReportQueue.Entry entry = queue.publish(draft(queue, "text"), "", "tag1");
        assertNotNull(entry.claim());
        assertNull(entry.claim());
    }

    @Test
    public void aReportTooLargeIsCutInHalfAtALine() throws Exception {
        ReportQueue queue = queue();
        StringBuilder large = new StringBuilder();
        for (int index = 0; index < 60_000; index++) large.append("line ").append(index).append(": something\n");
        ReportQueue.Entry entry = queue.publish(draft(queue, large.toString()), "", "tag1");
        long before = entry.baseFile().length();
        File claimed = entry.claim();
        assertTrue(entry.cutInHalf(claimed));
        long after = claimed.length();
        assertTrue(after < before);
        String text = new String(ReportQueue.readBytes(claimed), StandardCharsets.UTF_8);
        assertTrue(text.contains("kind=crash"));
        assertTrue(text.contains("[cut: the report was too large"));
        assertTrue(text.startsWith("arsound-report 1"));
    }

    @Test
    public void aShortReportIsNotCut() throws Exception {
        ReportQueue queue = queue();
        ReportQueue.Entry entry = queue.publish(draft(queue, "short"), "", "tag1");
        File claimed = entry.claim();
        assertFalse(entry.cutInHalf(claimed));
    }

    @Test
    public void namesAreParsedBackAndOtherFilesAreNotReports() {
        ReportQueue.Entry entry = ReportQueue.parse(new File("r-123-4-5678-abc.txt"));
        assertNotNull(entry);
        assertEquals(123, entry.created);
        assertEquals(4, entry.attempts);
        assertEquals(5678, entry.nextAt);
        assertEquals("abc", entry.tag);
        assertNull(ReportQueue.parse(new File("draft-1.txt")));
        assertNull(ReportQueue.parse(new File("last-crash")));
        assertNull(ReportQueue.parse(new File("r-broken-name.txt")));
    }

    @Test
    public void everythingWaitingCanBeDeleted() throws Exception {
        ReportQueue queue = queue();
        queue.publish(draft(queue, "text"), "comment", "tag1");
        queue.newDraft();
        queue.deleteAll();
        assertEquals(0, queue.count());
        File[] left = queue.directory().listFiles();
        assertTrue(left == null || left.length == 0);
    }

    @Test
    public void aFreshlyListedReportSuppliesHeadersAfterClaim() throws Exception {
        ReportQueue queue = queue();
        queue.publish(draft(queue, "body"), "my comment", "tag1");
        ReportQueue.Entry entry = queue.entries().get(0);
        Map<String, String> headers = ReportSender.headers(entry, entry.claim());
        assertEquals("crash", headers.get("X-Kind"));
        assertEquals("1.3.6", headers.get("X-App-Version"));
        assertEquals("123", headers.get("X-Build"));
        assertEquals("17", headers.get("X-OS"));
        assertEquals("Test Phone", headers.get("X-Device"));
        assertEquals("my+comment", headers.get("X-Comment"));
    }

    @Test
    public void retryAndRestartKeepTheCommentAndScheduleRecovery() throws Exception {
        ReportQueue queue = queue();
        ReportQueue.Entry entry = queue.publish(draft(queue, "body"), "note", "tag1");
        entry.retry(entry.claim(), 1, 123);
        ReportQueue.Entry retry = queue.entries().get(0);
        assertEquals("note", retry.comment());
        File claimed = retry.claim();
        long start = claimed.lastModified();
        long timeout = 15 * 60_000;
        ReportQueue restarted = new ReportQueue(queue.directory());
        assertEquals(start + timeout, restarted.recoverStale(start + 60_000, timeout));
        assertEquals(0, restarted.count());
        assertEquals(0, restarted.recoverStale(start + timeout, timeout));
        ReportQueue.Entry recovered = restarted.entries().get(0);
        assertEquals("note", recovered.comment());
        recovered.sent(recovered.claim());
        assertEquals(0, queue.directory().list().length);
    }
}
