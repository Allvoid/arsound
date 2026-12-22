package app.revanced.extension.soundcloud.recommendations;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What a track says about itself for the filters of My Wave: its genre and tags, its inferred mood, energy (0 to 100)
 * and language. SoundCloud does not describe every track in full, so the missing parts are guessed from the title,
 * description, tags and tempo. Pure text work, no Android, so it can be tested on the JVM.
 */
final class WaveTraits {
    static final int ENERGY_LOW = 0;
    static final int ENERGY_MEDIUM = 1;
    static final int ENERGY_HIGH = 2;

    private static final Map<String, String[]> MOOD_WORDS = new LinkedHashMap<>();
    private static final String[] HIGH_ENERGY_WORDS = {
            "aggressive", "hardcore", "hardstyle", "metal", "punk", "rock", "trap", "phonk", "dubstep",
            "edm", "house", "techno", "electro", "dnb", "drum and bass", "breakbeat", "jungle", "rave",
            "energetic", "energy", "hyperpop", "workout", "gym", "fast", "hard", "heavy", "distort", "scream"
    };
    private static final String[] LOW_ENERGY_WORDS = {
            "calm", "ambient", "chill", "chillout", "relax", "sleep", "lullaby", "piano", "acoustic",
            "downtempo", "lo-fi", "lofi", "soft", "gentle", "quiet", "ballad", "classical", "meditation"
    };

    private static final String[] SPANISH_WORDS = {"que", "los", "las", "por", "para", "con", "una", "del", "el", "es", "y", "mi", "corazon"};
    private static final String[] FRENCH_WORDS = {"les", "des", "une", "pour", "avec", "dans", "est", "pas", "vous", "mon", "ma", "ce", "et"};
    private static final String[] GERMAN_WORDS = {"und", "der", "die", "das", "nicht", "ich", "mit", "ein", "eine", "mein", "meine", "ist", "zu"};
    private static final String[] PORTUGUESE_WORDS = {"nao", "voce", "uma", "para", "com", "meu", "minha", "que", "dos", "das", "em"};
    private static final String[] ITALIAN_WORDS = {"che", "non", "per", "una", "sono", "con", "mio", "mia", "del", "della", "gli", "il"};
    private static final String[] ENGLISH_WORDS = {"the", "and", "you", "with", "this", "that", "for", "love", "my", "is", "are",
            "of", "in", "to", "me", "we", "im", "dont", "feat", "remix", "night", "song", "heart"};

    static {
        MOOD_WORDS.put("calm", new String[]{"calm", "chill", "ambient", "relax", "sleep", "lullaby", "meditation",
                "soft", "acoustic", "piano", "lo-fi", "lofi", "downtempo", "instrumental", "quiet", "gentle"});
        MOOD_WORDS.put("happy", new String[]{"happy", "upbeat", "fun", "sunshine", "summer", "cheerful", "joy",
                "joyful", "party", "dance", "pop", "tropical", "bright"});
        MOOD_WORDS.put("sad", new String[]{"sad", "melancholy", "melancholic", "sorrow", "heartbreak", "lonely",
                "tears", "ballad", "blues", "emotional", "crying", "tragic", "broken"});
        MOOD_WORDS.put("aggressive", new String[]{"aggressive", "hardcore", "hardstyle", "hard", "heavy", "metal",
                "punk", "rock", "rage", "angry", "scream", "distort", "dubstep", "phonk", "trap", "industrial", "brutal"});
        MOOD_WORDS.put("dreamy", new String[]{"dream", "dreamy", "ethereal", "atmosphere", "atmospheric", "space",
                "cosmic", "synthwave", "vaporwave", "shoegaze", "psychedelic", "trance", "reverb", "celestial", "floating"});
        MOOD_WORDS.put("dark", new String[]{"dark", "darkness", "evil", "horror", "occult", "creepy", "goth",
                "gothic", "noir", "witch", "doom", "sinister", "nightmare"});
        MOOD_WORDS.put("romantic", new String[]{"romantic", "romance", "love", "lover", "valentine", "kiss",
                "sensual", "intimate", "rnb", "soul"});
        MOOD_WORDS.put("energetic", new String[]{"energetic", "energy", "edm", "house", "techno", "electro",
                "dnb", "drum and bass", "jungle", "breakbeat", "hyperpop", "workout", "gym", "fast", "power", "rave"});
    }

    final String genre;
    final Set<String> tokens;
    final String mood;
    final int energy;
    final String language;
    /** Lower-case text of the genre, tags and title, for quick checks. */
    private final String searchText;

    private WaveTraits(String genre, Set<String> tokens, String mood, int energy, String language, String searchText) {
        this.genre = genre;
        this.tokens = tokens;
        this.mood = mood;
        this.energy = energy;
        this.language = language;
        this.searchText = searchText;
    }

    /** Builds the traits from what SoundCloud gave about a track; any part may be empty or zero. */
    static WaveTraits from(String genre, String tagList, String title, String description, String language, double bpm) {
        String cleanGenre = normalizeText(genre);
        String text = join(cleanGenre, tagList, title, truncate(description, 400));
        Set<String> tokens = tokensOf(text);
        String mood = moodOf(tokens);
        int energy = energyOf(tokens, mood, bpm);
        String lang = detectLanguage(join(title, description, tagList), language);
        return new WaveTraits(cleanGenre, tokens, mood, energy, lang, normalizeText(join(cleanGenre, tagList, title)));
    }

    /** Whether the genre, its tags or its title name the wanted genre (every word of the query must be there). */
    boolean matchesGenre(String wanted) {
        Set<String> query = tokensOf(wanted);
        if (query.isEmpty()) return true;
        for (String token : query) {
            if (!tokens.contains(token) && !searchText.contains(token)) return false;
        }
        return true;
    }

    int energyLevel() {
        if (energy <= 33) return ENERGY_LOW;
        if (energy <= 66) return ENERGY_MEDIUM;
        return ENERGY_HIGH;
    }

    /** How alike two tracks are, 0 to 1: same genre and tags, mood, language and energy; unknown parts are skipped. */
    double similarityTo(WaveTraits other) {
        if (other == null) return 0.5;
        double total = 0;
        double weight = 0;
        if (!genre.isEmpty() && !other.genre.isEmpty()) {
            double overlap = jaccard(tokensOf(genre), tokensOf(other.genre));
            total += (genre.equals(other.genre) ? 1.0 : 0.35 + 0.65 * overlap) * 2.0;
            weight += 2.0;
        }
        if (!mood.isEmpty() && !other.mood.isEmpty()) {
            total += (mood.equals(other.mood) ? 1.0 : 0.0) * 1.5;
            weight += 1.5;
        }
        if (!language.isEmpty() && !other.language.isEmpty()) {
            total += (language.equals(other.language) ? 1.0 : 0.0) * 1.0;
            weight += 1.0;
        }
        total += (1.0 - Math.abs(energy - other.energy) / 100.0) * 1.0;
        weight += 1.0;
        if (!tokens.isEmpty() && !other.tokens.isEmpty()) {
            total += jaccard(tokens, other.tokens) * 1.0;
            weight += 1.0;
        }
        return weight == 0 ? 0.5 : total / weight;
    }

    /** The known language code of the wanted value: "ru", "ru-RU", "russian" and "русский" all become "ru". */
    static String normalizeLanguage(String value) {
        if (value == null) return "";
        String lower = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (lower.isEmpty()) return "";
        int dash = lower.indexOf('-');
        String base = dash > 0 ? lower.substring(0, dash) : lower;
        switch (base) {
            case "english": case "eng": return "en";
            case "russian": case "rus": case "\u0440\u0443\u0441\u0441\u043a\u0438\u0439": case "\u0440\u0443\u0441": return "ru";
            case "spanish": case "spa": case "espanol": case "espa\u00f1ol": return "es";
            case "french": case "fra": case "fre": case "francais": case "fran\u00e7ais": return "fr";
            case "german": case "deu": case "ger": case "deutsch": return "de";
            case "portuguese": case "por": case "portugues": case "portugu\u00eas": return "pt";
            case "italian": case "ita": case "italiano": return "it";
            case "ukrainian": case "ukr": case "\u0443\u043a\u0440\u0430\u0438\u043d\u0441\u043a\u0438\u0439": return "uk";
            case "japanese": case "jpn": return "ja";
            case "korean": case "kor": return "ko";
            case "chinese": case "zho": case "chi": return "zh";
            case "arabic": case "ara": return "ar";
            case "turkish": case "tur": return "tr";
            case "polish": case "pol": return "pl";
            case "french-canadian": return "fr";
            default:
                if (base.length() >= 2 && base.length() <= 3 && base.chars().allMatch(Character::isLetter)) {
                    if ("eng".equals(base)) return "en";
                    if ("rus".equals(base)) return "ru";
                    return base.length() == 3 ? base.substring(0, 2) : base;
                }
                return base;
        }
    }

    private static String moodOf(Set<String> tokens) {
        String best = "";
        int bestScore = 0;
        for (Map.Entry<String, String[]> entry : MOOD_WORDS.entrySet()) {
            int score = 0;
            for (String word : entry.getValue()) {
                if (containsPhrase(tokens, word)) score++;
            }
            if (score > bestScore) {
                bestScore = score;
                best = entry.getKey();
            }
        }
        return best;
    }

    private static int energyOf(Set<String> tokens, String mood, double bpm) {
        int energy;
        if (bpm >= 40) {
            energy = (int) Math.round((bpm - 55) * 100.0 / 115.0);
        } else {
            energy = 50;
            int high = 0;
            for (String word : HIGH_ENERGY_WORDS) if (containsPhrase(tokens, word)) high++;
            int low = 0;
            for (String word : LOW_ENERGY_WORDS) if (containsPhrase(tokens, word)) low++;
            if (high > 0) energy += 18 * high;
            if (low > 0) energy -= 18 * low;
            if ("aggressive".equals(mood) || "energetic".equals(mood)) energy += 18;
            if ("calm".equals(mood) || "dreamy".equals(mood) || "sad".equals(mood)) energy -= 15;
        }
        return Math.max(5, Math.min(100, energy));
    }

    private static String detectLanguage(String text, String explicit) {
        String given = normalizeLanguage(explicit);
        if (!given.isEmpty()) return given;
        if (text == null || text.isEmpty()) return "";
        int cyrillic = 0, latin = 0, hiragana = 0, katakana = 0, hangul = 0, han = 0, arabic = 0, greek = 0, hebrew = 0, devanagari = 0;
        boolean ukrainian = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u0456' || c == '\u0457' || c == '\u0454' || c == '\u0491' || c == '\u0406' || c == '\u0407' || c == '\u0404' || c == '\u0490') {
                ukrainian = true;
            }
            Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
            if (block == Character.UnicodeBlock.CYRILLIC) cyrillic++;
            else if (block == Character.UnicodeBlock.BASIC_LATIN || block == Character.UnicodeBlock.LATIN_1_SUPPLEMENT
                    || block == Character.UnicodeBlock.LATIN_EXTENDED_A || block == Character.UnicodeBlock.LATIN_EXTENDED_B) {
                if (Character.isLetter(c)) latin++;
            } else if (block == Character.UnicodeBlock.HIRAGANA) hiragana++;
            else if (block == Character.UnicodeBlock.KATAKANA) katakana++;
            else if (block == Character.UnicodeBlock.HANGUL_SYLLABLES || block == Character.UnicodeBlock.HANGUL_JAMO) hangul++;
            else if (block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A) han++;
            else if (block == Character.UnicodeBlock.ARABIC) arabic++;
            else if (block == Character.UnicodeBlock.GREEK) greek++;
            else if (block == Character.UnicodeBlock.HEBREW) hebrew++;
            else if (block == Character.UnicodeBlock.DEVANAGARI) devanagari++;
        }
        if (cyrillic > 0 && cyrillic >= latin) return ukrainian ? "uk" : "ru";
        if (hangul > 0) return "ko";
        if (hiragana + katakana > 0) return "ja";
        if (han > 0) return "zh";
        if (arabic > 0) return "ar";
        if (greek > 0) return "el";
        if (hebrew > 0) return "he";
        if (devanagari > 0) return "hi";
        if (latin == 0) return "";
        Set<String> words = tokensOf(text.replace('\u2019', '\'').replace("'", ""));
        Map<String, Integer> scores = new LinkedHashMap<>();
        countWords(scores, "es", words, SPANISH_WORDS);
        countWords(scores, "fr", words, FRENCH_WORDS);
        countWords(scores, "de", words, GERMAN_WORDS);
        countWords(scores, "pt", words, PORTUGUESE_WORDS);
        countWords(scores, "it", words, ITALIAN_WORDS);
        countWords(scores, "en", words, ENGLISH_WORDS);
        if (text.indexOf('\u00f1') >= 0 || text.indexOf('\u00bf') >= 0 || text.indexOf('\u00a1') >= 0) scores.merge("es", 3, Integer::sum);
        if (text.indexOf('\u00e4') >= 0 || text.indexOf('\u00f6') >= 0 || text.indexOf('\u00fc') >= 0 || text.indexOf('\u00df') >= 0) {
            scores.merge("de", 3, Integer::sum);
        }
        if (text.indexOf('\u00e3') >= 0 || text.indexOf('\u00f5') >= 0 || text.indexOf('\u00e7') >= 0) scores.merge("pt", 3, Integer::sum);
        if (text.indexOf('\u00e8') >= 0 || text.indexOf('\u00e9') >= 0 || text.indexOf('\u00ea') >= 0 || text.indexOf('\u00e0') >= 0) {
            // French and Italian share accented letters; word hints below decide between them.
            scores.merge("fr", 1, Integer::sum);
        }
        if (text.indexOf('\u00fc') >= 0 || text.indexOf('\u00f6') >= 0) scores.merge("de", 2, Integer::sum);
        String best = "en";
        int bestScore = 0;
        for (Map.Entry<String, Integer> entry : scores.entrySet()) {
            if (entry.getValue() > bestScore) {
                bestScore = entry.getValue();
                best = entry.getKey();
            }
        }
        return best;
    }

    private static void countWords(Map<String, Integer> scores, String language, Set<String> words, String[] hints) {
        int count = 0;
        for (String hint : hints) {
            if (words.contains(hint)) count++;
        }
        if (count > 0) scores.merge(language, count, Integer::sum);
    }

    private static boolean containsPhrase(Set<String> tokens, String phrase) {
        Set<String> wanted = tokensOf(phrase);
        if (wanted.isEmpty()) return false;
        return tokens.containsAll(wanted);
    }

    static Set<String> tokensOf(String value) {
        if (value == null || value.isEmpty()) return Collections.emptySet();
        Set<String> tokens = new HashSet<>();
        for (String word : normalizeText(value).split("[^\\p{L}\\p{N}]+")) {
            if (word.isEmpty()) continue;
            if ("and".equals(word) || "the".equals(word) || "of".equals(word) || "a".equals(word) || "to".equals(word)
                    || "in".equals(word)) continue;
            tokens.add(word);
        }
        return tokens;
    }

    static String normalizeText(String value) {
        if (value == null) return "";
        return value.trim().toLowerCase(Locale.ROOT).replace('"', ' ').replace(',', ' ');
    }

    private static String join(String... parts) {
        StringBuilder text = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isEmpty()) continue;
            if (text.length() > 0) text.append(' ');
            text.append(part);
        }
        return text.toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int common = 0;
        for (String value : a) if (b.contains(value)) common++;
        int union = a.size() + b.size() - common;
        return union == 0 ? 0 : (double) common / union;
    }
}
