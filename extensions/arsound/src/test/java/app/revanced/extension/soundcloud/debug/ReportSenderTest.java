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
    public void thePauseDoublesUpToSixHours() {
        assertEquals(0, ReportSender.backoff(0));
        assertEquals(60_000, ReportSender.backoff(1));
        assertEquals(120_000, ReportSender.backoff(2));
        assertEquals(240_000, ReportSender.backoff(3));
        assertEquals(6L * 60 * 60 * 1000, ReportSender.backoff(20));
        assertEquals(6L * 60 * 60 * 1000, ReportSender.backoff(1000));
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
    public void thePauseFollowsTheAnswer() {
        long day = 24L * 60 * 60 * 1000;
        assertEquals(120_000, ReportSender.pauseMs(429, 120_000, 0));
        // A busy server that does not say how long: a quarter of an hour, never more than a day.
        assertEquals(15 * 60_000, ReportSender.pauseMs(429, 0, 0));
        assertEquals(day, ReportSender.pauseMs(429, 7 * day, 0));
        assertEquals(day, ReportSender.pauseMs(403, 0, 0));
        assertEquals(60_000, ReportSender.pauseMs(503, 0, 0));
        assertEquals(120_000, ReportSender.pauseMs(503, 0, 1));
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
}
