package app.revanced.extension.soundcloud.lyrics;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;

public class LyricsTimingTest {
    @Test
    public void appliesPositiveAndNegativeGlobalOffsetAndClampsAtZero() {
        Lyrics base = new Lyrics(
                new String[]{"Line 1", "Line 2", "Line 3"},
                new long[]{1_000L, 4_500L, 9_000L},
                Lyrics.Source.LRCLIB);

        Lyrics later = LyricsTiming.apply(base, new LyricsTiming.Adjustment(1_200L, null));
        assertArrayEquals(new long[]{2_200L, 5_700L, 10_200L}, later.times);

        Lyrics earlier = LyricsTiming.apply(base, new LyricsTiming.Adjustment(-2_000L, null));
        assertArrayEquals(new long[]{0L, 2_500L, 7_000L}, earlier.times);

        assertSame(base, LyricsTiming.apply(base, LyricsTiming.Adjustment.NONE));
    }

    @Test
    public void ignoresCustomTimesWhenLineCountDoesNotMatch() {
        Lyrics base = new Lyrics(
                new String[]{"A", "B", "C"},
                new long[]{1_000L, 2_000L, 3_000L},
                Lyrics.Source.LRCLIB);
        LyricsTiming.Adjustment stale = new LyricsTiming.Adjustment(500L, new long[]{100L, 200L});
        Lyrics applied = LyricsTiming.apply(base, stale);
        assertArrayEquals(new long[]{1_500L, 2_500L, 3_500L}, applied.times);
    }

    @Test
    public void customTimesTurnPlainLyricsIntoTimedLyrics() {
        Lyrics plain = new Lyrics(new String[]{"First", "Second"}, null, Lyrics.Source.OVH);
        long[] spread = LyricsTiming.initialTimes(plain, 60_000L);
        assertEquals(2, spread.length);
        assertTrue(spread[1] > spread[0]);

        Lyrics timed = LyricsTiming.apply(plain, new LyricsTiming.Adjustment(0L, spread));
        assertTrue(timed.isTimed());
        assertArrayEquals(spread, timed.times);
    }

    @Test
    public void shiftLineRipplesFollowingAndPreservesMonotonicity() {
        long[] times = {1_000L, 3_000L, 6_000L, 9_000L};

        long[] rippled = LyricsTiming.shiftLine(times, 1, 1_500L, true);
        assertArrayEquals(new long[]{1_000L, 4_500L, 7_500L, 10_500L}, rippled);

        long[] single = LyricsTiming.shiftLine(times, 1, 4_000L, false);
        assertArrayEquals(new long[]{1_000L, 7_000L, 7_000L, 9_000L}, single);

        long[] snappedBack = LyricsTiming.setLineTime(times, 2, 500L, false);
        assertArrayEquals(new long[]{500L, 500L, 500L, 9_000L}, snappedBack);
    }

    @Test
    public void formatsOffsetAndTimestampsCleanly() {
        assertEquals("0.0 с", LyricsTiming.formatOffset(0L, "с"));
        assertEquals("+1.2 с", LyricsTiming.formatOffset(1_200L, "с"));
        assertEquals("−0.5 с", LyricsTiming.formatOffset(-500L, "с"));
        assertEquals("01:23.4", LyricsTiming.formatTime(83_450L));
        assertEquals("00:00.0", LyricsTiming.formatTime(-500L));
    }

    @Test
    public void writesReadsAndDeletesAdjustmentsAtomically() throws Exception {
        File folder = Files.createTempDirectory("arsound-lyrics-timing-test").toFile();
        try {
            String urn = "soundcloud:tracks:123456";
            assertTrue(LyricsTiming.read(folder, urn).isEmpty());

            LyricsTiming.Adjustment adj = new LyricsTiming.Adjustment(-700L, new long[]{500L, 3_200L});
            LyricsTiming.write(folder, urn, adj);
            LyricsTiming.Adjustment readBack = LyricsTiming.read(folder, urn);
            assertFalse(readBack.isEmpty());
            assertEquals(-700L, readBack.offsetMs);
            assertArrayEquals(new long[]{500L, 3_200L}, readBack.customTimes);

            assertTrue(LyricsTiming.delete(folder, urn));
            assertTrue(LyricsTiming.read(folder, urn).isEmpty());
            assertNull(LyricsTiming.read(folder, urn).customTimes);
        } finally {
            File[] files = folder.listFiles();
            if (files != null) for (File f : files) f.delete();
            folder.delete();
        }
    }
}
