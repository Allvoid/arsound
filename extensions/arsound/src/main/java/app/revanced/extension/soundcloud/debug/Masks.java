package app.revanced.extension.soundcloud.debug;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hides given words in a text, before a report leaves the phone: the name and the e-mail of the account.
 * <p>
 * Pure, no Android: tested on the computer. The words are matched whole, in any case, longest first, so a full
 * account name is hidden before its shorter part.
 */
final class Masks {
    /** Shorter words are kept: a two-letter name would hide ordinary words of the log. */
    private static final int MIN_LENGTH = 3;
    /** The last pattern built: the words change when the account does, not from line to line of a log. */
    private static String cachedKey;
    private static Pattern cachedPattern;

    private Masks() {
    }

    static String mask(String text, Collection<String> values, String replacement) {
        if (text == null || text.isEmpty()) return text;
        List<String> sorted = new ArrayList<>();
        for (String value : values) {
            if (value == null) continue;
            String trimmed = value.trim();
            if (trimmed.length() < MIN_LENGTH || sorted.contains(trimmed)) continue;
            sorted.add(trimmed);
        }
        if (sorted.isEmpty()) return text;
        sorted.sort((first, second) -> second.length() - first.length());
        return patternFor(sorted).matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
    }

    private static Pattern patternFor(List<String> sorted) {
        final String key = String.join("\u0000", sorted);  // sorted and without repeats: the same words give the same key
        synchronized (Masks.class) {
            if (key.equals(cachedKey) && cachedPattern != null) return cachedPattern;
            StringBuilder alternation = new StringBuilder();
            for (String value : sorted) {
                if (alternation.length() > 0) alternation.append('|');
                alternation.append(Pattern.quote(value));
            }
            cachedPattern = Pattern.compile(alternation.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            cachedKey = key;
            return cachedPattern;
        }
    }
}
