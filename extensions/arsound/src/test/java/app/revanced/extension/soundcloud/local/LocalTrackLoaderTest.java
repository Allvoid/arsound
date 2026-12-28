package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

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

    @Test
    public void recognizesAndNormalizesLegacyCorruptedLocalTrackUrns() throws Exception {
        File tmp = Files.createTempFile("arsound-legacy-urn", ".mp3").toFile();
        try {
            String encoded = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(tmp.getPath().getBytes(StandardCharsets.UTF_8));
            String scLocal = "sc-local:tracks:local_" + encoded;
            String corrupted = "soundcloud:tracks:local_" + encoded;

            assertTrue(Urns.isLocalFileUrnText(scLocal));
            assertTrue(Urns.isLocalFileUrnText(corrupted));
            assertFalse(Urns.isLocalFileUrnText("soundcloud:tracks:123456"));
            assertFalse(Urns.isLocalFileUrnText("soundcloud:tracks:local_"));
            assertEquals(tmp, Urns.decodeLocalFileUrn(scLocal));
            assertEquals(tmp, Urns.decodeLocalFileUrn(corrupted));
            assertEquals(scLocal, Urns.cacheKey(corrupted));
            assertTrue(LocalAdditions.shouldSkipPreload(new FakeQueueItem(corrupted)));

            FakeTrack track = new FakeTrack(scLocal);
            LocalTrackLoader.cacheTrack(track);
            assertSame(track, LocalTrackLoader.cached(corrupted));
        } finally {
            tmp.delete();
        }
    }

    @Test
    public void filtersLocalOnlyPlaylistsFromNetworkBatchSets() {
        Set<String> mixed = new LinkedHashSet<>(Arrays.asList(
                LocalPlaylists.IMPORTED,
                "soundcloud:playlists:12345",
                LocalPlaylists.SAVED_QUEUE));
        Set<?> filtered = LocalPlaylists.withoutLocalUrns(mixed);
        assertEquals(Collections.singleton("soundcloud:playlists:12345"), filtered);

        Set<String> onlyLocal = new LinkedHashSet<>(Arrays.asList(
                LocalPlaylists.IMPORTED, LocalPlaylists.SAVED_QUEUE));
        assertTrue(LocalPlaylists.containsOnlyLocalUrns(onlyLocal));
        assertTrue(LocalPlaylists.withoutLocalUrns(onlyLocal).isEmpty());

        Set<String> onlyRemote = Collections.singleton("soundcloud:playlists:999");
        assertFalse(LocalPlaylists.containsOnlyLocalUrns(onlyRemote));
        assertSame(onlyRemote, LocalPlaylists.withoutLocalUrns(onlyRemote));
        assertFalse(LocalPlaylists.containsOnlyLocalUrns(Collections.emptySet()));
    }
}
