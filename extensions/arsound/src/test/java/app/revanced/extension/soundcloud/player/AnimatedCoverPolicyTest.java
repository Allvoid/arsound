package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AnimatedCoverPolicyTest {

    @Test
    public void clockUrnOverridesStalePageCurrentFlag() {
        // SoundCloud's PlayerTrackState flag can be false on initial bind while LyricsClock already knows the track.
        assertTrue(AnimatedCoverPolicy.isCurrentTrack(
                "sc-local:tracks:local_abc", "song.mp3", false,
                "sc-local:tracks:local_abc", "song.mp3"));
        // Even across namespace variants (sc-local vs soundcloud), matching decoded audio name marks current.
        assertTrue(AnimatedCoverPolicy.isCurrentTrack(
                "soundcloud:tracks:local_abc", "song.mp3", false,
                "sc-local:tracks:local_abc", "song.mp3"));
        // Clock on a different online track overrides a stale true page flag.
        assertFalse(AnimatedCoverPolicy.isCurrentTrack(
                "sc-local:tracks:local_abc", "song.mp3", true,
                "soundcloud:tracks:999", null));
        // Before the clock reports anything, fall back to the page's flag.
        assertTrue(AnimatedCoverPolicy.isCurrentTrack(
                "sc-local:tracks:local_abc", "song.mp3", true,
                null, null));
        assertFalse(AnimatedCoverPolicy.isCurrentTrack(
                "sc-local:tracks:local_abc", "song.mp3", false,
                null, null));
    }

    @Test
    public void effectiveExpandUsesLastKnownSlideOrGuessedFallback() {
        assertEquals(1f, AnimatedCoverPolicy.effectiveExpand(true, 1f, 0f), 0.0001f);
        assertEquals(0f, AnimatedCoverPolicy.effectiveExpand(true, 0f, 1f), 0.0001f);
        assertEquals(1f, AnimatedCoverPolicy.effectiveExpand(false, 0f, 1f), 0.0001f);
    }

    @Test
    public void mayPlayChecksAllPlaybackGates() {
        assertTrue(AnimatedCoverPolicy.mayPlay(true, false, true, true, true, true, true, 1f, false));
        assertFalse(AnimatedCoverPolicy.mayPlay(true, false, true, true, true, true, true, 0.25f, false));
        assertFalse(AnimatedCoverPolicy.mayPlay(true, false, true, false, true, true, true, 1f, false));
        assertFalse(AnimatedCoverPolicy.mayPlay(true, false, true, true, true, true, true, 1f, true));
        assertFalse(AnimatedCoverPolicy.mayPlay(true, true, true, true, true, true, true, 1f, false));
    }

    @Test
    public void scalingCapsShortAndLongSidesWithoutUpscaling() {
        assertNull(AnimatedCoverPolicy.scaledSizeByShortSide(480, 640, 720));
        assertArrayEquals(new int[]{720, 1280}, AnimatedCoverPolicy.scaledSizeByShortSide(1080, 1920, 720));
        assertNull(AnimatedCoverPolicy.scaledSizeByLongSide(32, 24, 48));
        assertArrayEquals(new int[]{48, 24}, AnimatedCoverPolicy.scaledSizeByLongSide(400, 200, 48));
    }
}
