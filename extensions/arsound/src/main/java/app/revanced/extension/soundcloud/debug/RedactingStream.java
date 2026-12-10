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
 * hidden by {@link Masks}. A line longer than {@link #MAX_LINE_BYTES} is cut into parts so the memory stays bounded
 * too.
 * <p>
 * Pure, no Android: tested on the computer.
 */
final class RedactingStream extends OutputStream {
    interface Redactor {
        String redact(String line);
    }

    /** A line longer than this is redacted and written in parts. */
    private static final int MAX_LINE_BYTES = 64 * 1024;

    private final OutputStream out;
    private final Redactor redactor;
    private final long maxBytes;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private long written;
    private boolean cut;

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
        if (value == '\n') {
            flushLine(true);
            return;
        }
        line.write(value);
        if (line.size() >= MAX_LINE_BYTES) flushLine(false);
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        int start = offset;
        int end = offset + length;
        for (int index = offset; index < end; index++) {
            if (bytes[index] == '\n') {
                line.write(bytes, start, index - start);
                flushLine(true);
                start = index + 1;
            } else if (line.size() + (index - start) + 1 >= MAX_LINE_BYTES) {
                line.write(bytes, start, index - start + 1);
                flushLine(false);
                start = index + 1;
            }
        }
        line.write(bytes, start, end - start);
    }

    /** Writes the last line, which may have no line break, and flushes. */
    void finish() throws IOException {
        if (line.size() > 0) flushLine(true);
        out.flush();
    }

    /** @param complete True when the line ended (a line break is added), false when it is only a part of one. */
    private void flushLine(boolean complete) throws IOException {
        String text = new String(line.toByteArray(), StandardCharsets.UTF_8);
        line.reset();
        writeRedacted(complete ? text + "\n" : text);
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
