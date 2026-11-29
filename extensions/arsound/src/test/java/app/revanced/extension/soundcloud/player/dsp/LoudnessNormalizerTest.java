package app.revanced.extension.soundcloud.player.dsp;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.Test;

public class LoudnessNormalizerTest {
    private static final int RATE = 44100;

    private static double feedSine(LoudnessNormalizer norm, double hz, double amp, double seconds, boolean enabled) {
        int frames = (int) Math.round(seconds * RATE);
        double[] frame = new double[2];
        double sumSq = 0;
        int measureFrom = frames / 2;
        for (int i = 0; i < frames; i++) {
            double s = amp * Math.sin(2.0 * Math.PI * hz * i / RATE);
            frame[0] = s;
            frame[1] = s;
            double g = norm.nextGain(frame, enabled);
            if (i >= measureFrom) {
                double y = s * g;
                sumSq += y * y;
            }
        }
        return Math.sqrt(sumSq / Math.max(1, frames - measureFrom));
    }

    @Test
    public void quietTrackIsLiftedAndLoudTrackIsTamed() {
        LoudnessNormalizer quietNorm = new LoudnessNormalizer();
        quietNorm.configure(RATE, 2);
        double quietOutRms = feedSine(quietNorm, 1000.0, 0.06, 4.0, true);
        assertTrue("Quiet track should be lifted (gain=" + quietNorm.currentGainDb() + " dB)",
                quietNorm.currentGainDb() > 3.0);

        LoudnessNormalizer loudNorm = new LoudnessNormalizer();
        loudNorm.configure(RATE, 2);
        double loudOutRms = feedSine(loudNorm, 1000.0, 0.70, 4.0, true);
        assertTrue("Loud track should be attenuated (gain=" + loudNorm.currentGainDb() + " dB)",
                loudNorm.currentGainDb() < -3.0);

        // Input ratio was 0.70 / 0.06 = 11.7x (~21.3 dB); output ratio should be much closer (~3-6 dB).
        double outRatioDb = 20.0 * Math.log10(loudOutRms / quietOutRms);
        assertTrue("Output loudness difference should be strongly reduced, was " + outRatioDb + " dB",
                outRatioDb < 7.0 && outRatioDb > 0.5);
    }

    @Test
    public void preservesIntraTrackDynamicsBetweenVerseAndChorus() {
        LoudnessNormalizer norm = new LoudnessNormalizer();
        norm.configure(RATE, 2);
        // 3 seconds of verse (-20 dBFS) to establish steady state
        double verseOut = feedSine(norm, 1000.0, 0.14, 3.5, true);
        // 4 seconds of loud chorus (+8 dB louder than verse)
        double chorusOut = feedSine(norm, 1000.0, 0.35, 4.0, true);
        double contrastDb = 20.0 * Math.log10(chorusOut / verseOut);
        // Input contrast is ~8 dB; chorus must remain clearly louder than verse (> 5 dB contrast preserved).
        assertTrue("Chorus must stay significantly louder than verse, contrast was " + contrastDb + " dB",
                contrastDb > 5.0);
    }

    @Test
    public void silenceDoesNotPumpGainUp() {
        LoudnessNormalizer norm = new LoudnessNormalizer();
        norm.configure(RATE, 2);
        feedSine(norm, 1000.0, 0.25, 3.0, true);
        double gainBeforeSilence = norm.currentGainDb();
        // 3 seconds of near-silence (-70 dBFS)
        feedSine(norm, 1000.0, 0.0003, 3.0, true);
        double gainAfterSilence = norm.currentGainDb();
        assertTrue("Silence must not pump gain up: before=" + gainBeforeSilence + ", after=" + gainAfterSilence,
                Math.abs(gainAfterSilence - gainBeforeSilence) < 0.5);
    }

    @Test
    public void disablingGlidesBackToUnityAndSettlesToBypass() {
        SoftEffects effects = new SoftEffects();
        effects.configure(RATE, 2, SoftEffects.ENCODING_PCM_FLOAT);
        effects.setParams(new EffectParams(new float[EffectParams.BANDS], 0f, 0f, 0,
                null, null, EffectParams.BASS_CORNER_HZ, 0f, true));

        // Feed 2 seconds of loud audio so normalizer applies attenuation
        int frames = RATE * 2;
        ByteBuffer in = ByteBuffer.allocate(frames * 8).order(ByteOrder.nativeOrder());
        ByteBuffer out = ByteBuffer.allocate(frames * 8).order(ByteOrder.nativeOrder());
        for (int i = 0; i < frames; i++) {
            float s = (float) (0.7 * Math.sin(2.0 * Math.PI * 1000.0 * i / RATE));
            in.putFloat(s).putFloat(s);
        }
        in.flip();
        assertTrue(effects.process(in, out));

        // Now turn off loudness normalization and feed 1 second of audio: it should glide back and then bypass.
        effects.setParams(EffectParams.NONE);
        int blockFrames = 441;
        boolean bypassed = false;
        for (int b = 0; b < 120; b++) {
            ByteBuffer bin = ByteBuffer.allocate(blockFrames * 8).order(ByteOrder.nativeOrder());
            ByteBuffer bout = ByteBuffer.allocate(blockFrames * 8).order(ByteOrder.nativeOrder());
            for (int i = 0; i < blockFrames; i++) {
                float s = (float) (0.2 * Math.sin(2.0 * Math.PI * 1000.0 * (b * blockFrames + i) / RATE));
                bin.putFloat(s).putFloat(s);
            }
            bin.flip();
            if (!effects.process(bin, bout)) {
                bypassed = true;
                break;
            }
        }
        assertTrue("SoftEffects should return to plain bypass once loudness normalization settles off", bypassed);
        assertFalse(EffectParams.NONE.loudnessNormalization);
    }
}
