package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

public class LocalTrackLoaderTest {

    public static final class FakeQueueItem {
        private final String urn;

        FakeQueueItem(String urn) {
            this.urn = urn;
        }

        public String getUrn() {
            return urn;
        }
    }

    public static final class FakeTrack {
        private final String urn;

        FakeTrack(String urn) {
            this.urn = urn;
        }

        public String getTrackUrn() {
            return urn;
        }
    }

    @After
    public void tearDown() {
        LocalTrackLoader.clearCache();
    }

    @Test
    public void skipsPreloadForLocalFilesOnly() {
        String localUrn = "sc-local:tracks:local_"
                + Base64.getUrlEncoder().withoutPadding().encodeToString("/tmp/a.flac".getBytes(StandardCharsets.UTF_8));
        assertTrue(LocalAdditions.shouldSkipPreload(new FakeQueueItem(localUrn)));
        assertFalse(LocalAdditions.shouldSkipPreload(new FakeQueueItem("soundcloud:tracks:123456")));
        assertFalse(LocalAdditions.shouldSkipPreload(null));
    }

    @Test
    public void cachesAndInvalidatesLocalTrackWhenFileChanges() throws Exception {
        File tmp = Files.createTempFile("arsound-track-test", ".flac").toFile();
        try {
            String urn = "sc-local:tracks:local_"
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(tmp.getPath().getBytes(StandardCharsets.UTF_8));
            FakeTrack track = new FakeTrack(urn);

            LocalTrackLoader.cacheTrack(track);
            assertSame(track, LocalTrackLoader.cached(urn));
            assertTrue(LocalTrackLoader.isLoaded(urn));

            // Deleting the backing file invalidates the cached entry automatically.
            assertTrue(tmp.delete());
            assertNull(LocalTrackLoader.cached(urn));
            assertFalse(LocalTrackLoader.isLoaded(urn));
        } finally {
            tmp.delete();
        }
    }
}
