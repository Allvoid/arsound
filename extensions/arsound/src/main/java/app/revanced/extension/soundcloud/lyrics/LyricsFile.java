package app.revanced.extension.soundcloud.lyrics;

import java.util.ArrayList;
import java.util.List;

/**
 * LRCLIB's Lyricsfile: a YAML document with the words of one song and the moment each line starts. The page can import
 * one from a file the user picked (LRCLIB puts it in every lyrics record as {@code lyricsfile}); the lines and times are
 * then exactly the file's, not a guess of {@link LyricsAligner}.
 * <p>
 * Only the shape LRCLIB publishes is read, plus what a hand-written file of that shape may reasonably hold: a
 * {@code version}, the {@code metadata} of the song, {@code lines} of {@code text} with {@code start_ms} (optionally
 * {@code end_ms} and per-word {@code words}), and the optional {@code plain} block. Word timings are noted for the log
 * but not used: the page follows lines. A general YAML reader is not used on purpose: the file comes from the user's
 * phone or from the internet, so the reader is small (no anchors, no tags, no multi-line plain values), reads once,
 * holds nothing but the words, and names what it refuses in {@link Failure}.
 * <p>
 * Read on a background thread by {@code lyrics/LyricsFileImport}; nothing here touches Android, so it is tested in the
 * JVM tests like the rest of the words code.
 */
final class LyricsFile {
    /** A file bigger than this is refused: no song's words take more, and the whole file is held in memory. */
    static final int MAX_CHARS = 512 * 1024;
    /** A song with more lines than this is not a song. */
    static final int MAX_LINES = 2000;
    /** How far the last line may start past the track's end: a file may end with a pause. */
    static final long END_SLACK_MS = 5_000;
    /** Two recordings of one song differ in length a little; a bigger share means another version of it. */
    private static final double VERSION_SLACK = 0.2;

    /** Why a file was not taken; the page says each of these in words. */
    enum Failure {
        /** Nothing in the file. */
        EMPTY,
        /** Bigger than {@link #MAX_CHARS}. */
        TOO_LARGE,
        /** Not a Lyricsfile: no {@code lines} with words. */
        NOT_LYRICSFILE,
        /** A Lyricsfile of a format this version does not know. */
        UNSUPPORTED_VERSION,
        /** More than {@link #MAX_LINES} lines. */
        TOO_MANY_LINES,
        /** {@code lines} without a single line of words. */
        NO_LINES,
        /** A line's start is missing, is not a number, or goes back in time. */
        BAD_TIMES,
        /** The times or the length belong to another recording of the song. */
        OTHER_VERSION,
        /** The song is marked as having no words. */
        INSTRUMENTAL,
        /** The file was read, but the words could not be kept on the phone. */
        NOT_KEPT
    }

    /** A file this reader refuses, with the reason to tell the user. */
    static final class Refused extends Exception {
        final Failure reason;

        Refused(Failure reason) {
            // No message of its own: the page shows the reason in the user's language.
            super(reason.name(), null, false, false);
            this.reason = reason;
        }
    }

    /** What the file holds: the lines as the page shows them, and the song's own facts for the log. */
    static final class Result {
        final String[] lines;
        final long[] times;
        /** The words as one text, for the box that edits them; never null. */
        final String plain;
        final String title;
        final String artist;
        /** Whether the file had timings for single words: kept for the log, the page follows lines. */
        final boolean wordLevel;

        Result(String[] lines, long[] times, String plain, String title, String artist, boolean wordLevel) {
            this.lines = lines;
            this.times = times;
            this.plain = plain;
            this.title = title;
            this.artist = artist;
            this.wordLevel = wordLevel;
        }
    }

    private LyricsFile() {
    }

    /**
     * Reads a Lyricsfile.
     *
     * @param text       The whole file as text.
     * @param durationMs How long the track that plays is; 0 when that is not known. A file made for another recording
     *                   of the song is refused by it: its lines would show at the wrong moments.
     * @throws Refused When the file is not one this reader takes.
     */
    static Result parse(String text, long durationMs) throws Refused {
        if (text == null || text.trim().isEmpty()) throw new Refused(Failure.EMPTY);
        if (text.length() > MAX_CHARS) throw new Refused(Failure.TOO_LARGE);
        List<Line> document = lines(text);
        if (document.isEmpty()) throw new Refused(Failure.EMPTY);

        String version = null;
        String title = "";
        String artist = "";
        long fileDurationMs = 0;
        boolean instrumental = false;
        List<Line> metadata = null;
        List<Line> songLines = null;
        StringBuilder plain = null;

        for (int i = 0; i < document.size(); i++) {
            Line line = document.get(i);
            if (line.blank || line.trimmed.startsWith("#")) continue;
            if (line.indent != 0) continue;
            String key = line.key();
            if (key == null) continue;
            switch (key) {
                case "version":
                    version = line.value();
                    break;
                case "metadata":
                    metadata = block(document, i + 1, false);
                    break;
                case "lines":
                    songLines = block(document, i + 1, true);
                    break;
                case "plain":
                    // The block scalar of the whole words: "|", "|-", ">", ">-" or nothing; the text is what matters.
                    plain = new StringBuilder();
                    i = readPlain(document, i + 1, plain);
                    break;
                default:
                    break;
            }
        }
        // The major number alone: "1", "1.0" and "1.2" are this format, "10" and "2.0" are not. A future format must be
        // refused instead of parsed as this one.
        if (version != null) {
            String major = version.trim();
            int dot = major.indexOf('.');
            if (dot >= 0) major = major.substring(0, dot);
            if (!major.equals("1")) throw new Refused(Failure.UNSUPPORTED_VERSION);
        }
        if (metadata != null) {
            for (Line line : metadata) {
                if (line.blank || line.trimmed.startsWith("#")) continue;
                String key = line.key();
                if (key == null) continue;
                switch (key) {
                    case "title":
                        title = line.value();
                        break;
                    case "artist":
                        artist = line.value();
                        break;
                    case "duration_ms":
                        fileDurationMs = number(line.value(), -1);
                        break;
                    case "instrumental":
                        instrumental = "true".equalsIgnoreCase(line.value());
                        break;
                    default:
                        break;
                }
            }
        }
        if (instrumental) throw new Refused(Failure.INSTRUMENTAL);
        if (songLines == null) throw new Refused(Failure.NOT_LYRICSFILE);

        List<Item> items = items(songLines);
        if (items.isEmpty()) throw new Refused(Failure.NO_LINES);
        if (items.size() > MAX_LINES) throw new Refused(Failure.TOO_MANY_LINES);

        String[] lines = new String[items.size()];
        long[] times = new long[items.size()];
        boolean anyWords = false;
        boolean wordLevel = false;
        long previous = -1;
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            if (item.words) wordLevel = true;
            if (item.start == null) throw new Refused(Failure.BAD_TIMES);
            long start = item.start;
            if (start < 0 || start < previous) throw new Refused(Failure.BAD_TIMES);
            previous = start;
            lines[i] = item.text == null ? "" : item.text;
            times[i] = start;
            if (!lines[i].trim().isEmpty()) anyWords = true;
        }
        if (!anyWords) throw new Refused(Failure.NO_LINES);
        long last = times[times.length - 1];
        if (durationMs > 0 && last > durationMs + END_SLACK_MS) throw new Refused(Failure.OTHER_VERSION);
        if (durationMs > 0 && fileDurationMs > 0 && differs(durationMs, fileDurationMs)) {
            throw new Refused(Failure.OTHER_VERSION);
        }
        String words = plain == null ? "" : plain.toString().trim();
        if (words.isEmpty()) words = joined(lines);
        return new Result(lines, times, words, title, artist, wordLevel);
    }

    /** The lines of one song: the {@code - } markers of {@code lines} and the keys under each. */
    private static List<Item> items(List<Line> block) {
        List<Item> items = new ArrayList<>();
        int markerIndent = -1;
        Item current = null;
        int keyIndent = -1;
        for (Line line : block) {
            if (line.blank || line.trimmed.startsWith("#")) continue;
            if (line.isMarker()) {
                if (markerIndent < 0) markerIndent = line.indent;
                if (line.indent <= markerIndent) {
                    if (current != null) items.add(current);
                    current = new Item();
                    keyIndent = line.indent + 2;
                    String rest = line.trimmed.substring(1).trim();
                    if (!rest.isEmpty()) key(current, rest, line.indent + 2);
                    continue;
                }
                // A sequence deeper than the marker belongs to a key of the line: only "words" has one.
                continue;
            }
            if (current == null) continue;
            String key = line.key();
            if (key == null) continue;
            if ("words".equals(key)) {
                current.words = true;
                continue;
            }
            // The words of that list are deeper than the keys of the line: their keys are not the line's.
            if (line.indent > keyIndent) continue;
            key(current, line.trimmed, line.indent);
        }
        if (current != null) items.add(current);
        return items;
    }

    /** One key of one line of the song. */
    private static void key(Item item, String text, int at) {
        int colon = text.indexOf(':');
        if (colon <= 0) return;
        String key = text.substring(0, colon).trim();
        String value = text.substring(colon + 1).trim();
        switch (key) {
            case "text":
                item.text = value.isEmpty() ? "" : scalar(value);
                break;
            case "start_ms":
                item.start = value.isEmpty() ? null : numberOrNull(value);
                break;
            case "words":
                item.words = true;
                break;
            default:
                break;
        }
    }

    private static final class Item {
        String text;
        Long start;
        boolean words;
    }

    /**
     * The lines that belong to a top-level key: everything indented under it, and, for {@code lines}, also the
     * {@code - } items written flush left as LRCLIB writes them. The lines stop at the next top-level key.
     */
    private static List<Line> block(List<Line> document, int from, boolean markersFlushLeft) {
        List<Line> block = new ArrayList<>();
        for (int i = from; i < document.size(); i++) {
            Line line = document.get(i);
            if (line.blank) {
                block.add(line);
                continue;
            }
            if (line.indent == 0) {
                if (markersFlushLeft && line.isMarker()) {
                    block.add(line);
                    continue;
                }
                break;
            }
            block.add(line);
        }
        return block;
    }

    /** The {@code plain} block: the text after the key, until the document ends or an unindented key starts. */
    private static int readPlain(List<Line> document, int from, StringBuilder plain) {
        int indent = -1;
        for (int i = from; i < document.size(); i++) {
            Line line = document.get(i);
            if (line.blank) {
                plain.append('\n');
                continue;
            }
            if (line.indent == 0 && line.key() != null) return i - 1;
            if (indent < 0) indent = line.indent;
            if (line.indent < indent) {
                // A line shallower than the block's first one is not part of it.
                return i - 1;
            }
            if (plain.length() > 0 && plain.charAt(plain.length() - 1) != '\n') plain.append('\n');
            plain.append(line.text);
        }
        return document.size();
    }

    private static final class Line {
        final int indent;
        final String trimmed;
        /** The line as written, without its indentation: for the {@code plain} block, which keeps its own spaces. */
        final String text;
        final boolean blank;

        Line(String raw) {
            int spaces = 0;
            while (spaces < raw.length() && raw.charAt(spaces) == ' ') spaces++;
            this.indent = spaces;
            this.text = raw.substring(spaces);
            this.trimmed = raw.trim();
            this.blank = trimmed.isEmpty();
        }

        /** Whether this line starts a {@code lines} item. */
        boolean isMarker() {
            return trimmed.startsWith("- ") || "-".equals(trimmed);
        }

        /** The key of a {@code key: value} line; null when the line is not one. */
        String key() {
            int colon = trimmed.indexOf(':');
            if (colon <= 0) return null;
            String key = trimmed.substring(0, colon).trim();
            if (key.isEmpty()) return null;
            for (int i = 0; i < key.length(); i++) {
                char c = key.charAt(i);
                boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                        || c == '_' || c == '-';
                if (!allowed) return null;
            }
            return key;
        }

        /** The value of a {@code key: value} line, as written after the colon. */
        String value() {
            int colon = trimmed.indexOf(':');
            String value = colon < 0 ? "" : trimmed.substring(colon + 1).trim();
            return value.isEmpty() ? "" : scalar(value);
        }
    }

    private static boolean differs(long trackMs, long fileMs) {
        long larger = Math.max(trackMs, fileMs);
        return larger - Math.min(trackMs, fileMs) > larger * VERSION_SLACK;
    }

    /** The lines as one text, the way the box that edits the words shows them. An empty line is a gap. */
    private static String joined(String[] lines) {
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            if (text.length() > 0) text.append('\n');
            text.append(line);
        }
        return text.toString();
    }

    /** The value of a key as text: quoted with '' or "" (YAML's two ways), or as it stands. */
    static String scalar(String value) {
        String text = value.trim();
        if (text.length() >= 2 && text.charAt(0) == '\'' && text.charAt(text.length() - 1) == '\'') {
            return text.substring(1, text.length() - 1).replace("''", "'");
        }
        if (text.length() >= 2 && text.charAt(0) == '"' && text.charAt(text.length() - 1) == '"') {
            return unescape(text.substring(1, text.length() - 1));
        }
        // A "|" or ">" after a key is the marker of a block: the text follows on the next lines.
        if ("|".equals(text) || ">".equals(text) || "|-".equals(text) || ">-".equals(text)
                || "|+".equals(text) || ">+".equals(text)) {
            return "";
        }
        return text;
    }

    /** What a double-quoted YAML text holds: the escapes LRCLIB writes, and the letter itself for anything else. */
    private static String unescape(String value) {
        StringBuilder text = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\' || i + 1 >= value.length()) {
                text.append(c);
                continue;
            }
            char next = value.charAt(++i);
            switch (next) {
                case 'n':
                    text.append('\n');
                    break;
                case 't':
                    text.append('\t');
                    break;
                case 'r':
                    text.append('\r');
                    break;
                case '"':
                    text.append('"');
                    break;
                case '\\':
                    text.append('\\');
                    break;
                case '/':
                    text.append('/');
                    break;
                case 'u':
                    if (i + 4 < value.length()) {
                        try {
                            text.append((char) Integer.parseInt(value.substring(i + 1, i + 5), 16));
                            i += 4;
                        } catch (NumberFormatException ex) {
                            text.append("\\u");
                        }
                    } else {
                        text.append("\\u");
                    }
                    break;
                default:
                    text.append(next);
                    break;
            }
        }
        return text.toString();
    }

    /** A number of the file; -1 when what stands there is not one. */
    static long number(String value, long fallback) {
        String clean = scalar(value);
        if (clean.isEmpty()) return fallback;
        try {
            return Long.parseLong(clean);
        } catch (NumberFormatException ex) {
            try {
                double number = Double.parseDouble(clean);
                if (Double.isNaN(number) || Double.isInfinite(number)) return fallback;
                return (long) number;
            } catch (NumberFormatException ex2) {
                return fallback;
            }
        }
    }

    private static Long numberOrNull(String value) {
        long number = number(value, -1);
        return number < 0 ? null : number;
    }

    /** The document's lines without the byte order mark and with every kind of line ending made one. */
    private static List<Line> lines(String text) {
        String document = text.startsWith("\uFEFF") ? text.substring(1) : text;
        document = document.replace("\r\n", "\n").replace('\r', '\n');
        List<Line> lines = new ArrayList<>();
        for (String raw : document.split("\n", -1)) lines.add(new Line(raw));
        return lines;
    }
}
