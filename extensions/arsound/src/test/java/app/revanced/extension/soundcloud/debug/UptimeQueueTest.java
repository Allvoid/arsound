package app.revanced.extension.soundcloud.debug;

import static org.junit.Assert.*;

import app.revanced.extension.shared.debug.PlaybackLog;
import app.revanced.extension.soundcloud.settings.Settings;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.zip.GZIPInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class UptimeQueueTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private UptimeQueue open(long now) {
        return new UptimeQueue(folder.getRoot(), Collections.singletonMap("kind", "uptime"), now);
    }

    private String content(ReportQueue.Entry entry) throws Exception {
        byte[] all = ReportQueue.readBytes(entry.file);
        int start = ReportQueue.bodyStart(all);
        String body;
        if ("gzip".equals(ReportQueue.readMetadata(entry.file).get("encoding"))) {
            try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(all, start, all.length - start))) {
                body = new String(gzip.readAllBytes(), StandardCharsets.UTF_8);
            }
        } else {
            body = new String(all, start, all.length - start, StandardCharsets.UTF_8);
        }
        return body.substring(body.indexOf('\n') + 1);
    }

    @Test public void loggingDefaultsOnAndAnUploadFailureCannotInterruptPlayback() {
        assertTrue(Settings.UPTIME_LOGS_DEFAULT);
        boolean enabled = PlaybackLog.enabled;
        PlaybackLog.Upload original = PlaybackLog.upload;
        try {
            PlaybackLog.enabled = true;
            PlaybackLog.upload = (timestamp, tag, message) -> { throw new IllegalStateException("writer failed"); };
            PlaybackLog.append("player", "test event");
            UptimeLogs.configure(null); // Even a missing application context must be harmless.
            assertNull(PlaybackLog.upload);
        } finally {
            PlaybackLog.enabled = enabled;
            PlaybackLog.upload = original;
        }
    }

    @Test public void resumeWindowThenRotateAndRetryWithoutChangingBytes() throws Exception {
        long end = 100 + UptimeQueue.WINDOW_MS;
        open(100).append(100, "first\n");
        UptimeQueue logs = open(end - 10);
        logs.append(end - 1, "second\n");
        ReportQueue.Entry part = logs.queue.entries().get(0);
        assertEquals(end, part.nextAt);
        assertNull(logs.claim(part, end - 1));
        assertEquals("first\nsecond\n", content(part));
        File claimed = logs.claim(part, end);
        assertNotNull(claimed);
        logs.append(end, "third\n");
        for (int code : new int[]{413, 400, 429, 500, 0, 201}) {
            ReportSender.finish(part, claimed, true, new ReportPost.Answer(code, 0, ""), end, 0);
            if (code == 201) break;
            logs = open(end + 1);
            assertEquals(2, logs.queue.count());
            part = logs.queue.entries().get(0);
            assertEquals("first\nsecond\n", content(part));
            assertTrue(part.nextAt > end);
            claimed = logs.claim(part, part.nextAt);
            assertNotNull(claimed);
        }
        assertEquals(1, logs.queue.count());
        assertEquals("third\n", content(logs.queue.entries().get(0)));
        logs.clear();
        logs.append(end + 1, "after opt out");
        assertEquals(0, logs.queue.count());
    }

    @Test public void aFailedUptimePartWaitsTwoDaysAndOfflineDoesNotCount() throws Exception {
        long day = 86_400_000L;
        long[] now = {100L};
        int[] requests = {0};
        boolean[] online = {false};
        UptimeQueue logs = open(now[0]);
        assertTrue(logs.append(now[0], "first"));
        now[0] += 2 * day;  // the 48-hour window is over
        java.util.function.LongSupplier pass = () -> ReportSender.sendDue(null, open(now[0]),
                () -> now[0], () -> online[0], (entry, file, uptime) -> {
                    ++requests[0];
                    return new ReportPost.Answer(429, 0, "");
                });
        assertEquals(ReportSender.OFFLINE, pass.getAsLong());
        assertEquals(0, requests[0]);
        online[0] = true;
        long deadline = now[0] + 2 * day;
        assertEquals(deadline, pass.getAsLong());
        assertEquals(1, requests[0]);
        now[0] = deadline - 1;
        assertEquals(deadline, pass.getAsLong());  // a wake-up, nothing is sent
        assertEquals(1, requests[0]);
        now[0] = deadline;
        online[0] = false;
        assertEquals(ReportSender.OFFLINE, pass.getAsLong());  // offline is not a failure
        assertEquals(1, requests[0]);
        online[0] = true;
        // The next failure waits two days again: the offline pass counted nothing.
        deadline += 2 * day;
        assertEquals(deadline, pass.getAsLong());
        assertEquals(2, requests[0]);
    }

    @Test public void aCrashReportIsNotHeldByAnUptimeFailure() throws Exception {
        long day = 86_400_000L;
        long[] now = {100L};
        UptimeQueue logs = open(now[0]);
        logs.append(now[0], "first");
        now[0] += 2 * day;
        assertEquals(now[0] + 2 * day, ReportSender.sendDue(null, open(now[0]), () -> now[0], () -> true,
                (entry, file, uptime) -> { throw new java.io.IOException("no response"); }));

        ReportQueue reports = new ReportQueue(folder.newFolder());
        File draft = reports.newDraft();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(draft)) {
            ReportQueue.writeHeader(out, Collections.singletonMap("kind", "crash"));
            out.write("body\n".getBytes(StandardCharsets.UTF_8));
        }
        reports.publish(draft, "", "tag");
        now[0] += 1_000;
        List<String> sent = new java.util.ArrayList<>();
        long next = ReportSender.sendDue(reports, open(now[0]), () -> now[0], () -> true,
                (entry, file, uptime) -> {
                    sent.add(uptime ? "uptime" : "report");
                    return new ReportPost.Answer(201, 0, "");
                });
        // The crash report goes at once; only the uptime part waits.
        assertEquals(Collections.singletonList("report"), sent);
        assertTrue(next > now[0]);
    }

    @Test public void archiveWhileOfflineThenExpireByCreationEvenIfRecentlyClaimed() throws Exception {
        long start = 100;
        long expires = start + UptimeQueue.KEEP_MS;
        String line = new String(new char[100_000]).replace('\0', 'x');
        UptimeQueue logs = open(start);
        logs.append(start, line);
        long end = start + UptimeQueue.WINDOW_MS;
        assertEquals(ReportSender.OFFLINE, ReportSender.sendDue(null, logs, () -> end, () -> false,
                (entry, file, uptime) -> { throw new AssertionError("offline"); }));
        ReportQueue.Entry stored = logs.queue.entries().get(0);
        assertEquals(expires, logs.maintenanceAt);
        assertTrue(stored.file.length() < 1024);
        assertEquals(line, content(stored));
        byte[] all = ReportQueue.readBytes(stored.file);
        assertArrayEquals(java.util.Arrays.copyOfRange(all, ReportQueue.bodyStart(all), all.length),
                ReportSender.gzipped(stored.file));
        logs.maintain(expires - 1);
        assertArrayEquals(all, ReportQueue.readBytes(stored.file));
        File claimed = stored.claim();
        assertNotNull(claimed);
        logs.maintain(expires);
        assertFalse(claimed.exists());
        assertTrue(logs.queue.entries(true).isEmpty());
    }

    @Test public void expiredFailedPartLeavesOnlyTheCooldownUntilSuccess() throws Exception {
        long day = 86_400_000L;
        long start = 100;
        UptimeQueue logs = open(start);
        logs.append(start, "expired");
        ReportQueue.Entry old = logs.queue.entries().get(0);
        long deadline = start + 13 * day;
        old.retry(old.claim(), 3, deadline);
        logs.append(start + 6 * day, "pending");
        logs.maintain(start + 7 * day);
        assertEquals(1, logs.queue.count());
        assertEquals(deadline, open(start + 7 * day).blockedUntil);
        assertEquals(3, open(start + 7 * day).carriedFailures);
        UptimeQueue fresh = open(deadline - 3 * day);
        fresh.append(deadline - 3 * day, "ready");
        assertEquals(deadline, ReportSender.sendDue(null, fresh, () -> deadline - 1, () -> true,
                (entry, file, uptime) -> { throw new AssertionError("too early"); }));
        assertEquals(0, ReportSender.sendDue(null, open(deadline), () -> deadline, () -> true,
                (entry, file, uptime) -> new ReportPost.Answer(201, 0, "")));
        assertEquals(0, open(deadline).carriedFailures);
        assertEquals(0, logs.queue.count());
    }

    @Test public void sizeLimitUsesTheArchivedSizesInTheSamePass() throws Exception {
        UptimeQueue logs = open(100);
        String line = "x".repeat(8 * 1024 * 1024 - 1024);
        for (int i = 0; i < 17; i++) logs.append(100 + i, line);
        assertTrue(logs.queue.entries().stream().mapToLong(e -> e.file.length()).sum() > UptimeQueue.MAX_TOTAL_BYTES);
        logs.maintain(100 + UptimeQueue.WINDOW_MS);
        assertEquals(17, logs.queue.count());
        for (ReportQueue.Entry entry : logs.queue.entries()) {
            assertEquals("gzip", ReportQueue.readMetadata(entry.file).get("encoding"));
            assertTrue(entry.file.length() < 10000);
        }
    }

    @Test public void largeWindowSplitsIntoCompletePartsWithTheSameDeadline() throws Exception {
        UptimeQueue logs = open(20);
        String line = new String(new char[5 * 1024 * 1024]).replace('\0', 'x');
        logs.append(20, line);
        logs.append(21, line + "end");
        List<ReportQueue.Entry> parts = logs.queue.entries();
        assertEquals(2, parts.size());
        assertEquals(parts.get(0).nextAt, parts.get(1).nextAt);
        assertEquals(line, content(parts.get(0)));
        assertEquals(line + "end", content(parts.get(1)));
        assertEquals("uptime", ReportQueue.readMetadata(parts.get(0).file).get("kind"));
        logs.maintain(22);
        assertEquals("gzip", ReportQueue.readMetadata(parts.get(0).file).get("encoding"));
        assertEquals(line, content(parts.get(0)));
        assertTrue(parts.get(0).file.length() < 10000);
        open(23).append(23, "more");
        assertEquals(line + "endmore", content(parts.get(1)));
    }
}
