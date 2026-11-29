package app.revanced.extension.soundcloud.recommendations;

import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What makes two titles the same song: the title with brackets, "feat." tails, noise words and punctuation taken out,
 * and the markers of another version (remix, slowed, 1.25x) kept apart. Pure text work, no Android.
 */
final class SongKeys {
    private static final Pattern BRACKETS = Pattern.compile("[\\(\\[\\{][^\\)\\]\\}]*[\\)\\]\\}]");
    private static final Pattern UNCLOSED_BRACKET = Pattern.compile("[\\(\\[\\{][^\\)\\]\\}]*$");
    private static final Pattern FEATURING = Pattern.compile("\\b(feat|ft|prod|featuring|при\\s+уч)\\b\\.?.*$");
    private static final Pattern NOISE = Pattern.compile("\\b("
            + "free download|free dl|official music video|official audio|official video|music video|lyric video|"
            + "lyrics|visualizer|audio|hq|hd|clean|explicit|full version|original mix|radio edit|"
            + "remastered|remaster|re-?upload|unreleased|tiktok version"
            + ")\\b");
    private static final Pattern EDIT_MARKERS = Pattern.compile("\\b("
            + "slowed down|slowed|slow|reverbed|reverb|sped up|speed up|speedup|spedup|speed|"
            + "nightcore|daycore|remix|edit|cover|live|instrumental|acapella|bass boosted|boosted|"
            + "pitched|8d|mashup|bootleg|acoustic|karaoke|"
            + "ремикс|замедленно|замедленная|ускоренно|ускоренная|кавер|инструментал"
            + ")\\b");
    /** A playback speed written as a number: "0.9x", "x1.25", "1,1 speed". */
    private static final Pattern SPEED = Pattern.compile("(\\b\\d(?:[.,]\\d+)?\\s*x\\b|\\bx\\s*\\d(?:[.,]\\d+)?\\b|\\b\\d(?:[.,]\\d+)?\\s*(?=speed\\b))");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    /** Separators used between artist and title in re-uploads ("Artist - Title", en-dash, em-dash, pipe). */
    private static final String[] TITLE_SEPARATORS = {" - ", " \u2013 ", " \u2014 ", " | "};

    /** Canonical order of edit markers so "slowed + reverb" and "reverb + slowed" produce the same key. */
    private static final String[] CANONICAL_MARKERS = {
            "slowed", "reverb", "sped up", "speed", "nightcore", "daycore", "remix", "edit",
            "cover", "live", "instrumental", "acapella", "bass boosted", "pitched", "8d",
            "mashup", "bootleg", "acoustic", "karaoke"
    };

    private SongKeys() {
    }

    /** @param mergeEdited Slowed, sped up and remixed versions get the key of the original. */
    static String key(String title, boolean mergeEdited) {
        if (title == null) return "";
        String value = title.toLowerCase(Locale.ROOT);
        // Markers of a different version are kept apart from the brackets they are usually written in.
        // Canonical unique order so "slowed + reverb" and "reverb + slowed" produce the same key.
        StringBuilder markers = new StringBuilder();
        if (!mergeEdited) {
            // Strip noise phrases like "radio edit" before scanning edit markers so they don't match "edit".
            String markerSource = NOISE.matcher(value).replaceAll(" ");
            Set<String> found = new TreeSet<>();
            Matcher matcher = EDIT_MARKERS.matcher(markerSource);
            while (matcher.find()) found.add(canonicalMarker(matcher.group(1)));
            if (SPEED.matcher(markerSource).find()) found.add("speed");
            for (String m : CANONICAL_MARKERS) {
                if (found.remove(m)) markers.append(' ').append(m);
            }
            for (String m : found) markers.append(' ').append(m);
        }
        value = SPEED.matcher(value).replaceAll(" ");
        // Strip nested brackets in at most two passes, then any unclosed trailing bracket.
        value = BRACKETS.matcher(value).replaceAll(" ");
        value = BRACKETS.matcher(value).replaceAll(" ");
        value = UNCLOSED_BRACKET.matcher(value).replaceAll(" ");
        value = FEATURING.matcher(value).replaceAll(" ");
        value = NOISE.matcher(value).replaceAll(" ");
        value = EDIT_MARKERS.matcher(value).replaceAll(" ");
        // "Artist - Title" uploads: the part after the last separator is the title in most re-uploads,
        // as long as the tail actually has letters or digits (so "Artist - Title - Official Audio" keeps "Title").
        value = stripArtistPrefix(value);
        value = NON_WORD.matcher(value).replaceAll(" ").trim();
        return value + markers;
    }

    private static String canonicalMarker(String marker) {
        switch (marker) {
            case "slowed down":
            case "slow":
            case "замедленно":
            case "замедленная":
                return "slowed";
            case "reverbed":
                return "reverb";
            case "sped up":
            case "speed up":
            case "speedup":
            case "spedup":
            case "ускоренно":
            case "ускоренная":
                return "sped up";
            case "ремикс":
                return "remix";
            case "кавер":
                return "cover";
            case "инструментал":
                return "instrumental";
            case "boosted":
                return "bass boosted";
            default:
                return marker;
        }
    }

    private static String stripArtistPrefix(String value) {
        String trimmed = value.trim();
        int bestPos = -1;
        int bestLen = 0;
        for (String sep : TITLE_SEPARATORS) {
            int idx = trimmed.lastIndexOf(sep);
            while (idx > 0) {
                String tail = trimmed.substring(idx + sep.length()).trim();
                if (!NON_WORD.matcher(tail).replaceAll("").isEmpty()) {
                    if (idx > bestPos) {
                        bestPos = idx;
                        bestLen = sep.length();
                    }
                    break;
                }
                // Trailing separator left behind after stripping noise ("Artist - Title - "): keep looking left.
                idx = trimmed.lastIndexOf(sep, idx - 1);
            }
        }
        return bestPos > 0 ? trimmed.substring(bestPos + bestLen) : trimmed;
    }

    /** Slowed, sped up, remixed and similar: another speed changes the duration. */
    static boolean isEdited(String title) {
        String value = title == null ? "" : NOISE.matcher(title.toLowerCase(Locale.ROOT)).replaceAll(" ");
        return EDIT_MARKERS.matcher(value).find() || SPEED.matcher(value).find();
    }
}
