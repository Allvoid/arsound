package app.revanced.extension.soundcloud.debug;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.revanced.extension.soundcloud.shared.AtomicFiles;

/** An independent queue. A first attempt's nextAt is the deadline shared by all parts of one window. */
final class UptimeQueue {
    static final long KEEP_MS = 7L * 24 * 60 * 60 * 1000;
    static final String RETRY_STATE = "retry.state";
    static final long WINDOW_MS = 48L * 60 * 60 * 1000;
    // Even incompressible data fits under the receiver's 10 MiB limit.
    private static final int PART_BYTES = 8 * 1024 * 1024;
    /** A week of logs kept at most, so a sending that never succeeds cannot fill the storage. */
    static final long MAX_TOTAL_BYTES = 128L * 1024 * 1024;

    final ReportQueue queue;
    private final Map<String, String> metadata;
    private File current;
    private long due;
    private boolean closed;
    private final File retryState;
    long maintenanceAt;
    int carriedFailures;
    long blockedUntil;

    UptimeQueue(File directory, Map<String, String> metadata, long now) {
        this.queue = new ReportQueue(directory);
        this.metadata = metadata;
        retryState = new File(directory, RETRY_STATE);
        if (retryState.isFile()) {
            try {
                String[] saved = new String(ReportQueue.readBytes(retryState), StandardCharsets.UTF_8).split(" ");
                int failures = Integer.parseInt(saved[0]);
                if (failures > 0 && failures <= 3) {
                    blockedUntil = Long.parseLong(saved[1]);
                    carriedFailures = failures;
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        for (ReportQueue.Entry entry : queue.entries()) {
            if (entry.attempts == 0 && entry.nextAt > now
                    && !"gzip".equals(ReportQueue.readMetadata(entry.file).get("encoding"))) {
                due = entry.nextAt;
                current = entry.file;
            }
        }
    }

    synchronized boolean append(long now, String redacted) throws IOException {
        if (closed) return false;
        if (now >= due) {
            due = now + WINDOW_MS;
            current = null;
        }
        boolean rotated = false;
        byte[] bytes = redacted.getBytes(StandardCharsets.UTF_8);
        for (int offset = 0; offset < bytes.length;) {
            if (current == null || !current.isFile() || current.length() + bytes.length - offset > PART_BYTES) {
                current = newPart(now);
                rotated = true;
            }
            int count = Math.min(bytes.length - offset, PART_BYTES - (int) current.length());
            try (FileOutputStream stream = new FileOutputStream(current, true)) {
                stream.write(bytes, offset, count);
            }
            offset += count;
        }
        return rotated;
    }

    private File newPart(long now) throws IOException {
        String tag = UUID.randomUUID().toString().replace("-", "");
        File part = new File(queue.directory(), ReportQueue.name(now, 0, due, tag));
        File draft = queue.newDraft();
        try {
            try (FileOutputStream out = new FileOutputStream(draft)) {
                ReportQueue.writeHeader(out, metadata);
                out.write(("==== uptime " + tag + " due=" + due + " ====\n").getBytes(StandardCharsets.UTF_8));
            }
            if (!draft.renameTo(part)) throw new IOException("Cannot publish log part");
            return part;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            draft.delete();
        }
    }

    // A retry can outlive the log that failed. Retain only the counter and deadline.
    private void rememberRetry(ReportQueue.Entry entry) {
        if (entry.attempts == 0 || entry.nextAt <= blockedUntil) return;
        carriedFailures = Math.min(3, entry.attempts);
        blockedUntil = entry.nextAt;
        try {
            byte[] data = (carriedFailures + " " + blockedUntil).getBytes(StandardCharsets.UTF_8);
            AtomicFiles.write(queue.newDraft(), retryState, data);
        } catch (IOException | RuntimeException ignored) {
            // Expired log contents must go even if saving the deadline failed.
        }
    }

    void resetRetry() {
        if (carriedFailures == 0) return;
        carriedFailures = 0;
        blockedUntil = 0;
        //noinspection ResultOfMethodCallIgnored
        retryState.delete();
    }

    private void schedule(long when) {
        if (maintenanceAt == 0 || when < maintenanceAt) maintenanceAt = when;
    }

    // Runs on the sender thread before the network gate, even during backoff.
    void maintain(long now) {
        maintenanceAt = 0;
        long total = 0;
        List<ReportQueue.Entry> kept = new java.util.ArrayList<>();
        for (ReportQueue.Entry entry : queue.entries(true)) {
            long expires = entry.created + KEEP_MS;
            synchronized (this) {
                if (closed) return;
                if (now >= expires) {
                    if (entry.file.equals(current)) current = null;
                    rememberRetry(entry);
                    entry.sent(entry.file);
                    if (entry.file.exists()) schedule(now + 3_600_000);
                    continue;
                }
                schedule(expires);
                if (entry.isSending()) continue;
                if (entry.attempts == 0 && entry.nextAt > now) {
                    schedule(entry.nextAt);
                    if (entry.file.equals(current)) continue;
                }
                if (entry.file.equals(current)) current = null;
                kept.add(entry);
            }
            try {
                archive(entry.file);
            } catch (IOException | RuntimeException ignored) {
                schedule(now + 3_600_000);
            }
            total += entry.file.length();
        }
        // A week of logs is bounded: with the sending stuck the folders would grow without end. The oldest parts go
        // first (the entries are oldest first), never the part being written.
        for (ReportQueue.Entry entry : kept) {
            if (total <= MAX_TOTAL_BYTES) return;
            synchronized (this) {
                if (closed || entry.file.equals(current)) continue;
                long size = entry.file.length();
                entry.sent(entry.file);
                total -= size;
            }
        }
    }

    private void archive(File source) throws IOException {
        Map<String, String> header = ReportQueue.readMetadata(source);
        if ("gzip".equals(header.get("encoding"))) return;
        long length = source.length();
        File draft = queue.newDraft();
        try {
            header.put("encoding", "gzip");
            try (FileOutputStream out = new FileOutputStream(draft)) {
                ReportQueue.writeHeader(out, header);
                ReportSender.writeGzip(source, out);
                out.getFD().sync();
            }
            synchronized (this) {
                if (closed || source.equals(current) || length != source.length()) return;
                AtomicFiles.replace(draft, source);
            }
        } finally {
            //noinspection ResultOfMethodCallIgnored
            draft.delete();
        }
    }

    File claim(ReportQueue.Entry entry, long now) {
        return claim(entry, now, false);
    }

    synchronized File claim(ReportQueue.Entry entry, long now, boolean force) {
        if (closed || (entry.nextAt > now && (!force || entry.attempts == 0))) return null;
        if (entry.file.equals(current)) current = null;
        return entry.claim();
    }

    synchronized void clear() {
        closed = true;
        queue.deleteAll();
    }
}
