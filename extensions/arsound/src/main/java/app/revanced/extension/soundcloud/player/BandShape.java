package app.revanced.extension.soundcloud.player;

import app.revanced.extension.soundcloud.player.dsp.EffectParams;

/**
 * The bands of the extended equalizer (support ticket #116): where each of the ten bands sits on the frequency scale,
 * how wide it is in octaves, and the low shelf under the first one. The graphic equalizer's own bands never move; this is
 * the "advanced" mode on top of it, and the plain mode is the classic octaves at one octave wide with no shelf.
 * <p>
 * The stored form is text, so an old or hand-edited setting never breaks the sound: {@code "31.25:1;62.5:1;..."}
 * (frequency in hertz and width in octaves, one pair per band, lowest first) and {@code "110:0"} for the shelf (its
 * corner in hertz and its gain in millibels). Anything unreadable falls back to the classic band or to no shelf; every
 * value is kept within the range the sound can take, and the bands are kept in order so the curve of the settings screen
 * still goes from left to right. Pure arithmetic, so it runs in the JVM tests.
 */
final class BandShape {
    /** The narrowest and the widest a band may be, in octaves: narrower than a third of an octave is a whistle. */
    static final double MIN_WIDTH = 0.3, MAX_WIDTH = 3.0;
    /** The lowest and the highest frequency a band may sit at, in hertz. */
    static final double MIN_HZ = 20, MAX_HZ = 16_000;
    /** The corner of the low shelf: under the lowest band of the classic equalizer, above a rumble. */
    static final double SHELF_MIN_HZ = 40, SHELF_MAX_HZ = 400;
    /** How much quieter or louder the shelf may make the lows, in millibels. */
    static final int SHELF_MIN_MB = -1200, SHELF_MAX_MB = 1200;
    /** The two neighbours keep at least this share of the frequency scale between them. */
    private static final double MIN_GAP = 1.05;

    /** The frequency of each band in hertz, lowest first, ascending. */
    final double[] hz;
    /** The width of each band in octaves. */
    final double[] width;
    /** The corner of the low shelf in hertz. */
    final double shelfHz;
    /** The gain of the low shelf in millibels; 0 for none. */
    final int shelfMb;

    private BandShape(double[] hz, double[] width, double shelfHz, int shelfMb) {
        this.hz = hz;
        this.width = width;
        this.shelfHz = shelfHz;
        this.shelfMb = shelfMb;
    }

    /** The classic bands of the graphic equalizer, one octave wide, no shelf: what the plain mode is. */
    static BandShape classic() {
        double[] hz = new double[EffectParams.BANDS];
        double[] width = new double[EffectParams.BANDS];
        for (int i = 0; i < hz.length; i++) {
            hz[i] = EffectParams.BAND_HZ[i];
            width[i] = 1.0;
        }
        return new BandShape(hz, width, EffectParams.BASS_CORNER_HZ, 0);
    }

    /** The same bands with no shelf, for a reset that keeps the rest. */
    BandShape withShelf(double cornerHz, int millibels) {
        return new BandShape(hz.clone(), width.clone(), clampShelfHz(cornerHz), clampShelfMb(millibels));
    }

    /**
     * One band moved on the scale, or made wider or narrower. The moved band is kept between its neighbours (the order
     * always holds; the first band cannot go under {@link #MIN_HZ}, the last one over {@link #MAX_HZ}); the neighbours
     * themselves stay where they are, and a move that would cross one stops at it.
     */
    BandShape withBand(int index, double frequencyHz, double widthOctaves) {
        if (index < 0 || index >= hz.length) return this;
        double[] nextHz = hz.clone();
        double[] nextWidth = width.clone();
        nextHz[index] = clamp(clampHz(frequencyHz), boundLow(index, nextHz), boundHigh(index, nextHz));
        nextWidth[index] = roundWidth(clamp(widthOctaves, MIN_WIDTH, MAX_WIDTH));
        return new BandShape(nextHz, nextWidth, shelfHz, shelfMb);
    }

    /** The lowest frequency this band may take without crossing the one before it. */
    private double boundLow(int index, double[] next) {
        return index == 0 ? MIN_HZ : Math.max(MIN_HZ, next[index - 1] * MIN_GAP);
    }

    /** The highest frequency this band may take without crossing the one after it. */
    private double boundHigh(int index, double[] next) {
        return index == next.length - 1 ? MAX_HZ : Math.min(MAX_HZ, next[index + 1] / MIN_GAP);
    }

    /** The frequencies as whole hertz, for the curve of the settings screen. */
    int[] centerFrequenciesHz() {
        int[] out = new int[hz.length];
        for (int i = 0; i < hz.length; i++) out[i] = (int) Math.round(hz[i]);
        return out;
    }

    /** The stored form of the bands: "31.25:1;62.5:1;...", frequency in hertz and width in octaves. */
    String formatBands() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < hz.length; i++) {
            if (i > 0) text.append(';');
            text.append(number(hz[i])).append(':').append(number(width[i]));
        }
        return text.toString();
    }

    /** The stored form of the shelf: "110:0", its corner in hertz and its gain in millibels. */
    String formatShelf() {
        return number(shelfHz) + ":" + shelfMb;
    }

    /** A number as short as it can be written without losing a tenth: 31.25, 1000, 0.3. */
    private static String number(double value) {
        if (value == Math.rint(value)) return String.valueOf((long) value);
        return String.valueOf(Math.round(value * 100) / 100.0);
    }

    /**
     * Reads the stored bands and shelf.
     *
     * @param bands The stored bands, may be null or empty for the classic ones.
     * @param shelf The stored shelf, may be null or empty for none.
     * @param count How many bands the sound has; fewer stored pairs keep the classic band in their place.
     */
    static BandShape parse(String bands, String shelf, int count) {
        BandShape shape = classic();
        double[] hz = shape.hz.clone();
        double[] widths = shape.width.clone();
        int howMany = Math.max(1, Math.min(count, shape.hz.length));
        if (bands != null && !bands.trim().isEmpty()) {
            String[] pairs = bands.split(";");
            for (int i = 0; i < pairs.length && i < howMany; i++) {
                String[] parts = pairs[i].split(":");
                if (parts.length != 2) continue;
                hz[i] = clampHz(read(parts[0], hz[i]));
                widths[i] = roundWidth(clamp(read(parts[1], widths[i]), MIN_WIDTH, MAX_WIDTH));
            }
        }
        // Restore the entire grid before enforcing spacing. A valid saved grid must not be constrained by the
        // classic position of a neighbour that has not been read yet.
        for (int i = 1; i < hz.length; i++) hz[i] = Math.max(hz[i], hz[i - 1] * MIN_GAP);
        hz[hz.length - 1] = Math.min(MAX_HZ, hz[hz.length - 1]);
        for (int i = hz.length - 2; i >= 0; i--) hz[i] = Math.min(hz[i], hz[i + 1] / MIN_GAP);
        shape = new BandShape(hz, widths, shape.shelfHz, shape.shelfMb);
        if (shelf != null && !shelf.trim().isEmpty()) {
            String[] parts = shelf.split(":");
            double corner = parts.length == 2 ? read(parts[0], shape.shelfHz) : shape.shelfHz;
            long millibels = parts.length == 2 ? Math.round(read(parts[1], shape.shelfMb)) : shape.shelfMb;
            shape = shape.withShelf(corner, (int) Math.max(SHELF_MIN_MB, Math.min(SHELF_MAX_MB, millibels)));
        }
        return shape;
    }

    private static double read(String text, double fallback) {
        try {
            double value = Double.parseDouble(text.trim());
            return Double.isNaN(value) || Double.isInfinite(value) ? fallback : value;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static double clampHz(double hz) {
        return clamp(hz, MIN_HZ, MAX_HZ);
    }

    private static double clampShelfHz(double hz) {
        return clamp(hz, SHELF_MIN_HZ, SHELF_MAX_HZ);
    }

    private static int clampShelfMb(int millibels) {
        return Math.max(SHELF_MIN_MB, Math.min(SHELF_MAX_MB, millibels));
    }

    /** Widths go in tenths of an octave: the steps of the slider on the settings screen. */
    private static double roundWidth(double width) {
        return Math.round(width * 10) / 10.0;
    }

    private static double clamp(double value, double low, double high) {
        if (Double.isNaN(value)) return low;
        return Math.max(low, Math.min(high, value));
    }

    /** Whether these are the classic bands with no shelf: the settings screen then shows the plain equalizer. */
    boolean isClassic() {
        BandShape classic = classic();
        if (shelfHz != classic.shelfHz || shelfMb != 0) return false;
        for (int i = 0; i < hz.length; i++) {
            if (Math.abs(hz[i] - classic.hz[i]) > 0.01 || Math.abs(width[i] - classic.width[i]) > 0.001) return false;
        }
        return true;
    }
}
