package app.revanced.extension.soundcloud.recommendations;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TrackUrnTest {

    @Test
    public void acceptsRemoteSoundCloudTracksAndSounds() {
        assertTrue(TrackUrn.isTrack("soundcloud:tracks:123456"));
        assertTrue(TrackUrn.isTrack("soundcloud:sounds:123456"));
    }

    @Test
    public void rejectsLocalFileTracksRegardlessOfNamespace() {
        assertFalse(TrackUrn.isTrack("sc-local:tracks:local_L3RtcC9hLm1wMw"));
        assertFalse(TrackUrn.isTrack("soundcloud:tracks:local_L3RtcC9hLm1wMw"));
        assertFalse(TrackUrn.isTrack("soundcloud:playlists:900000000000001"));
        assertFalse(TrackUrn.isTrack(null));
    }
}
