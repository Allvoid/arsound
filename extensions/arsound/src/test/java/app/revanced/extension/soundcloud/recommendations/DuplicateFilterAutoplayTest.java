package app.revanced.extension.soundcloud.recommendations;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class DuplicateFilterAutoplayTest {

    @Test
    public void keepsUnplayedTracksNormally() {
        List<String> incoming = Arrays.asList("soundcloud:tracks:1", "soundcloud:tracks:2", "soundcloud:tracks:3");
        List<String> staying = Arrays.asList("soundcloud:tracks:1", "soundcloud:tracks:2");

        List<Object> result = DuplicateFilter.filterAutoplayTracks(
                incoming, "soundcloud:tracks:0", staying, "soundcloud:tracks:2",
                false, false, urn -> false, urn -> null, urn -> urn, track -> null);

        assertEquals(Collections.singletonList("soundcloud:tracks:3"), result);
    }

    @Test
    public void rejectsTwoTrackLoopWhenBothWereAlreadyPlayed() {
        List<String> incoming = Arrays.asList("soundcloud:sounds:1", "soundcloud:tracks:1", "soundcloud:tracks:2");
        List<String> staying = Arrays.asList("soundcloud:tracks:1", "soundcloud:tracks:2");

        List<Object> result = DuplicateFilter.filterAutoplayTracks(
                incoming, "soundcloud:tracks:0", staying, "soundcloud:tracks:2",
                false, false, urn -> false, urn -> null, urn -> urn, track -> null);

        assertEquals(Collections.emptyList(), result);
    }

    @Test
    public void keepsFirstEntryPerUrnWithDuplicateSettingOff() {
        List<String> incoming = Arrays.asList("soundcloud:tracks:1", "soundcloud:sounds:1", "soundcloud:tracks:1",
                "soundcloud:tracks:2", "soundcloud:tracks:3", "soundcloud:tracks:4");

        List<Object> result = DuplicateFilter.filterAutoplayTracks(
                incoming, "soundcloud:tracks:2", Collections.emptyList(), "soundcloud:tracks:3",
                false, false, urn -> false, urn -> null, urn -> urn, track -> null);

        assertEquals(Arrays.asList("soundcloud:tracks:1", "soundcloud:tracks:4"), result);
    }

    @Test
    public void excludesDislikedTracksAndReuploads() {
        List<String> incoming = Arrays.asList("soundcloud:tracks:1", "soundcloud:tracks:2", "soundcloud:tracks:3", "soundcloud:tracks:4");
        Map<String, SongRef> songs = new HashMap<>();
        songs.put("soundcloud:tracks:1", new SongRef("Track A", 180_000L));
        songs.put("soundcloud:tracks:2", new SongRef("Track A", 180_000L)); // duplicate of 1
        songs.put("soundcloud:tracks:3", new SongRef("Track B", 200_000L)); // disliked
        songs.put("soundcloud:tracks:4", new SongRef("Track C", 150_000L)); // playing

        List<Object> result = DuplicateFilter.filterAutoplayTracks(
                incoming, "soundcloud:tracks:0", Collections.emptyList(), "soundcloud:tracks:4",
                true, false, "soundcloud:tracks:3"::equals, songs::get, urn -> urn,
                track -> {
                    SongRef ref = songs.get(String.valueOf(track));
                    return ref == null ? null : ref.fingerprint(false);
                });

        assertEquals(Collections.singletonList("soundcloud:tracks:1"), result);
    }
}
