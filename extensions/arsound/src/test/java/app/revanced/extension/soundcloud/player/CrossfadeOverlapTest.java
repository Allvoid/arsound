package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.exoplayer.ExoPlayer;
import com.soundcloud.android.exoplayer.BaseExoPlayer;

import java.lang.reflect.Field;

import org.junit.Test;

public class CrossfadeOverlapTest {
    private static final long FADE = 6_000;
    private static final long FADE_STARTS = 1_000;

    @Test
    public void theSecondPlayerStartsALittleBeforeTheFade() {
        // The lead is 250 ms: the player is started early enough to be heard from the fade's start.
        assertEquals(FADE_STARTS - 250, CrossfadeOverlap.startAt(FADE_STARTS));
    }

    @Test
    public void theGaplessChangeStartsJustBeforeTheEndNotEarlier() {
        // No fade: the sound is not faded in, so the lead is only what a started player needs to make its first sound.
        assertEquals(FADE_STARTS - 80, CrossfadeOverlap.startAt(FADE_STARTS, 0));
        assertEquals(FADE_STARTS - 250, CrossfadeOverlap.startAt(FADE_STARTS, FADE));
    }

    @Test
    public void withoutAFadeTheSecondPlayerIsAudibleFromItsStart() {
        assertEquals(1f, CrossfadeOverlap.fadeInLevel(FADE_STARTS - 80, FADE_STARTS, 0), 0f);
        assertEquals(1f, CrossfadeOverlap.fadeInLevel(FADE_STARTS + 1, FADE_STARTS, 0), 0f);
    }

    @Test
    public void theFadeInIsSilentBeforeItStartsAndFullAtItsEnd() {
        assertEquals(0f, CrossfadeOverlap.fadeInLevel(FADE_STARTS - 1, FADE_STARTS, FADE), 0f);
        assertEquals(0f, CrossfadeOverlap.fadeInLevel(FADE_STARTS, FADE_STARTS, FADE), 0f);
        assertEquals((float) Math.sin(Math.PI / 4), CrossfadeOverlap.fadeInLevel(FADE_STARTS + FADE / 2, FADE_STARTS, FADE), 1e-6f);
        assertEquals(1f, CrossfadeOverlap.fadeInLevel(FADE_STARTS + FADE, FADE_STARTS, FADE), 0f);
        assertEquals(1f, CrossfadeOverlap.fadeInLevel(FADE_STARTS + 2 * FADE, FADE_STARTS, FADE), 0f);
    }

    @Test
    public void aFadeWithoutLengthDoesNotDivideByZero() {
        assertEquals(1f, CrossfadeOverlap.fadeInLevel(5_000, 4_000, 0), 0f);
    }

    @Test
    public void theHandoffFadesOutUnderSoundCloudWithTheEqualPowerCurve() {
        assertEquals(1f, CrossfadeOverlap.handoffLevel(500, 500), 0f);
        // Half way: cos(pi/4), the same curve the fade-in uses, so the two add up to a constant loudness.
        assertEquals((float) Math.cos(Math.PI / 4), CrossfadeOverlap.handoffLevel(530, 500), 1e-6f);
        assertEquals(0f, CrossfadeOverlap.handoffLevel(560, 500), 1e-6f);
        assertEquals(0f, CrossfadeOverlap.handoffLevel(9_000, 500), 1e-6f);
        // Never rising.
        float previous = 2f;
        for (long now = 500; now <= 570; now += 10) {
            float level = CrossfadeOverlap.handoffLevel(now, 500);
            assertTrue(level <= previous);
            previous = level;
        }
    }

    @Test
    public void handoffStartPositionAddsLeadScaledBySpeed() {
        assertEquals(5_943, CrossfadeOverlap.handoffStartPosition(5_763, 180, 1f));
        assertEquals(5_916, CrossfadeOverlap.handoffStartPosition(5_763, 180, 0.85f));
        assertEquals(6_015, CrossfadeOverlap.handoffStartPosition(5_763, 180, 1.4f));
    }

    @Test
    public void adaptiveHandoffLeadConvergesAndClamps() {
        // ExoPlayer came in 90 ms behind the overlap player (Bluetooth warmup): measured lead 180 + 90 = 270 -> 210 ms.
        assertEquals(210, CrossfadeOverlap.nextHandoffLead(180, 180, 6_500, 6_410, 1f));
        // ExoPlayer came in 60 ms ahead: measured lead 180 - 60 = 120 -> 160 ms.
        assertEquals(160, CrossfadeOverlap.nextHandoffLead(180, 180, 6_500, 6_560, 1f));
        // Clamped at bounds [60, 400].
        assertEquals((180 * 2 + 400) / 3, CrossfadeOverlap.nextHandoffLead(180, 180, 6_500, 6_000, 1f));
        assertEquals((180 * 2 + 60) / 3, CrossfadeOverlap.nextHandoffLead(180, 180, 6_500, 6_700, 1f));
        // Outlier (e.g. an immediate user seek > 600 ms): ignored.
        assertEquals(180, CrossfadeOverlap.nextHandoffLead(180, 180, 6_500, 15_000, 1f));
        // Zero lag keeps the current lead.
        assertEquals(200, CrossfadeOverlap.nextHandoffLead(200, 200, 6_500, 6_500, 1f));
    }

    @Test
    public void theSecondPlayerPlaysAtTheSpeedSoundCloudWouldGiveTheTrack() {
        // The common choice slows a track, unless its title says it is retimed already.
        assertTrue(CrossfadeOverlap.playsSlowed(null, VersionSpeed.SLOWED, false));
        assertFalse(CrossfadeOverlap.playsSlowed(null, VersionSpeed.SLOWED, true));
        assertFalse(CrossfadeOverlap.playsSlowed(null, VersionSpeed.NORMAL, false));
        // The track's own speed holds whatever its title says and whatever is chosen for the rest.
        assertTrue(CrossfadeOverlap.playsSlowed(VersionSpeed.SPEED_UP, VersionSpeed.NORMAL, true));
        assertFalse(CrossfadeOverlap.playsSlowed(VersionSpeed.NORMAL, VersionSpeed.SLOWED, false));
    }

    @Test
    public void aSilenceWithAFadeIsAPauseOnlyWhenNotAtTrackEnd() {
        // Still receiving reports: not paused.
        assertFalse(CrossfadeOverlap.isPaused(6_000, 11_000, 10_000, 15_000));
        // Paused mid-fade with 5 s left: detected as pause.
        assertTrue(CrossfadeOverlap.isPaused(6_000, 11_501, 10_000, 15_000));
        // Track reached its end (200 ms left at last report) and SoundCloud is handing off: must NOT kill overlap!
        assertFalse(CrossfadeOverlap.isPaused(6_000, 11_501, 10_000, 10_200));
    }

    @Test
    public void withoutAFadeOnlyASilenceFarFromTheEndIsAPause() {
        // The track played out: the last report was 300 ms before its end.
        assertFalse(CrossfadeOverlap.isPaused(0, 12_000, 10_000, 10_300));
        // Paused with 5 s left.
        assertTrue(CrossfadeOverlap.isPaused(0, 12_000, 10_000, 15_000));
        // Reports are still coming.
        assertFalse(CrossfadeOverlap.isPaused(0, 10_500, 10_000, 15_000));
    }

    @Test
    public void theSecondPlayerIsPreparedEarlierToOpenAStream() {
        // The fade, the 250 ms lead, a second of slack and six seconds for a stream to open.
        assertEquals(6_000 + 250 + 1_000 + 6_000, CrossfadeOverlap.startWindow(6_000));
        assertEquals(0 + 250 + 1_000 + 6_000, CrossfadeOverlap.startWindow(0));
    }

    @Test
    public void aStreamedNextTrackDoesNotOverlap() {
        // SoundCloud starts a streamed track from 0, so the second player's head start would sound twice.
        assertFalse(CrossfadeOverlap.canHandOver(null));
        assertFalse(CrossfadeOverlap.canHandOver(""));
        assertTrue(CrossfadeOverlap.canHandOver("/storage/emulated/0/Music/a.mp3"));
        assertTrue(CrossfadeOverlap.canHandOver("content://media/external/audio/media/5"));
    }

    private static Object get(String name) throws Exception {
        Field field = CrossfadeOverlap.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static void set(String name, Object value) throws Exception {
        Field field = CrossfadeOverlap.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    private static Object fakePlayer() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field the = unsafeClass.getDeclaredField("theUnsafe");
        the.setAccessible(true);
        Object unsafe = the.get(null);
        return unsafeClass.getMethod("allocateInstance", Class.class).invoke(unsafe, android.media.MediaPlayer.class);
    }

    @Test
    public void aStopAfterAPauseLetsTheTrackStartTheOverlapAgain() throws Exception {
        set("player", fakePlayer());
        set("starting", true);
        long before = (Long) get("attempt");
        // The overlap stopped because the track was paused: the start must not stay marked as pending, or no later
        // report would ever start the overlap for this track.
        assertTrue(CrossfadeOverlap.detach(true) != null);
        assertFalse((Boolean) get("starting"));
        assertTrue((Long) get("attempt") > before);
        assertTrue(get("player") == null);
    }

    @Test
    public void aStopAfterTheHandoffLeavesTheNextTracksStartAlone() throws Exception {
        set("player", fakePlayer());
        set("starting", true);
        long before = (Long) get("attempt");
        CrossfadeOverlap.detach(false);
        assertTrue((Boolean) get("starting"));
        assertEquals(before, (long) (Long) get("attempt"));
        set("starting", false);
    }

    @Test
    public void withTheEqualizerOnOrAPreampTheSecondPlayerIsNotUsed() {
        // It is outside the player's sound chain: it would come in at another level, without the curve.
        assertTrue(CrossfadeOverlap.outsideChain(true, 0));
        assertTrue(CrossfadeOverlap.outsideChain(false, -2000));
        assertTrue(CrossfadeOverlap.outsideChain(false, 500));
        assertTrue(CrossfadeOverlap.outsideChain(false, 0, true));
        assertFalse(CrossfadeOverlap.outsideChain(false, 0));
        assertFalse(CrossfadeOverlap.outsideChain(false, 0, false));
    }

    @Test
    public void theTimeLeftIsWallTimeNotMediaTime() {
        // At 140 % speed 10 s of the track pass in about 7.1 s.
        assertEquals(7_143, CrossfadeOverlap.wallLeft(10_000, 1.4f));
        assertEquals(11_765, CrossfadeOverlap.wallLeft(10_000, 0.85f));
        assertEquals(10_000, CrossfadeOverlap.wallLeft(10_000, 1f));
        assertEquals(10_000, CrossfadeOverlap.wallLeft(10_000, 0f));
    }

    @Test
    public void aSpeedChosenInTheMiddleOfATrackMovesTheEndAndTheFadeWithIt() {
        long now = 100_000;
        long left = 20_000;
        long fade = 6_000;
        // Normal speed: the end is 20 s away and the fade begins 14 s from now.
        long end = CrossfadeOverlap.endAtFor(now, left, 1f);
        assertEquals(now + 20_000, end);
        assertEquals(now + 14_000, CrossfadeOverlap.fadeStartFor(end, fade, 1f));
        // Slowed 85 % chosen: the same 20 s of the track take 23.5 s; the fade begins when 6 s OF THE TRACK are left (Crossfade fades by
        // position), 14 s of the track = 16.5 s from now, not 2.5 s too early.
        long slowedEnd = CrossfadeOverlap.endAtFor(now, left, 0.85f);
        assertEquals(now + 23_529, slowedEnd);
        assertEquals(now + 16_470, CrossfadeOverlap.fadeStartFor(slowedEnd, fade, 0.85f));
        // Sped up to 140 %: it is over sooner.
        assertEquals(now + 14_286, CrossfadeOverlap.endAtFor(now, left, 1.4f));
    }

    @Test
    public void theSecondPlayerWaitsAgainWhenTheFadeMovedWhileItWaited() {
        // The start moved 100 ms later (a speed chosen meanwhile): it is posted again for that time.
        assertEquals(100, CrossfadeOverlap.rewait(1_000, 900));
        // Within 40 ms of the time, or past it: it starts.
        assertEquals(0, CrossfadeOverlap.rewait(1_000, 960));
        assertEquals(0, CrossfadeOverlap.rewait(1_000, 2_000));
    }

    @Test
    public void onlyTracksAndImportedFilesHaveASpeedOfTheirOwn() {
        assertTrue(CrossfadeOverlap.hasSpeed("soundcloud:tracks:42", false));
        // An imported file: no ":tracks:" in its urn, a file of the phone.
        assertTrue(CrossfadeOverlap.hasSpeed("arsound:local:abc", true));
        // An ad, or nothing: the normal speed.
        assertFalse(CrossfadeOverlap.hasSpeed("soundcloud:ads:7", false));
        assertFalse(CrossfadeOverlap.hasSpeed(null, true));
    }

    @Test
    public void aFileNamedSlowedIsLeftAtItsOwnSpeedLikeThePlayerDoes() {
        // The file name of an imported file says it is retimed: with Slowed chosen the player stays at 1.0, so does the overlap.
        assertTrue(SlowedPlayback.isRetimed("x (slowed).mp3"));
        assertFalse(CrossfadeOverlap.playsSlowed(null, VersionSpeed.SLOWED, SlowedPlayback.isRetimed("x (slowed).mp3")));
    }
    @Test
    public void theFadeOutOfASlowedTrackTakesLongerOnTheWallClockAndTheFadeInMatchesIt() {
        // Crossfade fades the first track by its position: at 85 % speed a 6 s fade lasts about 7.06 s of real time. The second
        // player's fade-in starts as early and lasts as long, so the two meet without a dip (review r15).
        long end = 100_000;
        assertEquals(end - FADE, CrossfadeOverlap.fadeStartFor(end, FADE, 1f));
        assertEquals(end - 7_059, CrossfadeOverlap.fadeStartFor(end, FADE, 0.85f));
        assertEquals(end - 4_286, CrossfadeOverlap.fadeStartFor(end, FADE, 1.4f));
        long start = CrossfadeOverlap.fadeStartFor(end, FADE, 0.85f);
        long wallFade = CrossfadeOverlap.wallLeft(FADE, 0.85f);
        // Half way through the fade on the wall clock the second player is at sin(pi/4), matching Crossfade's equal-power curve.
        assertEquals((float) Math.sin(Math.PI / 4), CrossfadeOverlap.fadeInLevel(start + wallFade / 2, start, wallFade), 1e-3f);
        assertEquals(1f, CrossfadeOverlap.fadeInLevel(end, start, wallFade), 0f);
        // The gapless change has no fade at any speed.
        assertEquals(end, CrossfadeOverlap.fadeStartFor(end, 0, 0.85f));
    }

    @Test
    public void theJitterOfReportsDoesNotPushAFadedStartAgainAndAgain() {
        // With a fade a start up to 150 ms early is still under the 250 ms silent lead; the gapless start keeps 40 ms.
        long slack = CrossfadeOverlap.FADE_REWAIT_SLACK_MS;
        assertTrue(slack < 250);
        assertEquals(0, CrossfadeOverlap.rewait(1_000, 900, slack));
        assertEquals(0, CrossfadeOverlap.rewait(1_000, 850, slack));
        assertEquals(200, CrossfadeOverlap.rewait(1_000, 800, slack));
        assertEquals(100, CrossfadeOverlap.rewait(1_000, 900));
    }

    @Test
    public void pollingBothPlayerTypesReadsTheirLivePositionsWithoutCallingTheFactory() {
        BaseExoPlayer progressive = new BaseExoPlayer() {
            public ExoPlayer k() {
                creations++;
                return () -> position;
            }
        };
        BaseExoPlayer hls = new BaseExoPlayer() {
            public ExoPlayer k() {
                creations++;
                return () -> position;
            }
        };
        progressive.m();
        hls.m();
        for (int i = 0; i < 80; i++) {
            progressive.position = i * 25L;
            hls.position = 1000 + i * 25L;
            assertEquals(progressive.position, CrossfadeOverlap.exoPosition(progressive));
            assertEquals(hls.position, CrossfadeOverlap.exoPosition(hls));
        }
        assertEquals(1, progressive.creations);
        assertEquals(1, hls.creations);
    }
}
