package app.revanced.extension.soundcloud.debug;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.zip.GZIPInputStream;

public class ReportSenderTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void weeklyFromThirdFailure() {
        long day = 86_400_000L;
        assertEquals(0, ReportSender.backoff(0));
        assertEquals(2 * day, ReportSender.backoff(1));
        assertEquals(2 * day, ReportSender.backoff(2));
        assertEquals(7 * day, ReportSender.backoff(3));
        assertEquals(7 * day, ReportSender.backoff(1000));
    }

    @Test
    public void headerValuesStayAscii() {
        assertEquals("Samsung SM-S918B", ReportSender.headerSafe("Samsung SM-S918B"));
        assertEquals("Android 15", ReportSender.headerSafe("Android 15"));
        assertEquals("", ReportSender.headerSafe("телефон"));
        assertEquals("Redmi Note 10", ReportSender.headerSafe("Redmi\nNote 10"));
    }

    @Test
    public void everyAnswerHasItsOutcome() {
        assertEquals(ReportSender.Outcome.SENT, ReportSender.outcome(201));
        assertEquals(ReportSender.Outcome.RETRY, ReportSender.outcome(429));
        assertEquals(ReportSender.Outcome.RETRY, ReportSender.outcome(403));
        assertEquals(ReportSender.Outcome.RETRY, ReportSender.outcome(503));
        assertEquals(ReportSender.Outcome.CUT, ReportSender.outcome(413));
        assertEquals(ReportSender.Outcome.DROP, ReportSender.outcome(400));
        assertEquals(ReportSender.Outcome.DROP, ReportSender.outcome(415));
    }

    @Test
    public void aTransportFailureAndTimeoutAreRetried() {
        assertEquals(ReportSender.Outcome.RETRY, ReportSender.outcome(0));
        assertEquals(ReportSender.Outcome.RETRY, ReportSender.outcome(408));
    }

    @Test
    public void theServerWaitIsUsedWhenItSaysOne() {
        long day = 86_400_000L;
        TempQueue queue = new TempQueue(folder);
        ReportQueue.Entry entry = queue.entry();
        File claimed = entry.claim();
        // A 429 with Retry-After: the server's number, not our own 48 hours.
        long soon = ReportSender.finish(entry, claimed, false, new ReportPost.Answer(429, 60_000, ""), 1000, 0);
        assertEquals(61_000, soon);
        // Without one, the usual pause grows.
        ReportQueue.Entry next = queue.entry();
        assertEquals(1000 + 2 * day,
                ReportSender.finish(next, next.claim(), false, new ReportPost.Answer(503, 0, ""), 1000, 0));
    }

    @Test
    public void theQueueHeaderIsNotSent() throws Exception {
        ReportQueue queue = new ReportQueue(folder.newFolder());
        File draft = queue.newDraft();
        try (FileOutputStream out = new FileOutputStream(draft)) {
            ReportQueue.writeHeader(out, Collections.singletonMap("kind", "crash"));
            out.write("the body\nwith two lines\n".getBytes(StandardCharsets.UTF_8));
        }
        ReportQueue.Entry entry = queue.publish(draft, "", "tag1");
        byte[] gzipped = ReportSender.gzipped(entry.baseFile());
        assertTrue(gzipped.length > 2 && gzipped[0] == 0x1f && gzipped[1] == (byte) 0x8b);
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(gzipped))) {
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = in.read(buffer)) > 0) text.write(buffer, 0, count);
            assertEquals("the body\nwith two lines\n", text.toString("UTF-8"));
        }
    }

    @Test
    public void theFailureCountOfTheLogsStaysInTheirQueue() {
        long day = 86_400_000L;
        TempQueue queue = new TempQueue(folder);
        // An uptime part inherits the logs' carried failures: a week from three.
        ReportQueue.Entry uptime = queue.entry();
        assertEquals(1000 + 7 * day,
                ReportSender.finish(uptime, uptime.claim(), true, new ReportPost.Answer(503, 0, ""), 1000, 3));
        // A crash report does not: 48 hours, as its own first failure.
        ReportQueue.Entry report = queue.entry();
        assertEquals(1000 + 2 * day,
                ReportSender.finish(report, report.claim(), false, new ReportPost.Answer(503, 0, ""), 1000, 3));
    }

    @Test
    public void aCutReportIsTriedAgainSoonAndAnUptimePartIsNot() {
        long day = 86_400_000L;
        TempQueue queue = new TempQueue(folder);
        ReportQueue.Entry entry = queue.entry(300 * 1024);
        // 413: the body is cut in half, so the smaller one is tried in a minute, not after 48 hours.
        assertEquals(61_000,
                ReportSender.finish(entry, entry.claim(), false, new ReportPost.Answer(413, 0, ""), 1000, 0));
        // An uptime part is never cut (its bytes are kept): the usual pause.
        ReportQueue.Entry part = queue.entry(300 * 1024);
        assertEquals(1000 + 2 * day,
                ReportSender.finish(part, part.claim(), true, new ReportPost.Answer(413, 0, ""), 1000, 0));
        // A report too small to cut is dropped, not paused for days.
        ReportQueue.Entry small = queue.entry(1024);
        assertEquals(0,
                ReportSender.finish(small, small.claim(), false, new ReportPost.Answer(413, 0, ""), 1000, 0));
    }

    @Test
    public void sendNowSkipsAnOpenWindowButForcesRetriesAndSendsCrashes() throws Exception {
        TempQueue reports = new TempQueue(folder);
        UptimeQueue logs = new UptimeQueue(folder.newFolder(), Collections.singletonMap("kind", "uptime"), 100);
        logs.append(100, "retry");
        long now = 100 + UptimeQueue.WINDOW_MS;
        ReportQueue.Entry old = logs.queue.entries().get(0);
        old.retry(old.claim(), 1, now + 5000);
        logs.append(now, "still open");
        reports.entry();
        assertEquals(now + UptimeQueue.WINDOW_MS, ReportSender.sendDue(reports.queue, logs, () -> now,
                () -> true, (entry, file, uptime) -> new ReportPost.Answer(201, 0, ""), true));
        assertEquals(0, reports.queue.count());
        assertEquals(1, logs.queue.count());
        assertEquals(now, logs.queue.entries().get(0).created);
    }

    @Test
    public void lostClaimDoesNotBlockAnotherReadyReport() {
        TempQueue reports = new TempQueue(folder);
        reports.entry();
        reports.entry();
        boolean[] first = {true};
        long next = ReportSender.sendDue(reports.queue, null, System::currentTimeMillis, () -> {
            if (first[0]) {
                first[0] = false;
                assertTrue(reports.queue.entries().get(0).file.delete());
            }
            return true;
        }, (entry, file, uptime) -> new ReportPost.Answer(201, 0, ""));
        assertTrue(next > 0);
        assertEquals(0, reports.queue.count());
    }

    @Test
    public void eachQueuePausesOnItsFirstFailure() throws Exception {
        TempQueue reports = new TempQueue(folder);
        reports.entry();
        reports.entry();
        UptimeQueue logs = new UptimeQueue(folder.newFolder(), Collections.singletonMap("kind", "uptime"), 100);
        logs.append(100, "first");
        logs.append(100 + UptimeQueue.WINDOW_MS, "second");
        long now = 100 + 2 * UptimeQueue.WINDOW_MS;
        int[] calls = new int[2];
        assertEquals(now + 1000, ReportSender.sendDue(reports.queue, logs, () -> now, () -> true,
                (entry, file, uptime) -> {
                    calls[uptime ? 1 : 0]++;
                    return new ReportPost.Answer(uptime ? 503 : 429, uptime ? 0 : 1000, "");
                }));
        assertEquals(1, calls[0]);
        assertEquals(1, calls[1]);
    }

    @Test
    public void offlineDuringLastCompressionStillWatchesForNetwork() {
        TempQueue reports = new TempQueue(folder);
        reports.entry();
        boolean[] online = {true};
        assertEquals(ReportSender.OFFLINE, ReportSender.sendDue(reports.queue, null, System::currentTimeMillis,
                () -> online[0], (entry, file, uptime) -> {
                    online[0] = false;
                    return null;
                }));
        assertEquals(0, reports.queue.entries().get(0).attempts);
    }

    @Test
    public void disconnectAfterOptOutDoesNotRetry() throws Exception {
        UptimeQueue logs = new UptimeQueue(folder.newFolder(), Collections.singletonMap("kind", "uptime"), 100);
        logs.append(100, "cancel");
        ReportPost.Cancellation cancellation = new ReportPost.Cancellation();
        assertEquals(0, ReportSender.sendDue(null, logs, () -> 100 + UptimeQueue.WINDOW_MS, () -> true,
                (entry, file, uptime) -> {
                    cancellation.cancel();
                    throw new java.io.IOException("disconnected");
                }, false, uptime -> !cancellation.cancelled));
        assertTrue(logs.queue.entries(true).isEmpty());
    }

    /** A queue with reports in it, added one after another. */
    private static final class TempQueue {
        private final ReportQueue queue;
        private int made;

        TempQueue(TemporaryFolder folder) {
            try {
                queue = new ReportQueue(folder.newFolder());
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
        }

        ReportQueue.Entry entry() {
            return entry(5);
        }

        /** A report whose body is about [bytes] long, made of whole lines (so it can be cut at one). */
        ReportQueue.Entry entry(int bytes) {
            try {
                File draft = queue.newDraft();
                try (FileOutputStream out = new FileOutputStream(draft)) {
                    ReportQueue.writeHeader(out, Collections.singletonMap("kind", "crash"));
                    String line = new String(new char[79]).replace('\0', 'x') + "\n";
                    for (int written = 0; written < bytes; written += line.length()) {
                        out.write(line.getBytes(StandardCharsets.UTF_8));
                    }
                }
                return queue.publish(draft, "", "t" + (++made));
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }
}
