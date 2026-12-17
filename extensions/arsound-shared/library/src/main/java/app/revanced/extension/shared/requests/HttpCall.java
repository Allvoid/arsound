package app.revanced.extension.shared.requests;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * One HTTP request of the app: timeouts, headers, an optional body, the answer read with a limit, and the
 * connection closed on every path (success, error status, timeout, exception). The retries and what a status
 * means stay with the caller.
 */
public final class HttpCall {
    /** The most an answer may be: pages and lists are far less, and a runaway answer must not fill the memory. */
    public static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    /** The answer: the status and the body (the error body for a failure), empty when there was none. */
    public static final class Answer {
        public final int code;
        public final String body;

        Answer(int code, String body) {
            this.code = code;
            this.body = body;
        }

        public boolean ok() {
            return code / 100 == 2;
        }

        @Override
        public String toString() {
            return "HTTP " + code + " (" + body.length() + " chars)";
        }
    }

    private HttpCall() {
    }

    /**
     * @param method          "GET", "POST", ...
     * @param headers         may be null.
     * @param body            null for no body.
     * @param followRedirects false keeps the request (and its cookies and headers) to the address it was made for.
     */
    public static Answer send(String url, String method, Map<String, String> headers, byte[] body,
                              int connectTimeoutMs, int readTimeoutMs, boolean followRedirects) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(connectTimeoutMs);
            connection.setReadTimeout(readTimeoutMs);
            connection.setRequestMethod(method);
            connection.setInstanceFollowRedirects(followRedirects);
            if (headers != null) {
                for (Map.Entry<String, String> header : headers.entrySet()) {
                    connection.setRequestProperty(header.getKey(), header.getValue());
                }
            }
            if (body != null) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body);
                }
            }
            final int code = connection.getResponseCode();
            final InputStream stream = code / 100 == 2 ? connection.getInputStream() : connection.getErrorStream();
            String text = "";
            if (stream != null) {
                try (InputStream input = stream) {
                    ByteArrayOutputStream read = new ByteArrayOutputStream();
                    byte[] buffer = new byte[16 * 1024];
                    int count;
                    while ((count = input.read(buffer)) > 0) {
                        read.write(buffer, 0, count);
                        if (read.size() > MAX_BODY_BYTES) {
                            throw new IOException("The answer is longer than " + MAX_BODY_BYTES + " bytes");
                        }
                    }
                    text = read.toString(StandardCharsets.UTF_8.name());
                }
            }
            return new Answer(code, text);
        } finally {
            connection.disconnect();
        }
    }

    /** A plain GET of text. */
    public static Answer get(String url, int timeoutMs) throws IOException {
        return send(url, "GET", null, null, timeoutMs, timeoutMs, true);
    }
}
