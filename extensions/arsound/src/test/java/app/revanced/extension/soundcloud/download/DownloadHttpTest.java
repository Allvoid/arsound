package app.revanced.extension.soundcloud.download;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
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
}
