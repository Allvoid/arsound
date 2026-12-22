package app.revanced.extension.soundcloud.recommendations;

import java.util.Locale;

/**
 * The filters chosen for My Wave as a value: genre, mood, energy, language and how close the wave keeps to the taste.
 * Pure, no Android, so the matching can be tested on the JVM.
 */
final class WaveFilterSpec {
    static final String SIMILAR_LESS = "less";
    static final String SIMILAR_NORMAL = "normal";
    static final String SIMILAR_MORE = "more";

    static final int ENERGY_ANY = 0;
    static final int ENERGY_LOW = 1;
    static final int ENERGY_MEDIUM = 2;
    static final int ENERGY_HIGH = 3;

    static final WaveFilterSpec DEFAULT = new WaveFilterSpec("", "", ENERGY_ANY, "", SIMILAR_NORMAL);

    final String genre;
    final String mood;
    final int energy;
    final String language;
    final String similarity;

    WaveFilterSpec(String genre, String mood, int energy, String language, String similarity) {
        this.genre = normalizeGenre(genre);
        this.mood = mood == null ? "" : mood.trim().toLowerCase(Locale.ROOT);
        this.energy = energy < ENERGY_ANY || energy > ENERGY_HIGH ? ENERGY_ANY : energy;
        this.language = WaveTraits.normalizeLanguage(language);
        this.similarity = similarity == null || similarity.isEmpty() ? SIMILAR_NORMAL : similarity;
    }

    boolean hasTraitFilter() {
        return !genre.isEmpty() || !mood.isEmpty() || energy != ENERGY_ANY || !language.isEmpty();
    }

    boolean isDefault() {
        return !hasTraitFilter() && SIMILAR_NORMAL.equals(similarity);
    }

    /** Whether a track with these traits passes the genre, mood, energy and language filters. */
    boolean matches(WaveTraits traits) {
        if (!hasTraitFilter()) return true;
        if (traits == null) return false;
        if (!genre.isEmpty() && !traits.matchesGenre(genre)) return false;
        if (!mood.isEmpty() && !mood.equals(traits.mood)) return false;
        if (energy != ENERGY_ANY && traits.energyLevel() != energy - 1) return false;
        if (!language.isEmpty() && !language.equals(traits.language)) return false;
        return true;
    }

    /** True for "more similar", false for "less similar", null for the balanced wave. */
    Boolean wantsMoreSimilar() {
        if (SIMILAR_MORE.equals(similarity)) return Boolean.TRUE;
        if (SIMILAR_LESS.equals(similarity)) return Boolean.FALSE;
        return null;
    }

    static String normalizeGenre(String value) {
        if (value == null) return "";
        return value.trim().toLowerCase(Locale.ROOT).replace('"', ' ').replace(',', ' ').trim();
    }
}
