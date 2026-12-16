package app.revanced.extension.soundcloud.debug;

import android.accounts.AccountManager;
import android.accounts.OnAccountsUpdateListener;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import app.revanced.extension.shared.debug.PlaybackLog;
import app.revanced.extension.soundcloud.settings.Settings;

/** Main process only. Neither crash consent nor SoundCloud telemetry enables this upload. */
public final class UptimeLogs implements PlaybackLog.Upload {
    // Normal traffic stays off both the playback logger and the calling thread. When the queue is full a line is
    // dropped: handing it to the playback writer would break its backpressure and slow the local log down.
    private static final ThreadPoolExecutor WRITER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4096), r -> {
                Thread thread = new Thread(r, "Arsound uptime writer");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardPolicy());
    private static volatile UptimeLogs active;
    /** Grows when the accounts change: the mask of the account is made again then, not a minute later. */
    private static final AtomicLong ACCOUNTS_CHANGED = new AtomicLong();
    private static OnAccountsUpdateListener accountsListener;

    private final Context app;
    private volatile UptimeQueue parts;
    private final SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
    final ReportPost.Cancellation cancellation = new ReportPost.Cancellation();
    private RedactingStream.Redactor mask;
    private long maskAccounts = -1;
    private long refreshMask;

    private UptimeLogs(Context app) {
        this.app = app;
        time.setTimeZone(TimeZone.getTimeZone("UTC"));
    }

    private static File directory(Context context) {
        File root = context.getNoBackupFilesDir();
        if (root == null) throw new IllegalStateException("No private storage");
        return new File(root, "uptime-logs");
    }

    // Only the two background workers call this. Retry initialization after a storage failure.
    synchronized UptimeQueue queue() {
        if (parts == null) {
            parts = new UptimeQueue(directory(app), ReportBody.metadata(app, "uptime"), System.currentTimeMillis());
        }
        return parts;
    }

    static UptimeLogs current(Context context) {
        return enabled(context) ? active : null;
    }

    private static boolean enabled(Context context) {
        return ErrorReports.preferences(context).getBoolean(Settings.UPTIME_LOGS, Settings.UPTIME_LOGS_DEFAULT);
    }

    public static synchronized void configure(Context context) {
        try {
            Context application = context.getApplicationContext();
            Context app = application == null ? context : application;
            if (enabled(app)) {
                if (active != null) return;
                UptimeLogs logs = new UptimeLogs(app);
                active = logs;
                PlaybackLog.upload = logs;
                watchAccounts(app);
            } else {
                UptimeLogs previous = stop();
                unwatchAccounts(app);
                File directory = directory(app);
                // Off the UI thread, after the lines already queued: cancelling disconnects an upload in flight,
                // and the deletion is serialized with the writer (clear sets the queue closed).
                WRITER.execute(() -> {
                    if (previous != null) {
                        previous.cancellation.cancel();
                        UptimeQueue logs = previous.parts;
                        if (logs != null) {
                            logs.clear();
                            return;
                        }
                    }
                    new ReportQueue(directory).deleteAll();
                });
            }
            ErrorReports.sendNow(app);
        } catch (RuntimeException | LinkageError ignored) {
            // If preferences cannot be read, stop collecting until we can read them again.
            UptimeLogs previous = stop();
            if (previous != null) WRITER.execute(previous.cancellation::cancel);
        }
    }

    /** The mask hides the account's name: a sign-in, switch or sign-out makes it again at once. */
    private static void watchAccounts(Context app) {
        if (accountsListener != null) return;
        try {
            AccountManager manager = AccountManager.get(app);
            if (manager == null) return;
            OnAccountsUpdateListener listener = accounts -> ACCOUNTS_CHANGED.incrementAndGet();
            manager.addOnAccountsUpdatedListener(listener, new Handler(Looper.getMainLooper()), false);
            accountsListener = listener;
        } catch (RuntimeException | LinkageError ignored) {
            // Without the listener the mask is only a minute late.
        }
    }

    private static void unwatchAccounts(Context app) {
        OnAccountsUpdateListener listener = accountsListener;
        if (listener == null) return;
        accountsListener = null;
        try {
            AccountManager.get(app).removeOnAccountsUpdatedListener(listener);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    private static UptimeLogs stop() {
        PlaybackLog.upload = null;
        UptimeLogs previous = active;
        active = null;
        return previous;
    }

    @Override
    public void append(long timestamp, String tag, String message) {
        WRITER.execute(() -> write(timestamp, tag, message));
    }

    private synchronized void write(long timestamp, String tag, String message) {
        if (cancellation.cancelled) return;
        try {
            long now = System.currentTimeMillis();
            long accounts = ACCOUNTS_CHANGED.get();
            if (now >= refreshMask || mask == null || accounts != maskAccounts) {
                mask = ReportBody.redactor(app);
                maskAccounts = accounts;
                refreshMask = now + 60_000;
            }
            String line = time.format(new Date(timestamp)) + " " + tag + ": " + message + "\n";
            String redacted = mask.redact(line);
            UptimeQueue logs = queue();
            if (!cancellation.cancelled && logs.append(now, redacted)) ErrorReports.sendNow(app);
        } catch (Exception | LinkageError ignored) {
            // Reporting a logging failure here would recurse through the playback log.
        }
    }
}
