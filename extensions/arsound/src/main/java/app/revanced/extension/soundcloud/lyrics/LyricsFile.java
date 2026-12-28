package app.revanced.extension.soundcloud.lyrics;

import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/** Reads the timing and text fields of LRCLIB Lyricsfiles from a YAML document. */
final class LyricsFile {
    /** A file bigger than this is refused: no song's words take more, and the whole file is held in memory. */
    static final int MAX_CHARS = 512 * 1024;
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

    /** The picker accepts timestamped LRC as well as LRCLIB's YAML format. */
    static Result parseImport(String text, long durationMs) throws Refused {
        if (text == null || text.isEmpty() || text.length() > MAX_CHARS) return parse(text, durationMs);
        String document = text.charAt(0) == '\uFEFF' ? text.substring(1) : text;
        if (document.trim().startsWith("[")) {
            Lyrics lrc = LrcParser.parseSynced(document);
            if (lrc == null) throw new Refused(Failure.NOT_LYRICSFILE);
            if (durationMs > 0 && lrc.times[lrc.times.length - 1] - durationMs > END_SLACK_MS) {
                throw new Refused(Failure.OTHER_VERSION);
            }
            return new Result(lrc.lines, lrc.times, String.join("\n", lrc.lines), "", "", false);
        }
        return parse(document, durationMs);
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
        String document = text.charAt(0) == '\uFEFF' ? text.substring(1) : text;
        Node root;
        try {
            LoaderOptions options = new LoaderOptions();
            options.setCodePointLimit(MAX_CHARS);
            root = new Yaml(new SafeConstructor(options)).compose(new StringReader(document));
        } catch (YAMLException ex) {
            throw new Refused(Failure.NOT_LYRICSFILE);
        }
        if (root == null) throw new Refused(Failure.EMPTY);
        Map<String, Node> fields = fieldsOf(root);
        if (fields.containsKey("version")) {
            String version = scalar(fields.get("version"));
            if (!version.equals("1") && !version.startsWith("1.")) throw new Refused(Failure.UNSUPPORTED_VERSION);
        }
        Map<String, Node> metadata = fieldsOf(fields.get("metadata"));
        if ("true".equalsIgnoreCase(scalar(metadata.get("instrumental")))) throw new Refused(Failure.INSTRUMENTAL);
        Node entryNode = fields.get("lines");
        if (entryNode instanceof ScalarNode && Tag.NULL.equals(entryNode.getTag())) throw new Refused(Failure.NO_LINES);
        if (!(entryNode instanceof SequenceNode)) throw new Refused(Failure.NOT_LYRICSFILE);
        List<Node> entries = ((SequenceNode) entryNode).getValue();
        String[] lines = new String[entries.size()];
        long[] times = new long[entries.size()];
        boolean hasText = false;
        boolean wordLevel = false;
        long previous = -1;
        for (int i = 0; i < entries.size(); i++) {
            Map<String, Node> entry = fieldsOf(entries.get(i));
            long time = millis(entry.get("start_ms"));
            if (time < 0 || time < previous) throw new Refused(Failure.BAD_TIMES);
            previous = times[i] = time;
            lines[i] = scalar(entry.get("text"));
            hasText |= !lines[i].trim().isEmpty();
            wordLevel |= entry.containsKey("words");
        }
        if (!hasText) throw new Refused(Failure.NO_LINES);
        long fileDuration = millis(metadata.get("duration_ms"));
        if (durationMs > 0 && (previous - durationMs > END_SLACK_MS ||
                fileDuration > 0 && Math.abs(fileDuration - durationMs) > Math.max(fileDuration, durationMs) * VERSION_SLACK)) {
            throw new Refused(Failure.OTHER_VERSION);
        }
        String plain = scalar(fields.get("plain")).trim();
        if (plain.isEmpty()) plain = String.join("\n", lines);
        return new Result(lines, times, plain, scalar(metadata.get("title")), scalar(metadata.get("artist")), wordLevel);
    }

    private static Map<String, Node> fieldsOf(Node node) throws Refused {
        Map<String, Node> fields = new LinkedHashMap<>();
        if (!(node instanceof MappingNode)) return fields;
        for (NodeTuple pair : ((MappingNode) node).getValue()) {
            String key = scalar(pair.getKeyNode());
            if (fields.put(key, pair.getValueNode()) != null) throw new Refused(Failure.NOT_LYRICSFILE);
        }
        return fields;
    }

    private static String scalar(Node node) {
        return node instanceof ScalarNode && !Tag.NULL.equals(node.getTag()) ? ((ScalarNode) node).getValue() : "";
    }

    private static long millis(Node node) {
        String value = scalar(node);
        if (!value.matches("[+-]?[0-9]+(?:\\.[0-9]+)?")) return -1;
        try {
            return new BigDecimal(value).setScale(0, RoundingMode.DOWN).longValueExact();
        } catch (ArithmeticException ex) {
            return -1;
        }
    }
}
