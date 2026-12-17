package app.revanced.extension.soundcloud.transfer;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import app.revanced.extension.shared.requests.HttpCall;

/** The POST requests of the VK and YouTube Music sources: tried three times, "Stop" honoured between the tries. */
final class SourceHttp {
    /** The service answered with an error status that a new try does not change. */
    static final class StatusException extends IOException {
        final int code;

        StatusException(int code, String url) {
            super("HTTP " + code + " for " + url);
            this.code = code;
        }
    }

    private SourceHttp() {
    }

    /** The body of a 200 answer. */
    static String post(String url, Map<String, String> headers, String contentType, String body) throws IOException {
        IOException failure = null;
        Map<String, String> withType = new java.util.HashMap<>(headers);
        withType.put("Content-Type", contentType);
        for (int attempt = 0; attempt < 3; attempt++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Transfer stopped");
            if (attempt > 0) pause(attempt * 1_500L);
            try {
                // The shared request; no redirect is followed: it would carry the session's cookies and headers
                // to wherever it leads.
                HttpCall.Answer answer = HttpCall.send(url, "POST", withType, body.getBytes(StandardCharsets.UTF_8),
                        10_000, 20_000, false);
                if (answer.code == 200) return answer.body;
                if (answer.code >= 300 && answer.code < 400) throw new StatusException(answer.code, url);
                if (answer.code >= 400 && answer.code < 500 && answer.code != 408 && answer.code != 429) {
                    throw new StatusException(answer.code, url);
                }
                failure = new IOException("HTTP " + answer.code + " for " + url);
            } catch (StatusException ex) {
                throw ex;
            } catch (IOException ex) {
                if (ex instanceof InterruptedIOException && Thread.currentThread().isInterrupted()) throw ex;
                failure = ex;
            }
        }
        throw failure;
    }

    static void pause(long ms) throws InterruptedIOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Stopped");
        }
    }
}
