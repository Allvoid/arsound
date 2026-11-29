package app.revanced.extension.soundcloud.download;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class DownloadAvailabilityTest {
    @Test
    public void http403AndRateLimitCodesAreTransient() {
        assertTrue(DownloadTrackPatch.isTransientCode("403"));
        assertTrue(DownloadTrackPatch.isTransientCode("429"));
        assertTrue(DownloadTrackPatch.isTransientCode("401"));
        assertTrue(DownloadTrackPatch.isTransientCode("500"));
        assertTrue(DownloadTrackPatch.isTransientCode("503"));

        assertFalse(DownloadTrackPatch.isTransientCode("404"));
        assertFalse(DownloadTrackPatch.isTransientCode("400"));
        assertFalse(DownloadTrackPatch.isTransientCode("200"));
        assertFalse(DownloadTrackPatch.isTransientCode(null));
    }

    @Test
    public void allTranscodingsReturning403ThrowsInsteadOfNoStream() throws Exception {
        JSONObject track = new JSONObject("{\"policy\":\"ALLOW\",\"media\":{\"transcodings\":["
                + "{\"url\":\"https://api-v2.soundcloud.com/media/1\",\"format\":{\"protocol\":\"progressive\",\"mime_type\":\"audio/mpeg\"}},"
                + "{\"url\":\"https://api-v2.soundcloud.com/media/2\",\"format\":{\"protocol\":\"hls\",\"mime_type\":\"audio/mpeg\"}}"
                + "]}}");
        try {
            DownloadTrackPatch.sourceOfTrack("1", track, endpoint -> {
                throw new IOException("HTTP 403");
            });
            fail("Expected IOException when every transcoding fails with HTTP 403");
        } catch (IOException ex) {
            assertEquals("HTTP 403", ex.getMessage());
        }
    }

    @Test
    public void oneTranscodingReturning403StillAllowsFallbackTranscoding() throws Exception {
        JSONObject track = new JSONObject("{\"policy\":\"ALLOW\",\"media\":{\"transcodings\":["
                + "{\"url\":\"https://api-v2.soundcloud.com/media/1\",\"quality\":\"hq\",\"format\":{\"protocol\":\"progressive\",\"mime_type\":\"audio/mpeg\"}},"
                + "{\"url\":\"https://api-v2.soundcloud.com/media/2\",\"quality\":\"lq\",\"format\":{\"protocol\":\"progressive\",\"mime_type\":\"audio/mpeg\"}}"
                + "]}}");
        AtomicInteger calls = new AtomicInteger();
        TrackSource source = DownloadTrackPatch.sourceOfTrack("1", track, endpoint -> {
            if (calls.getAndIncrement() == 0) throw new IOException("HTTP 403");
            return "https://cdn.example/fallback.mp3";
        });
        assertEquals(TrackSource.Status.READY, source.status);
        assertEquals("https://cdn.example/fallback.mp3", source.url);
    }

    @Test
    public void noStreamAndGenericUnavailableAreNeverCached() {
        assertFalse(UnavailableTracks.isCacheable(TrackSource.Status.REQUIRES_PROFILE_SEARCH));
        assertFalse(UnavailableTracks.isCacheable(TrackSource.Status.UNAVAILABLE));
        assertFalse(UnavailableTracks.isCacheable(null));

        assertTrue(UnavailableTracks.isCacheable(TrackSource.Status.AUDIO_ONLY_PREVIEW));
        assertTrue(UnavailableTracks.isCacheable(TrackSource.Status.SUBSCRIPTION_REQUIRED));
        assertTrue(UnavailableTracks.isCacheable(TrackSource.Status.REGION_BLOCKED));
        assertTrue(UnavailableTracks.isCacheable(TrackSource.Status.DRM_PROTECTED));
    }
}
