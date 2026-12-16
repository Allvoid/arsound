package app.revanced.extension.soundcloud.debug;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;

import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.settings.Settings;
import app.revanced.extension.soundcloud.shared.AtomicFiles;
import app.revanced.extension.soundcloud.shared.Lang;

/**
 * Error reports to the developer's server (arapplications.ru): the consent, the queue and the sending.
 * <p>
 * Crash reports are queued and sent only with consent. the switch
 * (Settings, Arsound, Data, "Send error reports", key {@code error_reports_enabled}) is off by default, and the
 * recovery screen asks once after the first crash. Activity logs have their own switch. A report is the file "Save the logs" writes - the same
 * {@link LogComposer} parts - with the secrets and the account hidden ({@link SecretRedactor}, {@link AccountMask}).
 * <p>
 * A crash is noticed at the next start ({@link RecoveryStartup} notes it, this class queues it once the app is up),
 * kept in {@code files/error-reports} and sent with pauses: see {@link ReportSender}. A report is deleted only after
 * the server accepted it (201). The switch off deletes the queue.
 */
public final class ErrorReports {
    /** The receiver of the reports. */
    public static final String ENDPOINT = "https://arapplications.ru/api/reports";
    /** The app the server knows this report by; its key is the one in the server's keys file. */
    public static final String APP = "arsound-android";
    /**
     * Not a secret of the user: it ships in every APK and only says "this is Arsound". It keeps the server from
     * taking reports of other programs.
     */
    static final String APP_KEY = "04293bdd32cbb4067a52fa37790b851d";

    /** A crash that waits to be reported, with the stamp that tells it from the one already sent. */
    static final String CRASH_SEEN = "crash-seen";
    private static final String LAST_CRASH = "last-crash";
    private static final String QUEUE_DIRECTORY = "error-reports";
    private static final String PREFERENCES = "revanced_soundcloud";
    private static final String ASKED = "error_report_asked";
    private static final String INSTALL_ID = "error_report_install_id";

    /** One sending thread: reports go one by one, and a pause is a scheduled run of it. */
    private static final ScheduledExecutorService SENDER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "Arsound report sender");
                thread.setDaemon(true);
                return thread;
            });
    // Only the sender changes the timer and the connectivity subscription.
    private static ScheduledFuture<?> plannedRetry;
    private static ConnectivityManager.NetworkCallback networkCallback;
    private static volatile long nextAt;

    private ErrorReports() {
    }

    // region Consent

    /** The preferences file of the mod, shared with the settings. */
    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    /**
     * Whether the user allowed error reports. Read with the context, not through {@link Settings}: the recovery
     * screen runs in a process where the extension context is not set.
     */
    public static boolean isConsentEnabled(Context context) {
        try {
            return preferences(context).getBoolean(Settings.ERROR_REPORTS_ENABLED, false);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static void setConsentEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(Settings.ERROR_REPORTS_ENABLED, enabled).apply();
        if (!enabled) clearQueue(context);
    }

    static boolean wasAsked(Context context) {
        return preferences(context).getBoolean(ASKED, false);
    }

    static void markAsked(Context context) {
        preferences(context).edit().putBoolean(ASKED, true).apply();
    }

    /**
     * Asks once, on the recovery screen after a crash, whether reports may be sent. A switch already on means the
     * question is settled: only the crash is remembered for sending.
     */
    public static void offerConsent(Activity activity) {
        if (isConsentEnabled(activity)) {
            rememberCrash(activity);
            return;
        }
        if (wasAsked(activity)) return;
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(Lang.text("Отправлять отчёты об ошибках?", "Send error reports?"))
                .setMessage(Lang.text(
                        "Отчёт помогает исправить поломку: это журнал приложения, сведения о телефоне и сети и ошибка, "
                                + "из-за которой приложение закрылось. Ник и почта аккаунта, токены, пароли и cookie "
                                + "скрываются. Отчёт уходит на arapplications.ru.\n\n"
                                + "Отправка добровольная и по умолчанию выключена. Переключатель: Настройки → Arsound → "
                                + "Данные → «Отправлять отчёты об ошибках».",
                        "An error report helps fix a failure: the app's log, some facts about the phone and the network, "
                                + "and the error that closed the app. The account's name and e-mail, tokens, passwords and "
                                + "cookies are hidden. The report goes to arapplications.ru.\n\n"
                                + "Sending is voluntary and off by default. The switch: Settings → Arsound → Data → "
                                + "\"Send error reports\"."))
                .setPositiveButton(Lang.text("Отправить", "Send"), (dismissed, which) -> {
                    setConsentEnabled(activity, true);
                    rememberCrash(activity);
                    Toast.makeText(activity, Lang.text(
                                    "Спасибо! Отчёт отправится при следующем запуске приложения.",
                                    "Thank you! The report will be sent at the next start of the app."),
                            Toast.LENGTH_LONG).show();
                })
                .setNegativeButton(Lang.text("Не отправлять", "Don't send"), null)
                .setOnDismissListener(ignored -> markAsked(activity))
                .create();
        dialog.show();
    }

    // endregion

    // region Crash

    /** What tells one crash from another: the exit Android records, and the crash file and marker it left. */
    static final class CrashSnapshot {
        final long exit;
        final long crashLength;
        final long crashModified;
        final long crashMarker;

        CrashSnapshot(long exit, long crashLength, long crashModified, long crashMarker) {
            this.exit = exit;
            this.crashLength = crashLength;
            this.crashModified = crashModified;
            this.crashMarker = crashMarker;
        }

        static CrashSnapshot of(Context context) {
            long exit = RecoveryStartup.unacknowledgedExit(context);
            File crashes = new File(context.getFilesDir(), CrashLog.FILE_NAME);
            long length = crashes.isFile() ? crashes.length() : 0;
            long modified = length > 0 ? crashes.lastModified() : 0;
            return new CrashSnapshot(exit, length, modified, RecoveryStartup.crashMarkerTime(context));
        }

        /**
         * When the crash happened, as the newest of its marks. It stays the same after the app is opened and the
         * exit is acknowledged (the crash file keeps its time), and grows with the next crash of any kind - a
         * native one only leaves the exit time.
         *
         * @return The time, or 0 when nothing says there was a crash.
         */
        long time() {
            long newest = Math.max(exit, Math.max(crashMarker, crashModified));
            return newest > 0 || crashLength > 0 ? Math.max(newest, 1) : 0;
        }
    }

    /**
     * Called by {@link RecoveryStartup} at every start of the main process: a crash that is still unacknowledged is
     * remembered, so it is reported even if opening the app acknowledges it first.
     */
    public static void noteCrashAtStart(Context context) {
        if (!isConsentEnabled(context)) return;
        long time = CrashSnapshot.of(context).time();
        if (time == 0) return;
        File seen = new File(queueDirectory(context), CRASH_SEEN);
        if (readStamp(seen) == null) writeStamp(seen, String.valueOf(time));
    }

    /** Called at the start of the main process, after SoundCloud's application is made: queues and sends. */
    public static void onApplicationCreate(Context context) {
        try {
            if (!isMainProcess(context)) return;
            UptimeLogs.configure(context);
            if (isConsentEnabled(context)) queueAndSend(context.getApplicationContext());
        } catch (RuntimeException | LinkageError ignored) {
            // Diagnostics must not interrupt application startup.
        }
    }

    /** Called when the user turns the switch on in the settings: the crash that happened before is sent too. */
    public static void onConsentGiven(Context context) {
        try {
            rememberCrash(context);
            queueAndSend(context.getApplicationContext());
        } catch (RuntimeException ignored) {
        }
    }

    private static void queueAndSend(Context app) {
        Utils.runOnBackgroundThread(() -> {
            try {
                enqueueCrash(app);
                sendNow(app);
            } catch (RuntimeException ignored) {
                // Pending files will be picked up on the next launch.
            }
        });
    }

    /** Writes the crash time to report later, from a screen without the full app around it (the recovery one). */
    static void rememberCrash(Context context) {
        long time = CrashSnapshot.of(context).time();
        if (time > 0) writeStamp(new File(queueDirectory(context), CRASH_SEEN), String.valueOf(time));
    }

    /** Queues the crash remembered by {@link #CRASH_SEEN}, once. Runs in the background. */
    private static boolean enqueueCrash(Context context) {
        if (!isConsentEnabled(context)) return false;
        File directory = queueDirectory(context);
        File seen = new File(directory, CRASH_SEEN);
        // The crash seen on the recovery screen may be acknowledged already: its time is kept there.
        long time = Math.max(readTime(seen), CrashSnapshot.of(context).time());
        if (time == 0) return false;
        File last = new File(directory, LAST_CRASH);
        if (time <= readTime(last)) {
            delete(seen);
            return false;
        }
        String tag = "c" + hash(String.valueOf(time));
        try {
            ReportQueue queue = new ReportQueue(directory);
            if (queue.hasTag(tag)) {
                writeStamp(last, String.valueOf(time));
                delete(seen);
                return false;
            }
            File draft = queue.newDraft();
            try {
                ReportBody.writeDraft(context, draft, "crash");
                queue.publish(draft, "", tag);
            } finally {
                //noinspection ResultOfMethodCallIgnored
                draft.delete();
            }
            writeStamp(last, String.valueOf(time));
            delete(seen);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    // endregion

    // region Sending

    /** A wakeup only. Persistent deadlines still apply to every queue. */
    public static void sendNow(Context context) {
        sendNow(context, false);
    }

    /** With [force] (the "Send now" of the settings) the pauses of the queues are skipped for this pass. */
    public static void sendNow(Context context, boolean force) {
        try {
            Context app = context.getApplicationContext();
            if (app != null) SENDER.execute(() -> runSender(app, force));
        } catch (RuntimeException | LinkageError ignored) {
            // The queue is persistent even when no worker can be started.
        }
    }

    /** Timers do not wake a sleeping phone. Catch up on a missed deadline at resume. */
    public static void onResume(Context context) {
        long due = nextAt;
        if (due == ReportSender.OFFLINE || (due > 0 && due <= System.currentTimeMillis())) sendNow(context);
    }

    private static void runSender(Context app, boolean force) {
        try {
            nextAt = 0;
            if (plannedRetry != null) plannedRetry.cancel(false);
            plannedRetry = null;
            ReportSender.Schedule schedule = ReportSender.sendDue(app, force);
            nextAt = schedule.network;
            long deadline = schedule.network;
            if (schedule.maintenance > 0 && (deadline <= 0 || schedule.maintenance < deadline)) {
                deadline = schedule.maintenance;
                if (nextAt != ReportSender.OFFLINE) nextAt = deadline;
            }
            if (deadline > 0) {
                plannedRetry = SENDER.schedule(() -> runSender(app, false),
                        Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            }
            if (schedule.network == ReportSender.OFFLINE) watchNetwork(app);
            else stopWatching(app);
        } catch (RuntimeException | LinkageError ignored) {
            // Recover on a later resume or launch, without interrupting playback.
            nextAt = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1);
        }
    }

    private static void watchNetwork(Context app) {
        if (networkCallback != null) return;
        ConnectivityManager manager = app.getSystemService(ConnectivityManager.class);
        if (manager == null) return;
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                try {
                    if (nextAt == ReportSender.OFFLINE && ReportSender.validated(capabilities)
                            && !ReportSender.offlineMode()) sendNow(app);
                } catch (RuntimeException | LinkageError ignored) {
                }
            }
        };
        manager.registerDefaultNetworkCallback(callback);
        networkCallback = callback;
    }

    private static void stopWatching(Context app) {
        if (networkCallback == null) return;
        try {
            app.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);
        } catch (RuntimeException | LinkageError ignored) {
        }
        networkCallback = null;
    }

    /** The number of reports waiting to be sent. */
    public static int queuedCount(Context context) {
        return new ReportQueue(queueDirectory(context)).count();
    }

    /** Deletes everything waiting. Done when the consent is turned off; off the UI thread, on the sender's own. */
    public static void clearQueue(Context context) {
        Context app = context.getApplicationContext();
        Context target = app == null ? context : app;
        SENDER.execute(() -> {
            try {
                new ReportQueue(queueDirectory(target)).deleteAll();
            } catch (RuntimeException ignored) {
                // The next start deletes what is left.
            }
            runSender(target, false);
        });
    }

    static File queueDirectory(Context context) {
        File root = context.getNoBackupFilesDir();
        if (root == null) return new File(context.getFilesDir(), QUEUE_DIRECTORY);
        File directory = new File(root, QUEUE_DIRECTORY);
        // A queue of an older version lived under files/, which a backup could carry: move it once, so waiting
        // reports are not lost and are not sent twice.
        File old = new File(context.getFilesDir(), QUEUE_DIRECTORY);
        if (old.isDirectory() && !directory.exists()) {
            if (!old.renameTo(directory) && !directory.exists()) return old;
        }
        return directory;
    }

    /**
     * The id of this installation, sent so the server can tell reports of one phone from another (and count them):
     * made once and kept. Never in the settings backup.
     */
    static synchronized String installId(Context context) {
        SharedPreferences preferences = preferences(context);
        String saved = preferences.getString(INSTALL_ID, null);
        if (saved != null && saved.matches("[A-Za-z0-9._-]{1,64}")) return saved;
        String made = UUID.randomUUID().toString();
        preferences.edit().putString(INSTALL_ID, made).commit();
        return made;
    }

    // endregion

    // region Manual report

    public interface DraftCallback {
        void ready(Draft draft);

        void failed(Exception error);
    }

    /** A report put together but not sent: the dialog shows it, then sends or drops it. */
    public static final class Draft {
        private final Context context;
        private final File file;

        Draft(Context context, File file) {
            this.context = context;
            this.file = file;
        }

        /** The start of the exact text that will be sent, at most {@code maxChars} characters of it. */
        public String preview(int maxChars) {
            try (InputStream in = new FileInputStream(file)) {
                long header = skipHeader(in);
                ByteArrayOutputStream shown = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while (shown.size() < maxChars
                        && (count = in.read(buffer, 0, Math.min(buffer.length, maxChars - shown.size()))) > 0) {
                    shown.write(buffer, 0, count);
                }
                String text = completeUtf8(shown.toByteArray());
                long body = file.length() - header;
                if (shown.size() < body) {
                    text += "\n…\n[" + Lang.text("показано ", "shown ") + shown.size() / 1024
                            + " " + Lang.text("КБ из ", "KB of ") + body / 1024 + " "
                            + Lang.text("КБ; отправится весь отчёт", "KB; the whole report is sent") + "]";
                }
                return text;
            } catch (Exception ex) {
                return "";
            }
        }

        /** The text of the bytes, without a character cut in the middle at the end (the preview stops at a byte count). */
        private static String completeUtf8(byte[] bytes) {
            int end = bytes.length;
            int lead = end - 1;
            while (lead >= 0 && (bytes[lead] & 0xC0) == 0x80) lead--;
            if (lead >= 0) {
                int need = (bytes[lead] & 0xF8) == 0xF0 ? 4
                        : (bytes[lead] & 0xF0) == 0xE0 ? 3
                        : (bytes[lead] & 0xE0) == 0xC0 ? 2 : 1;
                if (end - lead < need) end = lead;
            }
            return new String(bytes, 0, end, StandardCharsets.UTF_8);
        }

        /** Reads past the header of the report; the number of bytes it took. */
        private static long skipHeader(InputStream in) throws IOException {
            StringBuilder line = new StringBuilder();
            long bytes = 0;
            int value;
            while ((value = in.read()) >= 0) {
                bytes++;
                if (value == '\n') {
                    if ("----".contentEquals(line)) return bytes;
                    line.setLength(0);
                } else {
                    line.append((char) value);
                }
            }
            throw new IOException("The report has no body separator");
        }

        public long size() {
            return file.length();
        }

        /** Puts the report in the queue and starts sending it. The comment is optional. */        public void publish(String comment) throws IOException {
            if (!isConsentEnabled(context)) throw new IOException("Error reports are turned off");
            ReportQueue queue = new ReportQueue(queueDirectory(context));
            queue.publish(file, comment, "m" + hash(UUID.randomUUID().toString()).substring(0, 10));
            sendNow(context);
        }

        public void discard() {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    /** Puts a manual report together in the background and hands it to the dialog. */
    public static void startDraft(Context context, DraftCallback callback) {
        Context app = context.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            try {
                ReportQueue queue = new ReportQueue(queueDirectory(app));
                File draft = queue.newDraft();
                ReportBody.writeDraft(app, draft, "manual");
                Draft result = new Draft(app, draft);
                Utils.runOnMainThread(() -> callback.ready(result));
            } catch (Exception ex) {
                Utils.runOnMainThread(() -> callback.failed(ex));
            }
        });
    }

    // endregion

    // region Files

    private static String readStamp(File file) {
        if (!file.isFile()) return null;
        try {
            String text = new String(ReportQueue.readBytes(file), StandardCharsets.UTF_8).trim();
            return text.isEmpty() ? null : text;
        } catch (IOException ex) {
            return null;
        }
    }

    /** A time kept in a stamp file, or 0. */
    private static long readTime(File file) {
        String text = readStamp(file);
        if (text == null) return 0;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static void writeStamp(File file, String text) {
        try {
            AtomicFiles.write(new File(file.getPath() + ".tmp"), file, text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static void delete(File file) {
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    /** A short stable name of a text (FNV-1a): the tag of the same crash in the queue's file names. */
    static String hash(String value) {
        long hash = 0xcbf29ce484222325L;
        for (byte part : value.getBytes(StandardCharsets.UTF_8)) {
            hash ^= part;
            hash *= 0x100000001b3L;
        }
        // Always 16 characters: the tag is cut to 10, and a value with leading zeros was shorter.
        String hex = Long.toHexString(hash);
        StringBuilder padded = new StringBuilder(16);
        for (int i = hex.length(); i < 16; i++) padded.append('0');
        return padded.append(hex).toString();
    }

    /** Whether this is the main process of the app, not a widget or the diagnostic one. */
    static boolean isMainProcess(Context context) {
        String expected = context.getApplicationInfo().processName;
        String current;
        if (Build.VERSION.SDK_INT >= 28) {
            current = android.app.Application.getProcessName();
        } else {
            current = cmdline();
        }
        return expected.equals(current);
    }

    private static String cmdline() {
        try (InputStream in = new FileInputStream("/proc/self/cmdline")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int value;
            while ((value = in.read()) > 0) out.write(value);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }

    // endregion
}
