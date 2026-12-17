package app.revanced.extension.soundcloud.network;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Reads the body of an HTTP answer as text. */
public final class StreamText {
    private static final int BUFFER_BYTES = 16 * 1024;

    private StreamText() {
    }

    /** The most a text answer may be: a page or a list is far less, and a runaway answer must not fill the memory. */
    static final int MAX_BYTES = 16 * 1024 * 1024;

    /** Reads the stream to its end as UTF-8, at most {@link #MAX_BYTES}. The caller closes it. */
    public static String readUtf8(InputStream input) throws IOException {
        return readUtf8(input, MAX_BYTES);
    }

    /** Reads the stream to its end as UTF-8, at most {@code maxBytes}. The caller closes it. */
    public static String readUtf8(InputStream input, int maxBytes) throws IOException {
        // Decoded as it comes into one builder: the bytes, their copy and the text were three copies at once.
        java.io.Reader reader = new java.io.InputStreamReader(input, StandardCharsets.UTF_8);
        StringBuilder text = new StringBuilder();
        char[] buffer = new char[BUFFER_BYTES];
        int read;
        while ((read = reader.read(buffer)) != -1) {
            text.append(buffer, 0, read);
            if (text.length() > maxBytes) throw new IOException("The answer is longer than " + maxBytes + " characters");
        }
        return text.toString();
    }

    /** Reads the stream to its end, at most {@code maxBytes} (a picture or a file). The caller closes it. */
    public static byte[] readBytes(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[BUFFER_BYTES];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
            if (output.size() > maxBytes) throw new IOException("The answer is longer than " + maxBytes + " bytes");
        }
        return output.toByteArray();
    }
}
