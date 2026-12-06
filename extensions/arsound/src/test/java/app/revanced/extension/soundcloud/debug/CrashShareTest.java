package app.revanced.extension.soundcloud.debug;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CrashShareTest {
    @Test
    public void keepsKnownResourceIdAndOmitsArbitraryMessages() {
        Throwable missing = new NullPointerException("Missing required view with ID: com.arsound.app:id/track_page_metadata_row");
        Throwable error = new IllegalStateException("https://example.test/?access_token=secret", missing);

        String report = CrashShare.stack(error);

        assertTrue(report.contains("java.lang.IllegalStateException"));
        assertTrue(report.contains("Caused by: java.lang.NullPointerException"));
        assertTrue(report.contains("com.arsound.app:id/track_page_metadata_row"));
        assertFalse(report.contains("access_token"));
        assertFalse(report.contains("secret"));
    }
}
