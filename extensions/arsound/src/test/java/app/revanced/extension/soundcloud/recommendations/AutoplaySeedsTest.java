package app.revanced.extension.soundcloud.recommendations;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

public final class AutoplaySeedsTest {
    private static final Predicate<Object> NONE_DISLIKED = urn -> false;

    @Test
    public void theNearestPlayedTracksAreTriedFirst() {
        List<String> urns = Arrays.asList(
                "soundcloud:tracks:1", "soundcloud:tracks:2", "soundcloud:tracks:3", "soundcloud:tracks:4");
        assertEquals(
                Arrays.asList("soundcloud:tracks:4", "soundcloud:tracks:3", "soundcloud:tracks:2", "soundcloud:tracks:1"),
                AutoplayQueue.alternativeSeeds(urns, "soundcloud:tracks:0", NONE_DISLIKED));
    }

    @Test
    public void theOriginalSeedRepeatsAndDislikesAreLeftOut() {
        List<String> urns = Arrays.asList(
                "soundcloud:tracks:1", "soundcloud:tracks:2", "soundcloud:tracks:2", "soundcloud:tracks:3");
        assertEquals(
                Collections.singletonList("soundcloud:tracks:3"),
                AutoplayQueue.alternativeSeeds(urns, "soundcloud:tracks:1", "soundcloud:tracks:2"::equals));
    }

    @Test
    public void atMostFourSeedsAreTried() {
        List<String> urns = Arrays.asList(
                "soundcloud:tracks:1", "soundcloud:tracks:2", "soundcloud:tracks:3",
                "soundcloud:tracks:4", "soundcloud:tracks:5", "soundcloud:tracks:6");
        assertEquals(
                Arrays.asList("soundcloud:tracks:6", "soundcloud:tracks:5", "soundcloud:tracks:4", "soundcloud:tracks:3"),
                AutoplayQueue.alternativeSeeds(urns, "soundcloud:tracks:0", NONE_DISLIKED));
    }

    @Test
    public void onlySoundCloudTracksAreSeeds() {
        // Ads, local files and nulls are no seeds; "sounds" is the same track under another name.
        List<Object> urns = Arrays.asList(
                "soundcloud:ads:1", null, "arsound:local:abc", "soundcloud:sounds:7");
        assertEquals(
                Collections.singletonList("soundcloud:sounds:7"),
                AutoplayQueue.alternativeSeeds(urns, "soundcloud:tracks:0", NONE_DISLIKED));
    }

    @Test
    public void anEmptyQueueHasNoSeeds() {
        assertEquals(Collections.emptyList(),
                AutoplayQueue.alternativeSeeds(Collections.emptyList(), "soundcloud:tracks:0", NONE_DISLIKED));
    }
}
