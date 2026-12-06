package app.revanced.extension.soundcloud.download;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class DownloadHttpTest {
    @Test
    public void withRetryStopsImmediatelyWhenCancelled() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicInteger attempts = new AtomicInteger();
        try {
            DownloadHttp.withRetry(() -> {
                if (attempts.incrementAndGet() == 1) cancelled.set(true);
                throw new IOException("transient");
            }, cancelled::get);
            fail("Expected IOException on cancellation");
        } catch (IOException ex) {
            assertEquals(1, attempts.get());
        }

        cancelled.set(true);
        try {
            DownloadHttp.withRetry(() -> {
                attempts.incrementAndGet();
                return "ok";
            }, cancelled::get);
            fail("Expected InterruptedIOException when pre-cancelled");
        } catch (InterruptedIOException ex) {
            assertEquals(1, attempts.get());
        }
    }

    @Test
    public void resumedFileMustMatchBothOffsetAndSize() {
        assertEquals(100, ProgressiveDownloader.resumedTotal("bytes 20-99/100", 20, 80, 100));
        assertEquals(100, ProgressiveDownloader.resumedTotal("bytes 20-39/100", 20, -1, -1));
        assertEquals(-1, ProgressiveDownloader.resumedTotal("bytes 0-79/100", 20, 80, 100));
        assertEquals(-1, ProgressiveDownloader.resumedTotal("bytes 20-99/101", 20, 80, 100));
        assertEquals(-1, ProgressiveDownloader.resumedTotal("bytes 20-99/100", 20, 79, 100));
        assertEquals(-1, ProgressiveDownloader.resumedTotal(null, 20, 80, 100));
    }

    @Test
    public void oversizedPartsFailWithoutRetryEvenWhenLengthIsUnknown() throws Exception {
        for (long declared : new long[]{-1, 5}) {
            try {
                DownloadHttp.readAll(new ByteArrayInputStream(new byte[5]), declared, "part", 4);
                fail("oversized part");
            } catch (IOException ex) {
                org.junit.Assert.assertFalse(DownloadHttp.isTransient(ex));
            }
        }
        assertEquals(4, DownloadHttp.readAll(new ByteArrayInputStream(new byte[4]), -1, "part", 4).length);
    }

    @Test
    public void readAllRejectsEmptyAndTruncatedStreams() throws Exception {
        try {
            DownloadHttp.readAll(new ByteArrayInputStream(new byte[0]), 0, "https://example/empty");
            fail("Expected IOException for empty body");
        } catch (IOException ex) {
            assertTrue(ex.getMessage().contains("Empty"));
        }
        try {
            DownloadHttp.readAll(new ByteArrayInputStream(new byte[]{1, 2}), 5, "https://example/short");
            fail("Expected IOException for truncated body");
        } catch (IOException ex) {
            assertTrue(ex.getMessage().contains("Truncated"));
        }
        assertArrayEquals(new byte[]{1, 2, 3, 4},
                DownloadHttp.readAll(new ByteArrayInputStream(new byte[]{1, 2, 3, 4}), 4, "https://example/ok"));
    }

    @Test
    public void longPlaylistFitsButOversizedResponsesStillFail() throws Exception {
        byte[] eightHourPlaylist = new byte[2_547_666];
        assertEquals(eightHourPlaylist.length, DownloadHttp.readPlaylist(
                new ByteArrayInputStream(eightHourPlaylist), eightHourPlaylist.length, "playlist").length());

        byte[] oversized = new byte[4 * 1024 * 1024 + 1];
        IOException error = assertThrows(IOException.class, () -> DownloadHttp.readPlaylist(
                new ByteArrayInputStream(oversized), -1, "playlist"));
        org.junit.Assert.assertFalse(DownloadHttp.isTransient(error));
    }
}
