package app.revanced.extension.soundcloud.debug;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import app.revanced.extension.shared.Logger;

/**
 * Sends the queued reports one by one, oldest first, and decides what each answer means:
 * 201 the report is accepted and goes; 429 wait as the server says; 403 the app key is wrong, so wait a day for an
 * update; 413 the report is too large, so it is cut in half and tried again; 5xx and no network - an exponential
 * pause; any other 4xx - the report itself is wrong and is dropped.
 */
final class ReportSender {
    private static final int CONNECT_TIMEOUT_MS = 30_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final long RETRY_MIN_MS = 60_000;
    private static final long RETRY_MAX_MS = 6L * 60 * 60 * 1000;
    private static final long BAD_KEY_PAUSE_MS = 24L * 60 * 60 * 1000;
    private static final long DEFAULT_WAIT_MS = 15 * 60 * 1000;
    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    /** A report claimed longer ago than this belongs to a process that died mid-send. */
    private static final long CLAIM_STALE_MS = 15 * 60 * 1000;

    /** One pass at a time in this process; other processes are kept apart by the claim in the file name. */
    private static final Object PASS = new Object();

    private ReportSender() {
    }

    /**
     * Sends every report that is due.
     *
     * @return When the next one is due, or 0 when the queue is empty.
     */
    static long sendDue(Context context) {
        synchronized (PASS) {
            if (!ErrorReports.isConsentEnabled(context)) return 0;
            ReportQueue queue = new ReportQueue(ErrorReports.queueDirectory(context));
            queue.recoverStale(CLAIM_STALE_MS);
            queue.deleteDraftsOlderThan(DAY_MS);
            long next = 0;
            for (ReportQueue.Entry entry : queue.entries()) {
                if (!ErrorReports.isConsentEnabled(context)) return 0;
                long now = System.currentTimeMillis();
                if (entry.nextAt > now) {
                    next = next == 0 ? entry.nextAt : Math.min(next, entry.nextAt);
                    continue;
                }
                File claimed = entry.claim();
                if (claimed == null) continue;
                long retryAt = sendOne(context, entry, claimed);
                if (retryAt > 0) next = next == 0 ? retryAt : Math.min(next, retryAt);
            }
            return next;
        }
    }

    /**
     * @return When to try this report again, or 0 when it is done with (sent, or dropped).
     */
    private static long sendOne(Context context, ReportQueue.Entry entry, File claimed) {
        long now = System.currentTimeMillis();
        try {
            ReportPost.Answer answer = post(context, entry, claimed);
            switch (outcome(answer.code)) {
                case SENT:
                    entry.sent(claimed);
                    Logger.printInfo(() -> "Error report: accepted by the server");
                    return 0;
                case RETRY: {
                    long pause = pauseMs(answer.code, answer.retryAfterMs, entry.attempts);
                    Logger.printInfo(() -> "Error report: answer " + answer.code + ", waiting " + pause / 1000 + " s");
                    return retry(entry, claimed, now + pause);
                }
                case CUT:
                    if (entry.cutInHalf(claimed)) {
                        Logger.printInfo(() -> "Error report: too large, cut in half");
                        return retry(entry, claimed, now + RETRY_MIN_MS);
                    }
                    entry.sent(claimed);
                    return 0;
                default:
                    // 400 and the rest: the report itself is wrong, a new try sends the same wrong one.
                    Logger.printInfo(() -> "Error report: dropped, the server answered " + answer);
                    entry.sent(claimed);
                    return 0;
            }
        } catch (IOException ex) {
            Logger.printInfo(() -> "Error report: could not be sent, will retry: " + ex);
            return retry(entry, claimed, now + backoff(entry.attempts + 1));
        } catch (Throwable ex) {
            Logger.printException(() -> "Error report: could not be sent", ex);
            return retry(entry, claimed, now + backoff(entry.attempts + 1));
        }
    }

    /** What an answer of the server means for the report that was sent. */
    enum Outcome {
        /** 201: taken, the report goes. */
        SENT,
        /** 429, 403, 5xx: the same report may go later. */
        RETRY,
        /** 413: too large, cut it and try again. */
        CUT,
        /** Any other 4xx: the report itself is wrong. */
        DROP
    }

    static Outcome outcome(int code) {
        if (code == 201) return Outcome.SENT;
        if (code == 413) return Outcome.CUT;
        if (code == 429 || code == 403 || code >= 500) return Outcome.RETRY;
        return Outcome.DROP;
    }

    /** How long to wait before the next try of this answer. */
    static long pauseMs(int code, long retryAfterMs, int attempts) {
        if (code == 429) return Math.min(retryAfterMs > 0 ? retryAfterMs : DEFAULT_WAIT_MS, DAY_MS);
        if (code == 403) return BAD_KEY_PAUSE_MS;
        return backoff(attempts + 1);
    }

    private static long retry(ReportQueue.Entry entry, File claimed, long nextAt) {
        entry.retry(claimed, entry.attempts + 1, nextAt);
        return nextAt;
    }

    /** The pause before the next try: a minute, then twice as long each time, at most six hours. */
    static long backoff(int attempts) {
        if (attempts <= 0) return 0;
        long delay = RETRY_MIN_MS << Math.min(attempts - 1, 20);
        return Math.min(delay, RETRY_MAX_MS);
    }

    private static ReportPost.Answer post(Context context, ReportQueue.Entry entry, File claimed)
            throws IOException {
        Map<String, String> metadata = entry.metadata();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/gzip");
        headers.put("X-App", ErrorReports.APP);
        headers.put("X-App-Key", ErrorReports.APP_KEY);
        headers.put("X-Install-Id", ErrorReports.installId(context));
        headers.put("X-Kind", value(metadata, "kind", "manual"));
        put(headers, "X-App-Version", metadata.get("version"));
        put(headers, "X-Build", metadata.get("build"));
        put(headers, "X-OS", metadata.get("os"));
        put(headers, "X-Device", metadata.get("device"));
        String comment = entry.comment();
        if (!comment.isEmpty()) headers.put("X-Comment", URLEncoder.encode(comment, "UTF-8"));
        byte[] body = gzipped(claimed);
        return ReportPost.send(ErrorReports.ENDPOINT, headers, body, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    private static String value(Map<String, String> metadata, String key, String fallback) {
        String value = metadata.get(key);
        return value == null || value.isEmpty() ? fallback : headerSafe(value);
    }

    private static void put(Map<String, String> headers, String name, String value) {
        if (value != null && !value.isEmpty()) headers.put(name, headerSafe(value));
    }

    /** A header value is ASCII: a model name in another script becomes spaces, the server cuts it anyway. */
    static String headerSafe(String value) {
        StringBuilder safe = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            safe.append(character >= 0x20 && character < 0x7F ? character : ' ');
        }
        return safe.toString().trim();
    }

    /** The text of the report, gzipped; the header of the queue file is not sent. */
    static byte[] gzipped(File report) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out);
             InputStream in = new FileInputStream(report)) {
            skipHeader(in);
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = in.read(buffer)) > 0) gzip.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    private static void skipHeader(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        int value;
        while ((value = in.read()) >= 0) {
            if (value == '\n') {
                if ("----".contentEquals(line)) return;
                line.setLength(0);
            } else {
                line.append((char) value);
            }
        }
        throw new IOException("The report has no body separator");
    }
}
