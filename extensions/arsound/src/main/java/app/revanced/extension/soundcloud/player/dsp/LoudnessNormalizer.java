package app.revanced.extension.soundcloud.player.dsp;

import java.util.Arrays;

/**
 * Smooth, dynamics-preserving loudness normalizer (ITU-R BS.1770 K-weighted slow leveler).
 * <p>
 * Brings quiet and loud tracks closer to a comfortable reference loudness ({@link #TARGET_LUFS}) while preserving
 * intra-track dynamics: a loud chorus or drop stays louder than a quiet verse, and silence or fade-outs never pump.
 * The K-weighting runs only in the sidechain measurement path, so the audio frequency response is completely untouched.
 */
public final class LoudnessNormalizer {
    /** Reference perceived loudness (LUFS), matching standard streaming normalization. */
    public static final double TARGET_LUFS = -14.0;
    /**
     * Partial correction factor: averages track loudness smoothly without forcing naturally gentle genres to sound
     * identical to heavily compressed ones.
     */
    private static final double STRENGTH = 0.85;
    /** Safe gain bounds in decibels; the peak limiter in {@link SoftEffects} prevents any clipping. */
    private static final double MIN_GAIN_DB = -12.0;
    private static final double MAX_GAIN_DB = 9.0;
    /** Absolute silence gate (LUFS): below this, loudness is not updated so silence and tails never pump. */
    private static final double ABSOLUTE_GATE_LUFS = -50.0;
    /** Relative gate below the track's established loudness (LU): quiet passages do not pull the gain up. */
    private static final double RELATIVE_GATE_LU = -10.0;
    /** Momentary loudness window (400 ms, standard EBU R128 momentary block). */
    private static final double MOMENTARY_TAU_S = 0.400;
    /** Faster initial convergence at the start of a new track (seconds of active audio). */
    private static final double ACQUIRE_SECONDS = 2.0;
    private static final double ACQUIRE_TAU_S = 0.75;
    /** Very slow steady-state tracking so loud choruses and quiet verses keep their contrast. */
    private static final double STEADY_RISE_TAU_S = 12.0;
    private static final double STEADY_FALL_TAU_S = 22.0;
    /** Maximum gain slewing rates in dB/second. */
    private static final double ACQUIRE_SLEW_DB_S = 6.0;
    private static final double STEADY_DOWN_SLEW_DB_S = 1.5;
    private static final double STEADY_UP_SLEW_DB_S = 0.6;
    private static final double BYPASS_SLEW_DB_S = 24.0;
    /** Control rate: update gain target every this many frames (~0.7 ms at 44.1 kHz) and linearly interpolate. */
    private static final int CONTROL_BLOCK = 32;
    private static final double IDLE_GAIN_EPS_DB = 0.02;

    private int sampleRate = 44100;
    private int channels = 2;

    // Sidechain K-weighting filters (stage 1: +4 dB high-shelf at 1681.97 Hz; stage 2: HPF at 38.13 Hz).
    private double s1b0 = 1, s1b1, s1b2, s1a1, s1a2;
    private double s2b0 = 1, s2b1, s2b2, s2a1, s2a2;
    private double[] s1z1 = new double[0], s1z2 = new double[0];
    private double[] s2z1 = new double[0], s2z2 = new double[0];

    private double momentaryAlpha;
    private double acquireAlpha;
    private double steadyRiseAlpha;
    private double steadyFallAlpha;
    private double acquireMaxStepDb;
    private double steadyDownStepDb;
    private double steadyUpStepDb;
    private double bypassMaxStepDb;
    private long acquireFrames;

    private double momentaryPower;
    private double integratedLufs = TARGET_LUFS;
    private boolean hasEstimate;
    private long activeFrames;

    private double currentGainDb;
    private double currentLinear = 1.0;
    private double linearStep;
    private int controlCountdown;
    private double blockEnergySum;
    private int blockEnergyCount;

    /** Configures the sidechain filters and time constants for a stream format. */
    public void configure(int sampleRate, int channels) {
        this.sampleRate = Math.max(8000, sampleRate);
        this.channels = Math.max(1, channels);
        if (s1z1.length != this.channels) {
            s1z1 = new double[this.channels];
            s1z2 = new double[this.channels];
            s2z1 = new double[this.channels];
            s2z2 = new double[this.channels];
        }
        designKWeighting(this.sampleRate);
        double blockSec = (double) CONTROL_BLOCK / this.sampleRate;
        momentaryAlpha = 1.0 - Math.exp(-blockSec / MOMENTARY_TAU_S);
        acquireAlpha = 1.0 - Math.exp(-blockSec / ACQUIRE_TAU_S);
        steadyRiseAlpha = 1.0 - Math.exp(-blockSec / STEADY_RISE_TAU_S);
        steadyFallAlpha = 1.0 - Math.exp(-blockSec / STEADY_FALL_TAU_S);
        acquireMaxStepDb = ACQUIRE_SLEW_DB_S * blockSec;
        steadyDownStepDb = STEADY_DOWN_SLEW_DB_S * blockSec;
        steadyUpStepDb = STEADY_UP_SLEW_DB_S * blockSec;
        bypassMaxStepDb = BYPASS_SLEW_DB_S * blockSec;
        acquireFrames = Math.round(ACQUIRE_SECONDS * this.sampleRate);
        resetAll();
    }

    /** Clears filter history and restarts track loudness acquisition (e.g. new stream). */
    public void resetAll() {
        clearFilters();
        momentaryPower = 0.0;
        integratedLufs = TARGET_LUFS;
        hasEstimate = false;
        activeFrames = 0;
        currentGainDb = 0.0;
        currentLinear = 1.0;
        linearStep = 0.0;
        controlCountdown = 0;
        blockEnergySum = 0.0;
        blockEnergyCount = 0;
    }

    /**
     * A new track started: re-enter fast acquisition for the new track while keeping {@link #currentGainDb} so the
     * gain glides smoothly with no click.
     */
    public void onNewTrack() {
        clearFilters();
        momentaryPower = 0.0;
        hasEstimate = false;
        activeFrames = 0;
        blockEnergySum = 0.0;
        blockEnergyCount = 0;
    }

    /** Seek within the same track: clear filter tails and momentary buffer, keep the track's loudness estimate. */
    public void flush() {
        clearFilters();
        momentaryPower = 0.0;
        blockEnergySum = 0.0;
        blockEnergyCount = 0;
    }

    /** Whether the normalizer has returned to unity gain (0 dB) and can be bypassed cleanly. */
    public boolean isBypassSettled() {
        return Math.abs(currentGainDb) < IDLE_GAIN_EPS_DB && Math.abs(linearStep) < 1e-7;
    }

    /** Current gain in decibels (for tests and diagnostics). */
    public double currentGainDb() {
        return currentGainDb;
    }

    /**
     * Feeds one frame (after preamp/EQ, before limiter) into the sidechain and returns the linear gain to apply to
     * every channel of this frame.
     */
    public double nextGain(double[] frame, boolean enabled) {
        double meanSq = 0.0;
        for (int c = 0; c < channels && c < frame.length; c++) {
            double x = frame[c];
            // Stage 1: high-shelf
            double y1 = s1b0 * x + s1z1[c];
            s1z1[c] = s1b1 * x - s1a1 * y1 + s1z2[c];
            s1z2[c] = s1b2 * x - s1a2 * y1;
            // Stage 2: high-pass
            double y2 = s2b0 * y1 + s2z1[c];
            s2z1[c] = s2b1 * y1 - s2a1 * y2 + s2z2[c];
            s2z2[c] = s2b2 * y1 - s2a2 * y2;
            meanSq += y2 * y2;
        }
        // Calibrated to stereo BS.1770 (sum of L^2 + R^2 = 2 * meanSq), so mono and stereo read the same LUFS.
        blockEnergySum += (2.0 / channels) * meanSq;
        blockEnergyCount++;

        if (controlCountdown <= 0) {
            updateControl(enabled);
            controlCountdown = CONTROL_BLOCK;
        }
        controlCountdown--;
        currentLinear += linearStep;
        return currentLinear;
    }

    private void updateControl(boolean enabled) {
        double blockPower = blockEnergyCount > 0 ? blockEnergySum / blockEnergyCount : 0.0;
        blockEnergySum = 0.0;
        blockEnergyCount = 0;

        momentaryPower += (blockPower - momentaryPower) * momentaryAlpha;

        double targetDb;
        if (!enabled) {
            targetDb = 0.0;
            stepGain(targetDb, bypassMaxStepDb, bypassMaxStepDb);
            return;
        }

        if (momentaryPower > 1e-12) {
            double momentaryLufs = -0.691 + 10.0 * Math.log10(momentaryPower);
            if (momentaryLufs >= ABSOLUTE_GATE_LUFS) {
                boolean acquiring = activeFrames < acquireFrames;
                if (!hasEstimate) {
                    integratedLufs = momentaryLufs;
                    hasEstimate = true;
                } else if (acquiring || momentaryLufs >= integratedLufs + RELATIVE_GATE_LU) {
                    double alpha = acquiring ? acquireAlpha
                            : (momentaryLufs > integratedLufs ? steadyRiseAlpha : steadyFallAlpha);
                    integratedLufs += (momentaryLufs - integratedLufs) * alpha;
                }
                activeFrames += CONTROL_BLOCK;
            }
        }

        if (!hasEstimate) {
            targetDb = currentGainDb;
        } else {
            double rawDb = (TARGET_LUFS - integratedLufs) * STRENGTH;
            targetDb = Math.max(MIN_GAIN_DB, Math.min(MAX_GAIN_DB, rawDb));
        }

        boolean acquiring = activeFrames < acquireFrames;
        double maxUp = acquiring ? acquireMaxStepDb : steadyUpStepDb;
        double maxDown = acquiring ? acquireMaxStepDb : steadyDownStepDb;
        stepGain(targetDb, maxUp, maxDown);
    }

    private void stepGain(double targetDb, double maxUpDb, double maxDownDb) {
        double diff = targetDb - currentGainDb;
        if (diff > maxUpDb) currentGainDb += maxUpDb;
        else if (diff < -maxDownDb) currentGainDb -= maxDownDb;
        else currentGainDb = targetDb;

        double nextLinear = Math.pow(10.0, currentGainDb / 20.0);
        linearStep = (nextLinear - currentLinear) / CONTROL_BLOCK;
    }

    private void clearFilters() {
        Arrays.fill(s1z1, 0.0);
        Arrays.fill(s1z2, 0.0);
        Arrays.fill(s2z1, 0.0);
        Arrays.fill(s2z2, 0.0);
    }

    private void designKWeighting(int sr) {
        // Stage 1: +4.0 dB high-shelf at 1681.97 Hz, Q = 0.7071 (ITU-R BS.1770 acoustic head model).
        double f1 = Math.min(1681.97, sr * 0.45);
        double a = Math.pow(10.0, 4.0 / 40.0);
        double w0 = 2.0 * Math.PI * f1 / sr;
        double cosW = Math.cos(w0);
        double sinW = Math.sin(w0);
        double alpha = sinW / (2.0 * 0.70710678);
        double twoSqrtAAlpha = 2.0 * Math.sqrt(a) * alpha;
        double a0 = (a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha;
        s1b0 = (a * ((a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha)) / a0;
        s1b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW)) / a0;
        s1b2 = (a * ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha)) / a0;
        s1a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cosW)) / a0;
        s1a2 = ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha) / a0;

        // Stage 2: 2nd-order high-pass at 38.13 Hz, Q = 0.5003 (RLB weighting).
        double f2 = 38.13;
        double w2 = 2.0 * Math.PI * f2 / sr;
        double cos2 = Math.cos(w2);
        double sin2 = Math.sin(w2);
        double alpha2 = sin2 / (2.0 * 0.5003);
        double hpA0 = 1.0 + alpha2;
        s2b0 = ((1.0 + cos2) * 0.5) / hpA0;
        s2b1 = -(1.0 + cos2) / hpA0;
        s2b2 = ((1.0 + cos2) * 0.5) / hpA0;
        s2a1 = (-2.0 * cos2) / hpA0;
        s2a2 = (1.0 - alpha2) / hpA0;
    }
}
