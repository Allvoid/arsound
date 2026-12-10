package app.revanced.extension.soundcloud.debug;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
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
import java.util.concurrent.atomic.AtomicBoolean;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.settings.Settings;
import app.revanced.extension.soundcloud.shared.AtomicFiles;
import app.revanced.extension.soundcloud.shared.Lang;

/**
 * Error reports to the developer's server (arapplications.ru): the consent, the queue and the sending.
 * <p>
 * Nothing leaves the phone without the user's consent, and nothing is even queued: the switch
 * (Settings, Arsound, Data, "Send error reports", key {@code error_reports_enabled}) is off by default, and the
 * recovery screen asks once after the first crash. A report is the file "Save the logs" writes - the same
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
    private static final AtomicBoolean RETRY_PLANNED = new AtomicBoolean();
    /** A retry is never scheduled more than an hour ahead; the file keeps the real time for the next start. */
    private static final long RETRY_SCHEDULE_MAX_MS = 60L * 60_000;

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
        if (!isMainProcess(context)) return;
        if (!isConsentEnabled(context)) return;
        Context app = context.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            enqueueCrash(app);
            sendNow(app);
        });
    }

    /** Called when the user turns the switch on in the settings: the crash that happened before is sent too. */
    public static void onConsentGiven(Context context) {
        rememberCrash(context);
        Context app = context.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            enqueueCrash(app);
            sendNow(app);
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
            Logger.printInfo(() -> "Error report: a crash is queued");
            return true;
        } catch (Exception ex) {
            Logger.printException(() -> "Error report: could not queue the crash", ex);
            return false;
        }
    }

    // endregion

    // region Sending

    /** Sends what is due now, in the background; a pause for a failed one is planned here too. */
    public static void sendNow(Context context) {
        if (!isConsentEnabled(context)) return;
        Context app = context.getApplicationContext();
        SENDER.execute(() -> {
            long next;
            try {
                next = ReportSender.sendDue(app);
            } catch (Throwable ex) {
                Logger.printException(() -> "Error report: sending failed", ex);
                next = 0;
            }
            if (next > 0) planRetry(app, next);
        });
    }

    private static void planRetry(Context context, long nextAt) {
        if (!RETRY_PLANNED.compareAndSet(false, true)) return;
        long wait = Math.max(60_000, Math.min(nextAt - System.currentTimeMillis(), RETRY_SCHEDULE_MAX_MS));
        SENDER.schedule(() -> {
            RETRY_PLANNED.set(false);
            sendNow(context);
        }, wait, TimeUnit.MILLISECONDS);
    }

    /** The number of reports waiting to be sent. */
    public static int queuedCount(Context context) {
        return new ReportQueue(queueDirectory(context)).count();
    }

    /** Deletes everything waiting. Done when the consent is turned off. */
    public static void clearQueue(Context context) {
        new ReportQueue(queueDirectory(context)).deleteAll();
    }

    static File queueDirectory(Context context) {
        return new File(context.getFilesDir(), QUEUE_DIRECTORY);
    }

    /**
     * The id of this installation, sent so the server can tell reports of one phone from another (and count them):
     * made once and kept. Never in the settings backup.
     */
    static String installId(Context context) {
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
                String text = new String(shown.toByteArray(), StandardCharsets.UTF_8);
                long body = file.length() - header;
                if (shown.size() < body) {
                    text += "\n…\n[" + Lang.text("показано ", "shown ") + shown.size() / 1024
                            + " " + Lang.text("КБ из ", "KB of ") + body / 1024 + " "
                            + Lang.text("КБ; отправится весь отчёт", "KB; the whole report is sent") + "]";
                }
                return text;
            } catch (Exception ex) {
                return "[" + Lang.text("не удалось прочитать отчёт", "the report could not be read") + ": " + ex + "]";
            }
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
                Logger.printException(() -> "Error report: could not put the report together", ex);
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
        } catch (IOException ex) {
            Logger.printInfo(() -> "Error report: could not write " + file.getName() + ": " + ex);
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
        return Long.toHexString(hash);
    }

    /** Whether this is the main process of the app, not a widget or the diagnostic one. */
    private static boolean isMainProcess(Context context) {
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
