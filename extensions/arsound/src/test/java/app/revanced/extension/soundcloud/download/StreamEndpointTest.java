package app.revanced.extension.soundcloud.download;

import org.junit.Test;
import static org.junit.Assert.*;

public class StreamEndpointTest {
    @Test
    public void tokenIsEncodedAndExistingQueryIsKept() {
        assertEquals("https://api-v2.soundcloud.com/media/1?track_authorization=a%2Bb%2F%3D",
                StreamEndpoint.authorized("https://api-v2.soundcloud.com/media/1", "a+b/="));
        assertEquals("https://api-v2.soundcloud.com/media/1?client_id=x&track_authorization=a+b#part",
                StreamEndpoint.authorized("https://api-v2.soundcloud.com/media/1?client_id=x#part", "a b"));
    }

    @Test
    public void webResolverDoesNotAppendTheTokenTwice() {
        String once = StreamEndpoint.authorized("https://api-v2.soundcloud.com/media/1", "token");
        assertEquals(once, StreamEndpoint.authorized(once, "token"));
    }

    @Test
    public void missingTokenDoesNotSignTheRequestWithLiteralNull() {
        String url = "https://api-v2.soundcloud.com/media/1";
        assertEquals(url, StreamEndpoint.authorized(url, null));
        assertEquals(url, StreamEndpoint.authorized(url, ""));
        assertEquals(url, StreamEndpoint.authorized(url, "null"));
        assertNull(StreamEndpoint.authorized(null, "token"));
    }

    @Test
    public void actualTrackResolverSendsAuthorizationToTheTranscodingEndpoint() throws Exception {
        org.json.JSONObject track = new org.json.JSONObject("{\"track_authorization\":\"a+b/=\","
                + "\"policy\":\"ALLOW\",\"media\":{\"transcodings\":[{\"url\":\"https://api-v2.soundcloud.com/media/1\","
                + "\"format\":{\"protocol\":\"progressive\",\"mime_type\":\"audio/mpeg\"}}]}}");
        TrackSource source = DownloadTrackPatch.sourceOfTrack("1", track, endpoint -> {
            assertEquals("https://api-v2.soundcloud.com/media/1?track_authorization=a%2Bb%2F%3D", endpoint);
            return "https://cdn.example/song.mp3";
        });
        assertEquals(TrackSource.Status.READY, source.status);
        assertEquals("https://cdn.example/song.mp3", source.url);
    }
}
