package app.revanced.extension.soundcloud.debug;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.revanced.extension.soundcloud.shared.AtomicFiles;

/**
 * The reports waiting to be sent, one text file each in the app's own no-backup folder
 * ({@code no_backup/error-reports}: a report is not worth restoring on another phone):
 * a small header of metadata, then the report itself. No Android, only files, so it is tested on the computer.
 * <p>
 * The state of a report (how many tries, when the next one) lives in its name, so a retry is a rename of a big file,
 * not a rewrite:
 * <pre>{@code r-<created>-<tries>-<next try>-<tag>.txt}</pre>
 * A report being sent is renamed to the same name with {@code .sending} at the end: two processes (the app and the
 * diagnostic one the recovery screen runs in) never send the same one, and a process that dies mid-send is recovered
 * after a while.
 */
final class ReportQueue {
    private static final String MAGIC = "arsound-report 1";
    private static final String SEPARATOR = "----";
    private static final String PREFIX = "r-";
    private static final String SENDING = ".sending";
    private static final String COMMENT = ".comment";
    private static final String DRAFT_PREFIX = "draft-";
    private static final int MAX_COMMENT = 2000;

    private final File directory;

    ReportQueue(File directory) {
        this.directory = directory;
    }

    File directory() {
        return directory;
    }

    /** One report of the queue. */
    static final class Entry {
        final File file;
        final long created;
        final int attempts;
        final long nextAt;
        final String tag;

        Entry(File file, long created, int attempts, long nextAt, String tag) {
            this.file = file;
            this.created = created;
            this.attempts = attempts;
            this.nextAt = nextAt;
            this.tag = tag;
        }

        boolean isSending() {
            return file.getName().endsWith(SENDING);
        }

        /** The file without {@code .sending}: the report itself. */
        File baseFile() {
            if (!isSending()) return file;
            String name = file.getName();
            return new File(file.getParentFile(), name.substring(0, name.length() - SENDING.length()));
        }

        File commentFile() {
            // Keep the original sidecar name, including for reports retried by older versions.
            return new File(file.getParentFile(), name(created, 0, 0, tag) + COMMENT);
        }

        String comment() {
            File comment = commentFile();
            if (!comment.isFile()) return "";
            try {
                String text = readText(comment).trim();
                String decoded = URLDecoder.decode(text, "UTF-8");
                return decoded.length() > MAX_COMMENT ? decoded.substring(0, MAX_COMMENT) : decoded;
            } catch (Exception ex) {
                return "";
            }
        }

        /** Takes the report for sending; null if another process took it first. */
        File claim() {
            if (isSending()) return null;
            File claimed = new File(file.getPath() + SENDING);
            if (!file.renameTo(claimed)) return null;
            //noinspection ResultOfMethodCallIgnored
            claimed.setLastModified(System.currentTimeMillis());
            return claimed;
        }

        /** The report reached the server: it and its comment go. */
        void sent(File claimed) {
            //noinspection ResultOfMethodCallIgnored
            claimed.delete();
            //noinspection ResultOfMethodCallIgnored
            commentFile().delete();
        }

        /** Puts a claimed report back with its new state; a failed rename leaves it claimed and it is recovered later. */
        void retry(File claimed, int attempts, long nextAt) {
            File target = new File(file.getParentFile(), name(created, attempts, nextAt, tag));
            //noinspection ResultOfMethodCallIgnored
            claimed.renameTo(target);
        }

        /**
         * Shortens a report the server refused as too large to half of its text, at a line break. Streamed:
         * a report can be tens of megabytes and is not held in memory.
         *
         * @return False when it is already too short to cut, or the file could not be written.
         */
        boolean cutInHalf(File claimed) {
            File temporary = new File(claimed.getParentFile(), claimed.getName() + ".tmp");
            try {
                long header = 0;
                try (InputStream in = new FileInputStream(claimed)) {
                    StringBuilder line = new StringBuilder();
                    int value;
                    while ((value = in.read()) >= 0) {
                        header++;
                        if (value == '\n') {
                            if ("----".contentEquals(line)) break;
                            line.setLength(0);
                        } else {
                            line.append((char) value);
                        }
                    }
                }
                final long body = claimed.length() - header;
                if (header <= 0 || body < 256 * 1024) return false;
                final long keep = header + body / 2;
                long lastNewline = header;
                try (InputStream in = new FileInputStream(claimed);
                     OutputStream out = new FileOutputStream(temporary)) {
                    byte[] buffer = new byte[8192];
                    long written = 0;
                    int count;
                    while (written < keep && (count = in.read(buffer, 0, (int) Math.min(buffer.length, keep - written))) > 0) {
                        for (int i = 0; i < count; i++) {
                            if (buffer[i] == '\n') lastNewline = written + i + 1;
                        }
                        out.write(buffer, 0, count);
                        written += count;
                    }
                }
                if (lastNewline <= header) {
                    // No line break to cut at: nothing to send.
                    //noinspection ResultOfMethodCallIgnored
                    temporary.delete();
                    return false;
                }
                try (RandomAccessFile file = new RandomAccessFile(temporary, "rw")) {
                    file.setLength(lastNewline);
                    file.seek(lastNewline);
                    file.write("\n[cut: the report was too large and is shortened]\n"
                            .getBytes(StandardCharsets.UTF_8));
                }
                // The file is ours alone (claimed), and the smaller one takes its place in one step.
                AtomicFiles.replace(temporary, claimed);
                return true;
            } catch (Exception ex) {
                //noinspection ResultOfMethodCallIgnored
                temporary.delete();
                return false;
            }
        }
    }

    /**
     * Parses a queue file name.
     *
     * @return The entry, or null for anything else in the folder (a draft, a comment, a stamp).
     */
    static Entry parse(File file) {
        String name = file.getName();
        if (!name.startsWith(PREFIX)) return null;
        if (name.endsWith(SENDING)) name = name.substring(0, name.length() - SENDING.length());
        if (!name.endsWith(".txt")) return null;
        String[] parts = name.substring(PREFIX.length(), name.length() - ".txt".length()).split("-");
        if (parts.length != 4) return null;
        try {
            return new Entry(file, Long.parseLong(parts[0]), Integer.parseInt(parts[1]),
                    Long.parseLong(parts[2]), parts[3]);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static String name(long created, int attempts, long nextAt, String tag) {
        return PREFIX + created + "-" + attempts + "-" + nextAt + "-" + tag + ".txt";
    }

    /** A new empty file for a report that is put together now; it is not in the queue until it is published. */
    File newDraft() throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Could not make " + directory);
        return File.createTempFile(DRAFT_PREFIX, ".txt", directory);
    }

    /** True when a report with this tag is in the queue (or is being sent): the same crash is queued once. */
    boolean hasTag(String tag) {
        File[] files = directory.listFiles();
        if (files == null) return false;
        for (File file : files) {
            Entry entry = parse(file);
            if (entry != null && entry.tag.equals(tag)) return true;
        }
        return false;
    }

    /**
     * Puts a finished draft into the queue.
     *
     * @param comment The user's comment, may be empty.
     * @param tag A short name of this report, see {@link #hasTag}.
     * @return The entry, or the one already queued with this tag.
     */
    Entry publish(File draft, String comment, String tag) throws IOException {
        File[] queued = directory.listFiles();
        if (queued != null) {
            for (File file : queued) {
                Entry existing = parse(file);
                if (existing != null && existing.tag.equals(tag)) {
                    //noinspection ResultOfMethodCallIgnored
                    draft.delete();
                    return existing;
                }
            }
        }
        File target = new File(directory, name(System.currentTimeMillis(), 0, 0, tag));
        AtomicFiles.replace(draft, target);
        writeComment(target, comment);
        return parse(target);
    }

    private static void writeComment(File report, String comment) throws IOException {
        if (comment == null || comment.isEmpty()) return;
        String text = comment.length() > MAX_COMMENT ? comment.substring(0, MAX_COMMENT) : comment;
        byte[] encoded = URLEncoder.encode(text, "UTF-8").getBytes(StandardCharsets.UTF_8);
        AtomicFiles.write(new File(report.getPath() + COMMENT + ".tmp"),
                new File(report.getPath() + COMMENT), encoded);
    }

    /** The reports waiting, oldest first. A report being sent by another process is left out. */
    List<Entry> entries() {
        return entries(false);
    }

    List<Entry> entries(boolean includeSending) {
        File[] files = directory.listFiles();
        List<Entry> entries = new ArrayList<>();
        if (files == null) return entries;
        for (File file : files) {
            Entry entry = parse(file);
            if (entry != null && (includeSending || !entry.isSending())) entries.add(entry);
        }
        Collections.sort(entries, (first, second) -> first.created != second.created
                ? Long.compare(first.created, second.created)
                : first.file.getName().compareTo(second.file.getName()));
        return entries;
    }

    int count() {
        return entries().size();
    }

    /**
     * Reports claimed by a process that died mid-send are put back: their claim is older than
     * {@code olderThanMs} (the claim sets the file's time to now).
     * @return The earliest remaining claim deadline, or zero when none remain.
     */
    long recoverStale(long now, long olderThanMs) {
        File[] files = directory.listFiles();
        if (files == null) return 0;
        long next = 0;
        for (File file : files) {
            Entry entry = parse(file);
            if (entry == null || !entry.isSending()) continue;
            long deadline = file.lastModified() + olderThanMs;
            if (deadline <= now) {
                File target = new File(directory, name(entry.created, entry.attempts, now, entry.tag));
                if (file.renameTo(target) || !file.exists()) continue;
                deadline = now + olderThanMs;
            }
            if (next == 0 || deadline < next) next = deadline;
        }
        return next;
    }

    /** Drafts of dialogs that were left (the app closed while one was open) are removed. */
    void deleteDraftsOlderThan(long olderThanMs) {
        File[] files = directory.listFiles();
        if (files == null) return;
        long now = System.currentTimeMillis();
        for (File file : files) {
            if (!file.getName().startsWith(DRAFT_PREFIX)) continue;
            if (now - file.lastModified() > olderThanMs) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    /** Removes every report, draft and comment, and what remembers a crash waiting to be reported. */
    void deleteAll() {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (name.startsWith(PREFIX) || name.startsWith(DRAFT_PREFIX)
                    || name.equals(UptimeQueue.RETRY_STATE) || name.equals(ErrorReports.CRASH_SEEN)) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    static Map<String, String> readMetadata(File file) {
        Map<String, String> metadata = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            if (!MAGIC.equals(reader.readLine())) return metadata;
            String line;
            while ((line = reader.readLine()) != null) {
                if (SEPARATOR.equals(line)) break;
                int equals = line.indexOf('=');
                if (equals > 0) metadata.put(line.substring(0, equals), line.substring(equals + 1));
            }
        } catch (Exception ignored) {
            // An unreadable header is no metadata: the sender still tries the body.
        }
        return metadata;
    }

    /** Where the body starts in the bytes of a report: past the header and its separator line. */
    static int bodyStart(byte[] all) {
        int lineStart = 0;
        for (int index = 0; index < all.length; index++) {
            if (all[index] != '\n') continue;
            String line = new String(all, lineStart, index - lineStart, StandardCharsets.UTF_8);
            lineStart = index + 1;
            if (SEPARATOR.equals(line)) return lineStart;
        }
        return 0;
    }

    static byte[] readBytes(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = in.read(buffer)) > 0) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    private static String readText(File file) throws IOException {
        return new String(readBytes(file), StandardCharsets.UTF_8);
    }

    /** Starts a report file: the magic line and the metadata, then the separator the body follows. */
    static void writeHeader(OutputStream out, Map<String, String> metadata) throws IOException {
        StringBuilder header = new StringBuilder(MAGIC).append('\n');
        for (Map.Entry<String, String> value : metadata.entrySet()) {
            header.append(value.getKey()).append('=').append(oneLine(value.getValue())).append('\n');
        }
        header.append(SEPARATOR).append('\n');
        out.write(header.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String oneLine(String value) {
        return value == null ? "" : value.replace('\r', ' ').replace('\n', ' ');
    }
}
