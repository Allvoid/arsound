package app.revanced.extension.soundcloud.recommendations;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import java.util.ArrayList;
import java.util.List;

import app.revanced.extension.soundcloud.settings.Settings;

/**
 * The filters of My Wave kept in the settings: genre, mood, energy, language and how similar the wave stays to the
 * taste. {@link WaveFilterSpec} is the pure value the wave builder reads; this class is what the screens and the wave
 * read and write.
 */
public final class WaveFilters {
    public static final String KEY_GENRE = "wave_filter_genre";
    public static final String KEY_LANGUAGE = "wave_filter_language";
    public static final String KEY_MOOD = "wave_filter_mood";
    public static final String KEY_ENERGY = "wave_filter_energy";
    public static final String KEY_SIMILARITY = "wave_similarity";

    public static final long MOOD_ANY = 0;
    public static final long MOOD_DEFAULT = MOOD_ANY;
    public static final long ENERGY_ANY = 0;
    public static final long ENERGY_DEFAULT = ENERGY_ANY;
    public static final long SIMILARITY_LESS = 0;
    public static final long SIMILARITY_NORMAL = 1;
    public static final long SIMILARITY_MORE = 2;
    public static final long SIMILARITY_DEFAULT = SIMILARITY_NORMAL;

    public static final long[] MOOD_VALUES = {0, 1, 2, 3, 4, 5, 6, 7, 8};
    public static final long[] ENERGY_VALUES = {0, 1, 2, 3};
    public static final long[] SIMILARITY_VALUES = {SIMILARITY_LESS, SIMILARITY_NORMAL, SIMILARITY_MORE};

    private static final String[] MOOD_KEYS = {
            "", "calm", "happy", "sad", "aggressive", "dreamy", "dark", "romantic", "energetic"
    };

    private WaveFilters() {
    }

    public static String genre() {
        return normalize(Settings.getString(KEY_GENRE, ""));
    }

    public static void setGenre(String value) {
        Settings.putString(KEY_GENRE, normalize(value));
        changed();
    }

    public static String language() {
        return normalize(Settings.getString(KEY_LANGUAGE, ""));
    }

    public static void setLanguage(String value) {
        Settings.putString(KEY_LANGUAGE, normalize(value));
        changed();
    }

    public static long moodIndex() {
        long value = Settings.getLong(KEY_MOOD, MOOD_DEFAULT);
        return value >= 0 && value < MOOD_KEYS.length ? value : MOOD_DEFAULT;
    }

    public static void setMoodIndex(long value) {
        Settings.putLong(KEY_MOOD, value >= 0 && value < MOOD_KEYS.length ? value : MOOD_DEFAULT);
        changed();
    }

    public static String moodKey() {
        return MOOD_KEYS[(int) moodIndex()];
    }

    public static long energyIndex() {
        long value = Settings.getLong(KEY_ENERGY, ENERGY_DEFAULT);
        return value >= 0 && value <= WaveFilterSpec.ENERGY_HIGH ? value : ENERGY_DEFAULT;
    }

    public static void setEnergyIndex(long value) {
        Settings.putLong(KEY_ENERGY, value >= 0 && value <= WaveFilterSpec.ENERGY_HIGH ? value : ENERGY_DEFAULT);
        changed();
    }

    public static long similarityIndex() {
        long value = Settings.getLong(KEY_SIMILARITY, SIMILARITY_DEFAULT);
        return value >= SIMILARITY_LESS && value <= SIMILARITY_MORE ? value : SIMILARITY_DEFAULT;
    }

    public static void setSimilarityIndex(long value) {
        Settings.putLong(KEY_SIMILARITY, value >= SIMILARITY_LESS && value <= SIMILARITY_MORE ? value : SIMILARITY_DEFAULT);
        changed();
    }

    public static String similarityKey() {
        long value = similarityIndex();
        if (value == SIMILARITY_MORE) return WaveFilterSpec.SIMILAR_MORE;
        if (value == SIMILARITY_LESS) return WaveFilterSpec.SIMILAR_LESS;
        return WaveFilterSpec.SIMILAR_NORMAL;
    }

    public static WaveFilterSpec spec() {
        return new WaveFilterSpec(genre(), moodKey(), (int) energyIndex(), language(), similarityKey());
    }

    /** Clears the genre, mood, energy and language filters; the similarity stays as it was. */
    public static void clearTraitFilters() {
        Settings.putString(KEY_GENRE, "");
        Settings.putString(KEY_LANGUAGE, "");
        Settings.putLong(KEY_MOOD, MOOD_DEFAULT);
        Settings.putLong(KEY_ENERGY, ENERGY_DEFAULT);
        changed();
    }

    /** Clears everything, similarity included, back to the balanced wave. */
    public static void clear() {
        Settings.putString(KEY_GENRE, "");
        Settings.putString(KEY_LANGUAGE, "");
        Settings.putLong(KEY_MOOD, MOOD_DEFAULT);
        Settings.putLong(KEY_ENERGY, ENERGY_DEFAULT);
        Settings.putLong(KEY_SIMILARITY, SIMILARITY_DEFAULT);
        changed();
    }

    /** Whether any trait filter is on (similarity alone does not count). */
    public static boolean hasTraitFilter() {
        return spec().hasTraitFilter();
    }

    /** Whether anything at all differs from the default wave. */
    public static boolean hasAny() {
        return !spec().isDefault();
    }

    public static String[] moodLabels() {
        return new String[]{
                text("Любое настроение", "Any mood"),
                text("Спокойное", "Calm"),
                text("Весёлое", "Happy"),
                text("Грустное", "Sad"),
                text("Агрессивное", "Aggressive"),
                text("Мечтательное", "Dreamy"),
                text("Мрачное", "Dark"),
                text("Романтичное", "Romantic"),
                text("Энергичное", "Energetic")
        };
    }

    public static String[] energyLabels() {
        return new String[]{
                text("Любая энергия", "Any energy"),
                text("Низкая", "Low"),
                text("Средняя", "Medium"),
                text("Высокая", "High")
        };
    }

    public static String[] similarityLabels() {
        return new String[]{
                text("Меньше похожих", "Less similar"),
                text("Обычная волна", "Balanced wave"),
                text("Больше похожих", "More similar")
        };
    }

    /** A short line for the wave tab: what is filtered now. */
    public static String summary() {
        List<String> parts = new ArrayList<>();
        WaveFilterSpec spec = spec();
        if (!spec.genre.isEmpty()) parts.add(text("жанр: ", "genre: ") + spec.genre);
        if (!spec.mood.isEmpty()) parts.add(moodLabel(spec.mood));
        if (spec.energy != WaveFilterSpec.ENERGY_ANY) parts.add(energyLabels()[spec.energy]);
        if (!spec.language.isEmpty()) parts.add(text("язык: ", "language: ") + spec.language);
        if (SIMILARITY_MORE.equals(spec.similarity)) parts.add(similarityLabels()[(int) SIMILARITY_MORE]);
        else if (SIMILARITY_LESS.equals(spec.similarity)) parts.add(similarityLabels()[(int) SIMILARITY_LESS]);
        if (parts.isEmpty()) return text("Фильтры: любые треки", "Filters: any tracks");
        StringBuilder text = new StringBuilder(text("Фильтры: ", "Filters: "));
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) text.append(" \u00b7 ");
            text.append(parts.get(i));
        }
        return text.toString();
    }

    private static String moodLabel(String key) {
        for (int i = 0; i < MOOD_KEYS.length; i++) {
            if (MOOD_KEYS[i].equals(key)) return moodLabels()[i];
        }
        return key;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private static void changed() {
        MyWave.onFiltersChanged();
    }
}
