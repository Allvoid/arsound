package app.revanced.extension.soundcloud.debug;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * One report over the network: a POST with the gzip body and the metadata in headers, then the answer read the
 * same way whatever it is (the code says what happened, the body is for a person reading the log).
 * <p>
 * Plain {@link HttpURLConnection}, no Android and no OkHttp: the OkHttp clients of SoundCloud are patched by the
 * region guard and the power saving, and a report to the developer's own server must not depend on them. A test runs
 * this against a local server on the computer.
 */
final class ReportPost {
    /** The answer of the receiver. */
    static final class Answer {
        final int code;
        /** How long the server asked to wait (429), in milliseconds; 0 when it did not say. */
        final long retryAfterMs;
        final String body;

        Answer(int code, long retryAfterMs, String body) {
            this.code = code;
            this.retryAfterMs = retryAfterMs;
            this.body = body;
        }

        @Override
        public String toString() {
            return code + (body.isEmpty() ? "" : " " + body);
        }
    }

    /** The answer of the receiver is a short JSON; a captive portal or a proxy could send anything. */
    private static final int MAX_ANSWER_BYTES = 64 * 1024;

    private ReportPost() {
    }

    static final class Cancellation {
        volatile boolean cancelled;
        volatile HttpURLConnection connection;

        void cancel() {
            cancelled = true;
            HttpURLConnection current = connection;
            if (current != null) current.disconnect();
        }
    }

    static Answer send(String url, Map<String, String> headers, byte[] body,
                       int connectTimeoutMs, int readTimeoutMs) throws IOException {
        return send(url, headers, body, connectTimeoutMs, readTimeoutMs, null);
    }

    static Answer send(String url, Map<String, String> headers, byte[] body,
                       int connectTimeoutMs, int readTimeoutMs, Cancellation cancellation) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            if (cancellation != null) {
                cancellation.connection = connection;
                if (cancellation.cancelled) throw new IOException("Upload cancelled");
            }
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setConnectTimeout(connectTimeoutMs);
            connection.setReadTimeout(readTimeoutMs);
            connection.setFixedLengthStreamingMode(body.length);
            for (Map.Entry<String, String> header : headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            int code = connection.getResponseCode();
            long retryAfter = retryAfterMs(connection.getHeaderField("Retry-After"));
            InputStream answer = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            return new Answer(code, retryAfter, answer == null ? "" : read(answer));
        } finally {
            if (cancellation != null) cancellation.connection = null;
            connection.disconnect();
        }
    }

    /** {@code Retry-After} is seconds here (or absent); an HTTP date is left to the default pause. */
    private static long retryAfterMs(String value) {
        if (value == null) return 0;
        try {
            long seconds = Long.parseLong(value.trim());
            return Math.max(0, Math.min(seconds * 1000, 24L * 60 * 60 * 1000));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String read(InputStream stream) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) > 0) {
                out.write(buffer, 0, count);
                if (out.size() >= MAX_ANSWER_BYTES) break;
            }
            return new String(out.toByteArray(), "UTF-8");
        }
    }
}
