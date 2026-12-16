package app.revanced.extension.soundcloud.debug;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;

import app.revanced.extension.soundcloud.network.FaultSimulation;
import app.revanced.extension.soundcloud.network.RegionGuard;
import app.revanced.extension.soundcloud.settings.Settings;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.Map;
import java.util.zip.GZIPOutputStream;


/** One serial pass over both queues. The first failed upload pauses the whole endpoint. */
final class ReportSender {
    private static final int CONNECT_TIMEOUT_MS = 30_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    static final long OFFLINE = -1;
    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    /** After a report was cut in half, try the smaller one again soon. */
    private static final long RETRY_SOON_MS = 60_000;
    /** A report claimed longer ago than this belongs to a process that died mid-send. */
    private static final long CLAIM_STALE_MS = 15 * 60 * 1000;

    private ReportSender() {
    }

    static boolean validated(NetworkCapabilities network) {
        return network != null && network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    static boolean offlineMode() {
        return FaultSimulation.OFFLINE.equals(Settings.getDeveloperFaultMode()) || RegionGuard.blocksLastCountry();
    }

    private static boolean online(Context context) {
        try {
            if (offlineMode()) return false;
            ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
            return manager != null && validated(manager.getNetworkCapabilities(manager.getActiveNetwork()));
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    // Called only on ErrorReports' single sender thread.
    static final class Schedule {
        final long network;
        final long maintenance;

        Schedule(long network, long maintenance) {
            this.network = network;
            this.maintenance = maintenance;
        }
    }

    static Schedule sendDue(Context context) {
        return sendDue(context, false);
    }

    /** [force] is the user's "Send now": entries in their pause are tried, and the uptime pause is skipped. */
    static Schedule sendDue(Context context, boolean force) {
        UptimeLogs active = UptimeLogs.current(context);
        ReportQueue reports = ErrorReports.isConsentEnabled(context)
                ? new ReportQueue(ErrorReports.queueDirectory(context)) : null;
        UptimeQueue logs = active == null ? null : active.queue();
        long network = sendDue(reports, logs, System::currentTimeMillis,
                () -> online(context),
                (entry, claimed, uptime) -> post(context, entry, claimed, uptime ? active.cancellation : null),
                force, uptime -> uptime ? active != null && !active.cancellation.cancelled && UptimeLogs.current(context) == active
                        : ErrorReports.isConsentEnabled(context));
        return new Schedule(network, logs == null ? 0 : logs.maintenanceAt);
    }

    interface Transport {
        ReportPost.Answer send(ReportQueue.Entry entry, File claimed, boolean uptime) throws IOException;
    }

    /** Returns the next deadline, OFFLINE when due but disconnected, or zero for an empty queue. */
    static long sendDue(ReportQueue reports, UptimeQueue logs, LongSupplier clock,
                        BooleanSupplier online, Transport transport) {
        return sendDue(reports, logs, clock, online, transport, false);
    }

    /**
     * As above. With [force] the per-report pause and the uptime pause are skipped: the user asked for it now.
     */
    static long sendDue(ReportQueue reports, UptimeQueue logs, LongSupplier clock,
                        BooleanSupplier online, Transport transport, boolean force) {
        return sendDue(reports, logs, clock, online, transport, force, uptime -> true);
    }

    interface Consent {
        boolean enabled(boolean uptime);
    }

    static long sendDue(ReportQueue reports, UptimeQueue logs, LongSupplier clock,
                        BooleanSupplier online, Transport transport, boolean force, Consent consent) {
        ArrayList<ReportQueue.Entry> pending = new ArrayList<>();
        long next = 0;
        for (ReportQueue queue : new ReportQueue[]{reports, logs == null ? null : logs.queue}) {
            if (queue == null) continue;
            long claim = queue.recoverStale(clock.getAsLong(), CLAIM_STALE_MS);
            if (claim > 0 && (next == 0 || claim < next)) next = claim;
            queue.deleteDraftsOlderThan(DAY_MS);
            if (logs != null && queue == logs.queue) logs.maintain(clock.getAsLong());
            pending.addAll(queue.entries());
        }
        long blockedUntil = logs == null ? 0 : logs.blockedUntil;
        // The retry file carries the cooldown over restarts. Try it before newer windows.
        pending.sort((a, b) -> {
            if ((a.attempts > 0) != (b.attempts > 0)) return a.attempts > 0 ? -1 : 1;
            if (a.attempts > 0 && a.nextAt != b.nextAt) return Long.compare(b.nextAt, a.nextAt);
            return Long.compare(a.created, b.created);
        });
        // A pause of one queue (a failed part, the retry file) wakes the sender but never holds the other
        // queue back: a crash report must not wait days for the activity logs.
        long reportsPause = 0;
        long uptimePause = 0;
        for (ReportQueue.Entry entry : pending) {
            long now = clock.getAsLong();
            boolean uptime = logs != null && logs.queue.directory().equals(entry.file.getParentFile());
            if (!consent.enabled(uptime)) continue;
            if (!force && (uptime ? uptimePause : reportsPause) > 0) continue;
            if (uptime && !force && blockedUntil > now) {
                uptimePause = soonest(uptimePause, blockedUntil);
                continue;
            }
            // An expired log is deleted by maintain() above; if the file is still there, skip it for this pass.
            if (uptime && entry.created + UptimeQueue.KEEP_MS <= now) continue;
            // "Send now" may bypass a retry, but never seals an unfinished uptime window.
            if (entry.nextAt > now && (!force || (uptime && entry.attempts == 0))) {
                if (entry.attempts > 0) {
                    if (uptime) uptimePause = soonest(uptimePause, entry.nextAt);
                    else reportsPause = soonest(reportsPause, entry.nextAt);
                } else {
                    next = soonest(next, entry.nextAt);
                }
                continue;
            }
            if (!online.getAsBoolean()) return OFFLINE;
            File claimed = uptime ? logs.claim(entry, now, force) : entry.claim();
            if (claimed == null) {
                next = soonest(next, now + CLAIM_STALE_MS);
                continue;
            }
            ReportPost.Answer answer;
            try {
                answer = transport.send(entry, claimed, uptime);
            } catch (IOException | RuntimeException | LinkageError ignored) {
                answer = new ReportPost.Answer(0, 0, "");
            }
            // Disconnecting an in-flight upload can also surface as an IOException above.
            if (!consent.enabled(uptime)) {
                entry.sent(claimed);
                continue;
            }
            if (answer == null) {
                entry.retry(claimed, entry.attempts, entry.nextAt);
                if (!online.getAsBoolean()) return OFFLINE;
                continue;
            }
            if (answer.code == 201 && uptime) logs.resetRetry();
            long retry = finish(entry, claimed, uptime, answer, clock.getAsLong(),
                    uptime && logs != null ? logs.carriedFailures : 0);
            if (retry > 0) {
                if (uptime) uptimePause = soonest(uptimePause, retry);
                else reportsPause = soonest(reportsPause, retry);
            }
        }
        return soonest(soonest(next, reportsPause), uptimePause);
    }

    /** The earlier of two deadlines, where zero means "none". */
    private static long soonest(long a, long b) {
        if (a == 0) return b;
        if (b == 0) return a;
        return Math.min(a, b);
    }

    static long finish(ReportQueue.Entry entry, File claimed, boolean uptime, ReportPost.Answer answer, long now, int carried) {
        Outcome result = outcome(answer.code);
        if (result == Outcome.SENT) {
            entry.sent(claimed);
            return 0;
        }
        // Uptime parts must survive a permanent rejection, byte for byte: only reports are dropped.
        if (!uptime && result == Outcome.DROP) {
            entry.sent(claimed);
            return 0;
        }
        if (!uptime && result == Outcome.CUT) {
            if (!entry.cutInHalf(claimed)) {
                entry.sent(claimed);
                return 0;
            }
            // The report is smaller now: try it again in a minute, not in two days.
            long soon = now + RETRY_SOON_MS;
            entry.retry(claimed, entry.attempts, soon);
            return soon;
        }
        int failures = Math.min(Math.max(entry.attempts, uptime ? carried : 0), 2) + 1;
        // The server said how long to wait: that wins over our own pause.
        long deadline = now + (answer.retryAfterMs > 0 ? answer.retryAfterMs : backoff(failures));
        entry.retry(claimed, failures, deadline);
        return deadline;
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
        if (code == 429 || code == 403 || code == 408 || code < 400 || code >= 500) return Outcome.RETRY;
        return Outcome.DROP;
    }

    static long backoff(int attempts) {
        if (attempts <= 0) return 0;
        return (attempts >= 3 ? 7 : 2) * DAY_MS;
    }

    private static ReportPost.Answer post(Context context, ReportQueue.Entry entry, File claimed, ReportPost.Cancellation cancellation)
            throws IOException {
        Map<String, String> headers = headers(entry, claimed);
        headers.put("X-Install-Id", ErrorReports.installId(context));
        if (cancellation != null) headers.put("X-Kind", "uptime");
        byte[] body = gzipped(claimed);
        if (!online(context) || (cancellation != null ? cancellation.cancelled : !ErrorReports.isConsentEnabled(context))) {
            return null;
        }
        return ReportPost.send(ErrorReports.ENDPOINT, headers, body, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, cancellation);
    }

    static Map<String, String> headers(ReportQueue.Entry entry, File claimed) throws IOException {
        Map<String, String> metadata = ReportQueue.readMetadata(claimed);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/gzip");
        headers.put("X-App", ErrorReports.APP);
        headers.put("X-App-Key", ErrorReports.APP_KEY);
        headers.put("X-Kind", value(metadata, "kind", "manual"));
        put(headers, "X-App-Version", metadata.get("version"));
        put(headers, "X-Build", metadata.get("build"));
        put(headers, "X-OS", metadata.get("os"));
        put(headers, "X-Device", metadata.get("device"));
        String comment = entry.comment();
        if (!comment.isEmpty()) headers.put("X-Comment", URLEncoder.encode(comment, "UTF-8"));
        return headers;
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
        if ("gzip".equals(ReportQueue.readMetadata(report).get("encoding"))) {
            copyBody(report, out);
        } else {
            writeGzip(report, out);
        }
        return out.toByteArray();
    }

    // Keep the destination open for fsync before atomic publication.
    static void writeGzip(File source, OutputStream destination) throws IOException {
        try (GZIPOutputStream gzip = new GZIPOutputStream(new java.io.FilterOutputStream(destination) {
            @Override public void close() throws IOException { flush(); }
            @Override public void write(byte[] bytes, int off, int len) throws IOException {
                out.write(bytes, off, len);
            }
        }, 16 * 1024)) {
            copyBody(source, gzip);
        }
    }

    private static void copyBody(File source, OutputStream destination) throws IOException {
        try (InputStream in = new FileInputStream(source)) {
            skipHeader(in);
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = in.read(buffer)) > 0) destination.write(buffer, 0, count);
        }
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
