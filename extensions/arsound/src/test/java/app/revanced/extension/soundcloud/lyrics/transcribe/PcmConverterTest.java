package app.revanced.extension.soundcloud.lyrics.transcribe;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PcmConverterTest {
    @Test
    public void stereoShortsAreAveraged() {
        short[] stereo = {16384, 0, -32768, 32767};
        float[] mono = new float[2];
        PcmConverter.monoFromShorts(stereo, 2, 2, mono);
        // The sum of the channels over 32768 per channel: (16384 + 0) / 65536, (-32768 + 32767) / 65536.
        // The old tolerance of 1e-4 passed for 0.0 and for half the value as well.
        assertEquals(0.25f, mono[0], 1e-9f);
        assertEquals(-1f / 65536f, mono[1], 1e-9f);
    }

    @Test
    public void monoShortsAreScaledToOne() {
        float[] mono = new float[2];
        PcmConverter.monoFromShorts(new short[]{-32768, 16384}, 2, 1, mono);
        assertEquals(-1f, mono[0], 1e-6f);
        assertEquals(0.5f, mono[1], 1e-6f);
    }

    @Test
    public void floatChannelsAreAveraged() {
        float[] mono = new float[1];
        PcmConverter.monoFromFloats(new float[]{0.2f, 0.4f, 0.6f}, 1, 3, mono);
        assertEquals(0.4f, mono[0], 1e-6f);
    }
}
