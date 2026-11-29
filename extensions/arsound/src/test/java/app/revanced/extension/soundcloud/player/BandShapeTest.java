package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import app.revanced.extension.soundcloud.player.dsp.EffectParams;

/**
 * The bands of the extended equalizer (#116): the classic octaves it starts from, the stored form it writes and reads,
 * and the ranges it keeps every value in. Pure arithmetic: the sound itself is the desktop tests' business.
 */
public class BandShapeTest {
    private static final int BANDS = EffectParams.BANDS;

    @Test
    public void theClassicBandsAreTheGraphicOctavesOneOctaveWide() {
        BandShape classic = BandShape.classic();
        assertEquals(BANDS, classic.hz.length);
        assertArrayEquals(EffectParams.BAND_HZ, classic.hz, 0.001);
        for (double width : classic.width) assertEquals(1.0, width, 0.001);
        assertEquals(0, classic.shelfMb);
        assertTrue(classic.isClassic());
    }

    @Test
    public void storedBandsReadBackAsTheyWereSaved() {
        BandShape moved = BandShape.classic()
                .withBand(0, 40, 1.4)
                .withBand(9, 12_000, 0.6)
                .withShelf(90, -350);
        BandShape read = BandShape.parse(moved.formatBands(), moved.formatShelf(), BANDS);
        assertArrayEquals(moved.hz, read.hz, 0.01);
        assertArrayEquals(moved.width, read.width, 0.001);
        assertEquals(90, read.shelfHz, 0.001);
        assertEquals(-350, read.shelfMb);
        assertFalse(read.isClassic());
    }

    @Test
    public void adjacentMovedBandsSurviveSavingAboveAndBelowTheirClassicPositions() {
        BandShape up = BandShape.classic().withBand(8, 12_000, 1).withBand(7, 10_000, 1);
        BandShape down = BandShape.classic().withBand(0, 20, 1).withBand(1, 25, 1);
        for (BandShape shape : new BandShape[]{up, down}) {
            BandShape restored = BandShape.parse(shape.formatBands(), shape.formatShelf(), BANDS);
            assertArrayEquals(shape.hz, restored.hz, 0.01);
            BandShape again = BandShape.parse(restored.formatBands(), restored.formatShelf(), BANDS);
            assertArrayEquals(restored.hz, again.hz, 0.01);
        }
    }

    @Test
    public void disablingEqualizerBypassesItsBandsAndShelfButKeepsIndependentEffects() {
        short[] levels = new short[BANDS];
        levels[0] = 600;
        BandShape shape = BandShape.classic().withShelf(80, 900);
        EffectParams on = AudioEqualizer.currentParams(true, levels, shape, 0, 0, 0);
        assertEquals(9, on.shelfDb, 0.001);
        assertEquals(6, on.bandDb[0], 0.001);
        EffectParams off = AudioEqualizer.currentParams(false, levels, shape, 0, 0, 0);
        assertTrue(off.isNeutral());
        EffectParams versions = AudioEqualizer.currentParams(false, levels, shape, -3, 5, 2);
        assertEquals(0, versions.shelfDb, 0.001);
        assertEquals(-3, versions.preampDb, 0.001);
        assertEquals(5, versions.bassDb, 0.001);
        assertEquals(2, versions.reverb);
    }

    @Test
    public void aMissingSettingIsTheClassicShape() {
        assertTrue(BandShape.parse(null, null, BANDS).isClassic());
        assertTrue(BandShape.parse("", "", BANDS).isClassic());
        assertTrue(BandShape.parse("мусор", "тоже", BANDS).isClassic());
    }

    @Test
    public void aBrokenPairKeepsTheClassicBandInItsPlace() {
        BandShape shape = BandShape.parse("40:1;плохо;250:2", "", BANDS);
        assertEquals(40, shape.hz[0], 0.01);
        // The pair that could not be read leaves its band where the classic equalizer has it.
        assertEquals(EffectParams.BAND_HZ[1], shape.hz[1], 0.01);
        assertEquals(2, shape.width[2], 0.001);
        assertTrue("the order of the curve holds: " + shape.hz[0] + ", " + shape.hz[1] + ", " + shape.hz[2],
                shape.hz[0] < shape.hz[1] && shape.hz[1] < shape.hz[2]);
    }

    @Test
    public void everyValueIsKeptWithinItsRange() {
        BandShape low = BandShape.classic().withBand(0, 1, 0.01).withShelf(1, -5000);
        assertEquals(BandShape.MIN_HZ, low.hz[0], 0.001);
        assertEquals(BandShape.MIN_WIDTH, low.width[0], 0.001);
        assertEquals(BandShape.SHELF_MIN_HZ, low.shelfHz, 0.001);
        assertEquals(BandShape.SHELF_MIN_MB, low.shelfMb);

        BandShape high = BandShape.classic().withBand(9, 40_000, 9).withShelf(2000, 5000);
        assertEquals(BandShape.MAX_HZ, high.hz[9], 0.001);
        assertEquals(BandShape.MAX_WIDTH, high.width[9], 0.001);
        assertEquals(BandShape.SHELF_MAX_HZ, high.shelfHz, 0.001);
        assertEquals(BandShape.SHELF_MAX_MB, high.shelfMb);
    }

    @Test
    public void aBandCannotBeMovedPastItsNeighbour() {
        BandShape shape = BandShape.classic().withBand(1, 16_000, 1.0);
        // The third band keeps it under its own place: the order of the curve, lowest first, always holds.
        assertTrue("a band moved over its neighbour is kept below it: " + shape.hz[1],
                shape.hz[1] < EffectParams.BAND_HZ[2]);
        assertTrue(shape.hz[1] > EffectParams.BAND_HZ[0]);

        BandShape pushed = BandShape.classic().withBand(0, 15_000, 1.0);
        assertTrue("the first band stays under the second: " + pushed.hz[0],
                pushed.hz[0] < EffectParams.BAND_HZ[1]);
    }

    @Test
    public void widthsGoInTenthsOfAnOctave() {
        assertEquals(1.5, BandShape.classic().withBand(0, 60, 1.47).width[0], 0.0001);
        assertEquals(2.0, BandShape.classic().withBand(0, 60, 1.96).width[0], 0.0001);
    }

    @Test
    public void theStoredNumbersAreShortEnoughToRead() {
        BandShape shape = BandShape.classic().withBand(0, 40.123, 1.25).withShelf(63.5, 250);
        assertEquals("40.12:1.3", shape.formatBands().split(";")[0]);
        assertEquals("63.5:250", shape.formatShelf());
        BandShape read = BandShape.parse(shape.formatBands(), shape.formatShelf(), BANDS);
        assertEquals(40.12, read.hz[0], 0.001);
        assertEquals(63.5, read.shelfHz, 0.001);
    }

    @Test
    public void aShelfAtTheDefaultCornerWithNoGainIsTheClassicShape() {
        assertTrue(BandShape.classic().withShelf(EffectParams.BASS_CORNER_HZ, 0).isClassic());
        assertFalse(BandShape.classic().withShelf(EffectParams.BASS_CORNER_HZ, 100).isClassic());
        assertFalse(BandShape.classic().withShelf(200, 0).isClassic());
    }

    @Test
    public void theFrequenciesOfTheCurveAreWholeHertz() {
        int[] hz = BandShape.classic().withBand(0, 20.4, 1.0).centerFrequenciesHz();
        assertEquals(BANDS, hz.length);
        assertEquals(20, hz[0]);
        assertEquals((int) Math.round(EffectParams.BAND_HZ[9]), hz[9]);
    }
}
