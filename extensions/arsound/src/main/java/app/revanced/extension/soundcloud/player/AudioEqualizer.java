package app.revanced.extension.soundcloud.player;

import java.util.List;

import app.revanced.extension.soundcloud.player.dsp.EffectParams;
import app.revanced.extension.soundcloud.settings.Settings;
import app.revanced.extension.soundcloud.shared.Lang;

/**
 * The equalizer of the player and its settings: ten octave bands, the presets, the preamp. The sound is shaped in software
 * by {@link SoftEqualizerProcessor} in the player's own audio chain, so it needs nothing from the phone: it works where
 * Android's audio effects are missing (HyperOS) and sounds the same everywhere. This class keeps the settings and tells the
 * processors when they change ({@link SoftEqualizer#publish}).
 */
@SuppressWarnings("unused")
public final class AudioEqualizer {
    public static final String ENABLED = "equalizer_enabled";
    /** The chosen preset of an older version (a preset of the device), or {@link #CUSTOM} for the user's own band levels. */
    public static final String PRESET = "equalizer_preset";
    /** Band levels in millibels, comma separated, lowest band first. */
    public static final String LEVELS = "equalizer_levels";
    public static final long CUSTOM = -1;

    /** Overall gain in millibels, applied apart from the equalizer: louder or quieter without changing the curve. */
    public static final String PREAMP = "equalizer_preamp";
    /**
     * The preamp range of the settings screen, in millibels: -50 to +25 dB (bot ticket #68, ±12 was too little). Far
     * down is near silence, for a track mastered far too loud; far up, the limiter keeps the sound from clipping, at
     * the cost of its dynamics.
     */
    public static final int PREAMP_MIN = -5000, PREAMP_MAX = 2500;
    /** The range of a band, in millibels. */
    public static final short BAND_MIN = -1200, BAND_MAX = 1200;

    /** Whether the extended mode is on: the bands at their own places and widths, and a low shelf of the user's own. */
    public static final String ADVANCED = "equalizer_advanced";
    /** The bands of the extended mode: "31.25:1;62.5:1;..." (hertz and octaves), see {@link BandShape}. */
    public static final String BAND_SHAPE = "equalizer_band_shape";
    /** The low shelf of the extended mode: "110:0" (its corner in hertz and its gain in millibels). */
    public static final String SHELF = "equalizer_shelf";

    /** The range of the extended mode's own controls, as {@link BandShape} keeps them; the settings screen's sliders use them. */
    public static final int BAND_MIN_HZ = 20, BAND_MAX_HZ = 16_000;
    public static final double BAND_MIN_WIDTH = 0.3, BAND_MAX_WIDTH = 3.0;
    public static final int SHELF_MIN_HZ = 40, SHELF_MAX_HZ = 400, SHELF_MIN_MB = -1200, SHELF_MAX_MB = 1200;

    private AudioEqualizer() {
    }

    /** Whether the extended mode is on (support ticket #116). */
    public static boolean isAdvanced() {
        return Settings.getBoolean(ADVANCED, false);
    }

    /** Turns the extended mode on or off; the sound that plays follows at once. */
    public static void setAdvanced(boolean advanced) {
        Settings.putBoolean(ADVANCED, advanced);
        SoftEqualizer.publish();
    }

    /**
     * The bands of the extended mode, or the classic octaves while it is off. The settings screen draws its curve on
     * these, so the presets land on the user's own bands.
     */
    static BandShape shape() {
        return isAdvanced() ? storedShape() : BandShape.classic();
    }

    /** The bands as they were saved, whether the extended mode is on or not. */
    private static BandShape storedShape() {
        return BandShape.parse(Settings.getString(BAND_SHAPE, ""), Settings.getString(SHELF, ""),
                EffectParams.BANDS);
    }

    /** Moves one band of the extended mode on the scale, or makes it wider or narrower. */
    public static void setBand(int band, double frequencyHz, double widthOctaves) {
        saveShape(storedShape().withBand(band, frequencyHz, widthOctaves));
    }

    /** The low shelf of the extended mode: where it turns and how much it lifts or cuts. */
    public static void setShelf(double cornerHz, int millibels) {
        saveShape(storedShape().withShelf(cornerHz, millibels));
    }

    /** The bands back to the classic octaves at one octave wide, the shelf off; the band levels stay as they are. */
    public static void resetShape() {
        saveShape(BandShape.classic());
    }

    private static void saveShape(BandShape shape) {
        Settings.putString(BAND_SHAPE, shape.formatBands());
        Settings.putString(SHELF, shape.formatShelf());
        SoftEqualizer.publish();
    }

    /** The centre of each band in hertz, as the extended mode has them (the classic octaves while it is off). */
    public static int[] bandFrequenciesHz() {
        return shape().centerFrequenciesHz();
    }

    /** The width of a band in octaves. */
    public static double bandWidthOctaves(int band) {
        BandShape shape = shape();
        return band >= 0 && band < shape.width.length ? shape.width[band] : 1.0;
    }

    /** The centre of one band in hertz, exactly as the extended mode keeps it. */
    public static double bandHz(int band) {
        BandShape shape = shape();
        return band >= 0 && band < shape.hz.length ? shape.hz[band] : 1000;
    }

    /** Where the low shelf of the extended mode turns, in hertz. */
    public static double shelfHz() {
        return shape().shelfHz;
    }

    /** The gain of that shelf in millibels; 0 for none. */
    public static int shelfMillibels() {
        return shape().shelfMb;
    }

    /** Whether the bands are the classic octaves with no shelf: nothing of the extended mode is set. */
    public static boolean shapeIsClassic() {
        return shape().isClassic();
    }

    public static boolean isEnabled() {
        return Settings.getBoolean(ENABLED, false);
    }

    /** The overall gain in millibels; 0 leaves the sound as it is. */
    public static int preamp() {
        long value = Settings.getLong(PREAMP, 0);
        return (int) Math.max(PREAMP_MIN, Math.min(PREAMP_MAX, value));
    }

    /** Saves the overall gain; the sound that plays follows at once. */
    public static void setPreamp(int millibels) {
        Settings.putLong(PREAMP, Math.max(PREAMP_MIN, Math.min(PREAMP_MAX, millibels)));
        SoftEqualizer.publish();
    }

    /**
     * Injection point of older builds: the player got a new audio session. Nothing is attached to the session any more
     * (the sound is shaped in the player's own chain); the call is kept so the patch stays as it was.
     */
    public static void onAudioSession(int sessionId) {
    }

    /** Turns the equalizer on or off for the sound that plays now. */
    public static void setEnabled(boolean enabled) {
        Settings.putBoolean(ENABLED, enabled);
        SoftEqualizer.publish();
    }

    /** Whether smooth loudness normalization is enabled. */
    public static boolean isLoudnessNormalizationEnabled() {
        return app.revanced.extension.soundcloud.settings.BoolSettings.LOUDNESS_NORMALIZATION.get();
    }

    /** Turns smooth loudness normalization on or off; the sound that plays now follows at once. */
    public static void setLoudnessNormalization(boolean enabled) {
        app.revanced.extension.soundcloud.settings.BoolSettings.LOUDNESS_NORMALIZATION.set(enabled);
        SoftEqualizer.publish();
    }

    /** The chosen reverb or bass changed: the sound that plays now follows. */
    public static void onVersionsChanged() {
        SoftEqualizer.publish();
    }

    /** What the sound is shaped by now, from the settings. */
    static EffectParams currentParams() {
        boolean enabled = isEnabled();
        // The track that plays may keep a reverb or a bass boost of its own (TrackSpeeds); the others follow the common choice.
        String urn = SlowedPlayback.currentUrn();
        VersionStrength bass = urn == null ? TrackVersions.bass() : TrackSpeeds.bassOf(urn);
        VersionStrength reverb = urn == null ? TrackVersions.reverb() : TrackSpeeds.reverbOf(urn);
        // The extended equalizer's own places, widths and shelf; the plain mode keeps the classic octaves (#116).
        return currentParams(enabled, enabled ? levels(EffectParams.BANDS) : new short[EffectParams.BANDS],
                shape(), preamp() / 100f, bass.bassShelfDb(), reverb.ordinal(), isLoudnessNormalizationEnabled());
    }

    /** The EQ switch gates both bands and its shelf; preamp and track-version effects have their own switches. */
    static EffectParams currentParams(boolean enabled, short[] levels, BandShape shape, float preampDb,
                                      float bassDb, int reverb) {
        return currentParams(enabled, levels, shape, preampDb, bassDb, reverb, false);
    }

    static EffectParams currentParams(boolean enabled, short[] levels, BandShape shape, float preampDb,
                                      float bassDb, int reverb, boolean loudnessNormalization) {
        float[] bands = new float[EffectParams.BANDS];
        if (enabled) for (int i = 0; i < bands.length; i++) bands[i] = levels[i] / 100f;
        return new EffectParams(bands, preampDb, bassDb, reverb,
                shape.hz, shape.width, shape.shelfHz, enabled ? shape.shelfMb / 100f : 0f, loudnessNormalization);
    }

    /**
     * The user's band levels on the ten bands; missing bands are flat. Levels saved by an older version, on the few bands
     * of the phone's own equalizer, are put onto the ten bands by their place on the frequency scale.
     */
    public static short[] levels(int bands) {
        String saved = Settings.getString(LEVELS, "");
        String[] parts = saved.isEmpty() ? new String[0] : saved.split(",");
        short[] read = new short[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                read[i] = Short.parseShort(parts[i].trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return LegacyLevels.onTenBands(read, bands);
    }

    public static void setLevel(int band, short level, int bands) {
        short[] levels = levels(bands);
        levels[band] = level;
        // Called for every step of a drag.
        save(levels, "");
        SoftEqualizer.publish();
    }

    /**
     * Saves and applies band levels.
     *
     * @param choice What they came from: "p:&lt;id&gt;" a built-in preset, "u:&lt;name&gt;" the user's preset,
     *               "" the user's own band levels.
     */
    public static void setLevels(short[] levels, String choice) {
        save(levels, choice);
        SoftEqualizer.publish();
    }

    private static void save(short[] levels, String choice) {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < levels.length; i++) value.append(i == 0 ? "" : ",").append(levels[i]);
        Settings.putString(LEVELS, value.toString());
        Settings.putLong(PRESET, CUSTOM);
        Settings.putString(CHOICE, choice);
    }

    // region Presets

    /** The preset the band levels came from, see {@link #setLevels}. */
    public static final String CHOICE = "equalizer_choice";
    /** The user's own presets: a JSON array of {"name", "levels": [millibels per band of this phone]}. */
    public static final String USER_PRESETS = "equalizer_user_presets";

    /** A built-in preset: its sound in decibels on the 10 classic bands, put onto the phone's bands when chosen. */
    public static final class Preset {
        public final String id;
        private final String russian, english, russianNote, englishNote;
        private final float[] decibels;

        Preset(String id, String russian, String english, String russianNote, String englishNote, float... decibels) {
            this.id = id;
            this.russian = russian;
            this.english = english;
            this.russianNote = russianNote;
            this.englishNote = englishNote;
            this.decibels = decibels;
        }

        public String name() {
            return Lang.text(russian, english);
        }

        public String note() {
            return Lang.text(russianNote, englishNote);
        }

        /** The preset on the phone's bands, in millibels, kept within the phone's range. */
        public short[] levels(Info info) {
            return GraphicCurve.onBands(decibels, info.centerFrequenciesHz, info.minLevel, info.maxLevel);
        }
    }

    /** The usual curves of music players (Winamp, foobar2000, Poweramp and their kin), slightly evened out. */
    public static final Preset[] PRESETS = {
            new Preset("flat", "Ровно", "Flat", "Звук как записан, без правок", "The sound as recorded",
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            new Preset("bass", "Больше баса", "Bass boost", "Мягкий подъём низа", "A soft lift of the lows",
                    6, 5.5f, 4.5f, 3, 1, 0, 0, 0, 0, 0),
            new Preset("subbass", "Глубокий бас", "Deep bass", "Саб-бас для хип-хопа и электроники", "Sub-bass for hip-hop and electronic",
                    8, 7, 4, 1, -1, -1.5f, 0, 0, 0, 0),
            new Preset("bass_cut", "Меньше баса", "Bass reducer", "Для гулких колонок и машины", "For boomy speakers and the car",
                    -6, -5, -4, -2.5f, -1, 0, 0, 0, 0, 0),
            new Preset("treble", "Больше высоких", "Treble boost", "Воздух и детали", "Air and detail",
                    0, 0, 0, 0, 0, 1, 2.5f, 4, 5, 6),
            new Preset("treble_cut", "Меньше высоких", "Treble reducer", "Убирает резкость и шипение", "Tames harshness and hiss",
                    0, 0, 0, 0, 0, -1, -2.5f, -4, -5, -6),
            new Preset("smile", "Смайл", "V-shape", "Сочный низ и яркий верх, середина тише", "Rich lows and bright highs",
                    6, 4.5f, 2.5f, 0, -2, -2, 0, 2.5f, 4.5f, 6),
            new Preset("loudness", "Тихое прослушивание", "Loudness", "Добавляет края звука на малой громкости", "Fills in the edges at low volume",
                    5, 4, 2, 0.5f, 0, 0, 0.5f, 2, 3.5f, 4.5f),
            new Preset("vocal", "Голос", "Vocal", "Вокал и подкасты вперёд", "Vocals and podcasts up front",
                    -2, -3, -3, 1, 3.5f, 4, 3.5f, 2, 0, -1),
            new Preset("rock", "Рок", "Rock", "Плотный низ и звонкие гитары", "Punchy lows and ringing guitars",
                    5, 4, 3, 1, -1, -1, 1, 3, 4, 5),
            new Preset("metal", "Метал", "Metal", "Бочка, рык гитар и тарелки", "Kick drum, guitar growl and cymbals",
                    5, 4, 1, -2, -1, 1, 3.5f, 4.5f, 4, 3),
            new Preset("pop", "Поп", "Pop", "Голос и середина ярче", "Brighter voice and mids",
                    -1.5f, -1, 0, 2, 4, 4, 2, 0, -1, -1.5f),
            new Preset("hiphop", "Хип-хоп", "Hip-hop", "Тяжёлый низ и чёткий голос", "Heavy lows and a clear voice",
                    5, 4.5f, 2, 3, -1, -1, 1, -0.5f, 1, 3),
            new Preset("electronic", "Электроника", "Electronic", "Бас и искрящийся верх", "Bass and sparkling highs",
                    4.5f, 4, 1, 0, -2, 2, 1, 1, 4, 5),
            new Preset("dance", "Танцевальная", "Dance", "Для клуба: бочка и хай-хэт", "Club sound: kick and hi-hats",
                    4, 6, 4.5f, 0, 1, 2.5f, 4.5f, 4, 3, 0),
            new Preset("rnb", "R&B", "R&B", "Тёплый бас и гладкий верх", "Warm bass and smooth highs",
                    2.5f, 7, 5.5f, 1.5f, -2.5f, -1.5f, 2, 2.5f, 3, 3.5f),
            new Preset("jazz", "Джаз", "Jazz", "Тёплые духовые и контрабас", "Warm horns and double bass",
                    4, 3, 1.5f, 2, -1.5f, -1.5f, 0, 1.5f, 3, 4),
            new Preset("classical", "Классика", "Classical", "Широкий зал, оркестр", "A wide hall, an orchestra",
                    4.5f, 3.5f, 3, 2.5f, -1.5f, -1.5f, 0, 2, 3, 4),
            new Preset("acoustic", "Акустика", "Acoustic", "Живые инструменты и гитара", "Live instruments and guitar",
                    4.5f, 4.5f, 3.5f, 1, 2, 1.5f, 3, 3.5f, 3, 2),
            new Preset("lofi", "Lo-fi", "Lo-fi", "Мягко и тепло, верх приглушён", "Soft and warm, muted highs",
                    3, 2.5f, 2, 1.5f, 1, 0, -1, -2.5f, -4, -5),
            new Preset("lounge", "Лаунж", "Lounge", "Спокойный фон", "A calm background",
                    -3, -1.5f, -0.5f, 1.5f, 4, 2.5f, 0, -1.5f, 2, 1),
    };

    public static Preset preset(String id) {
        for (Preset preset : PRESETS) if (preset.id.equals(id)) return preset;
        return null;
    }

    /** One of the user's presets. */
    public static final class UserPreset {
        public final String name;
        public final short[] levels;

        UserPreset(String name, short[] levels) {
            this.name = name;
            this.levels = levels;
        }
    }

    public static List<UserPreset> userPresets(int bands) {
        return UserPresetStore.load(bands);
    }

    /** Saves the current band levels as the user's preset; one with the same name is replaced. */
    public static void saveUserPreset(String name, short[] levels) {
        UserPresetStore.put(name, levels);
    }

    public static void renameUserPreset(String from, String to, int bands) {
        UserPresetStore.rename(from, to, bands);
    }

    public static void deleteUserPreset(String name, int bands) {
        UserPresetStore.delete(name, bands);
    }

    // endregion

    /** What the settings screen shows: the ten bands and their range. */
    public static final class Info {
        public int[] centerFrequenciesHz = new int[0];
        public short minLevel;
        public short maxLevel;
        /** Presets of the phone's own equalizer: none, the presets of the app are used. */
        public String[] presets = new String[0];
        public short[][] presetLevels = new short[0][];
    }

    /** The bands of the equalizer: the same on every phone; the extended mode moves them (#116). */
    public static Info readInfo() {
        Info info = new Info();
        info.centerFrequenciesHz = shape().centerFrequenciesHz();
        info.minLevel = BAND_MIN;
        info.maxLevel = BAND_MAX;
        return info;
    }
}
