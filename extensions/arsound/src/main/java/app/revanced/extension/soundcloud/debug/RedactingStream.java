package app.revanced.extension.soundcloud.debug;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Writes text line by line through a redactor, and stops at a size limit with a line saying so: the report of a
 * crash can hold a day of the playback log, but what is kept in the queue and sent must stay bounded.
 * <p>
 * One line at a time matters: {@link SecretRedactor} hides a cookie to the end of its line, and the account name is
 * hidden by {@link Masks}. Oversized lines are discarded whole so a fragment cannot escape redaction.
 * <p>
 * Pure, no Android: tested on the computer.
 */
final class RedactingStream extends OutputStream {
    interface Redactor {
        String redact(String line);
    }

    /** A line longer than this is skipped. */
    private static final int MAX_LINE_BYTES = 64 * 1024;

    private final OutputStream out;
    private final Redactor redactor;
    private final long maxBytes;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private long written;
    private boolean cut;
    private boolean skipping;

    /**
     * @param maxBytes The most bytes written after redaction, or 0 for no limit.
     */
    RedactingStream(OutputStream out, Redactor redactor, long maxBytes) {
        this.out = out;
        this.redactor = redactor;
        this.maxBytes = maxBytes;
    }

    @Override
    public void write(int value) throws IOException {
        if (cut) return;
        if ((value & 0xff) == '\n') {
            flushLine();
        } else if (!skipping) {
            if (line.size() == MAX_LINE_BYTES) skipping = true;
            else line.write(value);
        }
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        int end = offset + length;
        while (!cut && offset < end) {
            int start = offset;
            while (offset < end && bytes[offset] != '\n') offset++;
            int count = offset - start;
            if (count > MAX_LINE_BYTES - line.size()) skipping = true;
            if (!skipping) line.write(bytes, start, count);
            if (offset < end) {
                flushLine();
                offset++;
            }
        }
    }

    /** Writes the last line, which may have no line break, and flushes. */
    void finish() throws IOException {
        if (skipping || line.size() > 0) flushLine();
        out.flush();
    }

    private void flushLine() throws IOException {
        String text = skipping ? "[skipped: line longer than 64 KiB]" : line.toString("UTF-8");
        line.reset();
        skipping = false;
        writeRedacted(text + "\n");
    }

    private void writeRedacted(String text) throws IOException {
        if (cut) return;
        byte[] bytes = redactor.redact(text).getBytes(StandardCharsets.UTF_8);
        if (maxBytes > 0 && written + bytes.length > maxBytes) {
            cut = true;
            byte[] note = ("[cut: the report is longer than " + (maxBytes / (1024 * 1024)) + " MB]\n")
                    .getBytes(StandardCharsets.UTF_8);
            out.write(note);
            written += note.length;
            return;
        }
        out.write(bytes);
        written += bytes.length;
    }
}
