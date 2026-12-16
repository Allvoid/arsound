package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class HlsStartPreloadTest {
    private static final URI STREAM = URI.create("https://api-mobile.soundcloud.com/media/soundcloud:tracks:3987654321/a/stream/hls?token=example");
    private static final String CDN = "https://cf-hls-media.sndcdn.com/";
    private static final String FIRST = "#EXTINF:5,\r\n" + CDN + "first?token=x\r\n";
    private static final String END = "#EXT-X-ENDLIST\n";

    @Test public void acceptsOnlySoundCloudHlsTracks() {
        assertEquals("3987654321", HlsStartPreload.trackId(STREAM));
        for (String url : Arrays.asList(STREAM.toString().replace("https:", "http:"),
                STREAM.toString().replace(".com/", ".com.example/"),
                STREAM.toString().replace("hls", "progressive"),
                STREAM.toString().replace("tracks:", "playlists:"))) {
            assertNull(HlsStartPreload.trackId(URI.create(url)));
        }
    }

    @Test public void readsOnlyFirstSegmentAndOptionalInit() {
        String body = FIRST + "#EXTINF:6,\n" + CDN + "later\n" + END;
        String cloud = "https://playback.media-streaming.soundcloud.cloud/";
        assertEquals(Collections.singletonList(URI.create(cloud + "first?token=x")),
                HlsStartPreload.opening(STREAM, "#EXTM3U\n" + body.replace(CDN, cloud)));
        URI first = URI.create(CDN + "first?token=x");
        assertEquals(Collections.singletonList(first), HlsStartPreload.opening(STREAM, "#EXTM3U\r\n" + body));
        assertEquals(Arrays.asList(URI.create(CDN + "init"), first),
                HlsStartPreload.opening(STREAM, "#EXTM3U\n#EXT-X-MAP:URI=\"" + CDN + "init\"\n" + body));
    }

    @Test public void skipsUnsupportedOrIncompletePlaylists() {
        for (String extra : Arrays.asList("#EXT-X-KEY:METHOD=AES-128", "#EXT-X-BYTERANGE:600@0",
                "#EXT-X-STREAM-INF:BANDWIDTH=64000", "#EXT-X-MAP:URI=\"file:///local\"")) {
            assertTrue(HlsStartPreload.opening(STREAM, "#EXTM3U\n" + extra + "\n" + FIRST + END).isEmpty());
        }
        assertTrue(HlsStartPreload.opening(STREAM, "#EXTM3U\n" + FIRST).isEmpty());
        assertTrue(HlsStartPreload.opening(STREAM, "#EXTM3U\n" + CDN + "part\n" + END).isEmpty());
    }

    @Test public void rejectsUnexpectedMediaUrls() {
        for (String url : Arrays.asList("file:///local", "http://cf.sndcdn.com/a", "https://bad.sndcdn.com.example/a",
                "https://bad@cf.sndcdn.com/a", "https://cf.sndcdn.com:444/a", "not a uri")) {
            assertTrue(HlsStartPreload.opening(STREAM, "#EXTM3U\n#EXTINF:5,\n" + url + "\n" + END).isEmpty());
        }
    }

    @Test public void boundsMediaAndRejectsTruncatedManifest() throws Exception {
        HlsStartPreload.Reader full = (buffer, size) -> size;
        assertEquals(17001, HlsStartPreload.drain(full, 17001, () -> true, null));
        ByteArrayOutputStream manifest = new ByteArrayOutputStream();
        assertEquals(-1, HlsStartPreload.drain(full, 17001, () -> true, manifest));
        assertEquals(17001, manifest.size());
        assertEquals(-1, HlsStartPreload.drain((b, n) -> 0, 100, () -> true, null));
    }

    @Test public void aManifestOfExactlyTheLimitIsNotCut() throws Exception {
        int[] left = {100};
        HlsStartPreload.Reader exact = (buffer, size) -> {
            int count = Math.min(size, left[0]);
            left[0] -= count;
            return count == 0 ? -1 : count;
        };
        ByteArrayOutputStream manifest = new ByteArrayOutputStream();
        assertEquals(100, HlsStartPreload.drain(exact, 100, () -> true, manifest));
        assertEquals(100, manifest.size());
    }

    @Test public void stopsReadingWhenUserSkips() throws Exception {
        int[] reads = {0};
        assertEquals(-1, HlsStartPreload.drain((buffer, size) -> ++reads[0],
                100, () -> reads[0] == 0, null));
        assertEquals(1, reads[0]);
    }
}
