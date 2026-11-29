package app.revanced.extension.soundcloud.player.dsp;

/**
 * What the sound is shaped by: the ten equalizer bands, the preamp, the low shelves (one for the "bass boost" version of
 * a track, one of the user's own in the extended equalizer) and the strength of the reverb. Immutable; a new one is
 * handed to {@link SoftEffects} whenever a setting changes.
 */
public final class EffectParams {
    /** The centres of the ten bands: the classic octave bands of a graphic equalizer, where the extended mode starts. */
    public static final double[] BAND_HZ = {31.25, 62.5, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    public static final int BANDS = BAND_HZ.length;
    /** The bass shelf turns at this frequency. */
    public static final double BASS_CORNER_HZ = 110;

    public static final EffectParams NONE = new EffectParams(new float[BANDS], 0f, 0f, 0);

    /** Gain of each band in decibels. */
    public final float[] bandDb;
    public final float preampDb;
    /** Gain of the low shelf in decibels, 0 for none. */
    public final float bassDb;
    /** 0 for no reverb, 1 to 3 weak to strong. */
    public final int reverb;
    /** The centre of each band in hertz (the extended equalizer, #116); null for the classic octaves. */
    public final double[] bandHz;
    /** The width of each band in octaves; null for one octave. */
    public final double[] bandWidth;
    /** The corner of the user's own low shelf in hertz. */
    public final double shelfHz;
    /** Gain of that shelf in decibels, 0 for none. */
    public final float shelfDb;
    /** Smooth loudness normalization (leveling tracks toward -14 LUFS while preserving dynamics). */
    public final boolean loudnessNormalization;

    /** The classic ten bands, one octave wide, no shelf of the user's own. */
    public EffectParams(float[] bandDb, float preampDb, float bassDb, int reverb) {
        this(bandDb, preampDb, bassDb, reverb, null, null, BASS_CORNER_HZ, 0f, false);
    }

    /**
     * The extended equalizer: the bands at their own places and widths, and the user's low shelf.
     *
     * @param bandHz    The centre of each band in hertz, ascending, or null for the classic octaves.
     * @param bandWidth The width of each band in octaves, or null for one octave each.
     * @param shelfHz   The corner of the shelf in hertz.
     * @param shelfDb   Its gain in decibels, 0 for none.
     */
    public EffectParams(float[] bandDb, float preampDb, float bassDb, int reverb,
                        double[] bandHz, double[] bandWidth, double shelfHz, float shelfDb) {
        this(bandDb, preampDb, bassDb, reverb, bandHz, bandWidth, shelfHz, shelfDb, false);
    }

    public EffectParams(float[] bandDb, float preampDb, float bassDb, int reverb,
                        double[] bandHz, double[] bandWidth, double shelfHz, float shelfDb,
                        boolean loudnessNormalization) {
        this.bandDb = bandDb.clone();
        this.preampDb = preampDb;
        this.bassDb = bassDb;
        this.reverb = reverb;
        this.bandHz = bandHz == null || bandHz.length != BANDS ? null : bandHz.clone();
        this.bandWidth = bandWidth == null || bandWidth.length != BANDS ? null : bandWidth.clone();
        this.shelfHz = shelfHz;
        this.shelfDb = shelfDb;
        this.loudnessNormalization = loudnessNormalization;
    }

    /** The centre of a band in hertz. */
    public double hz(int band) {
        return bandHz == null ? BAND_HZ[band] : bandHz[band];
    }

    /** The width of a band in octaves. */
    public double width(int band) {
        return bandWidth == null ? 1.0 : bandWidth[band];
    }

    /** Whether anything changes the sound: if not, the processor passes it on as it is. */
    public boolean isNeutral() {
        if (preampDb != 0f || bassDb != 0f || shelfDb != 0f || reverb != 0 || loudnessNormalization) return false;
        for (float gain : bandDb) if (gain != 0f) return false;
        return true;
    }
}
