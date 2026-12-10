package app.revanced.extension.soundcloud.debug;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import app.revanced.extension.soundcloud.update.UpdateChecker;

/**
 * Puts a report together the way "Save the logs" writes its file - the same {@link LogComposer} and the same parts -
 * and passes every line through {@link SecretRedactor} and the hiding of the account ({@link AccountMask}) on the way
 * out. What is shown before sending and what is sent are the same bytes: the text is written once, to the file.
 */
final class ReportBody {
    /**
     * The most text kept: a day of the playback log can be 20 MB on its own. The queue file and what is read to send
     * it stay small; a report the server still refuses as too large is cut in half again (ReportQueue.Entry).
     */
    private static final long MAX_BODY_BYTES = 24L * 1024 * 1024;

    private ReportBody() {
    }

    /** The metadata sent as headers with the report. */
    static Map<String, String> metadata(Context context, String kind) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("kind", kind);
        values.put("version", UpdateChecker.VERSION);
        values.put("build", build(context));
        values.put("os", "Android " + Build.VERSION.RELEASE);
        values.put("device", device());
        return values;
    }

    private static String build(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            return info.versionName + " (" + code + ")";
        } catch (Exception ex) {
            return "?";
        }
    }

    static String device() {
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        String maker = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        if (maker.isEmpty()) return model;
        if (model.toLowerCase(Locale.US).startsWith(maker.toLowerCase(Locale.US))) return model;
        return (maker + " " + model).trim();
    }

    /** Writes a whole draft: the header, the separator, then the redacted report. */
    static void writeDraft(Context context, File draft, String kind) throws Exception {
        try (OutputStream file = new FileOutputStream(draft)) {
            ReportQueue.writeHeader(file, metadata(context, kind));
            RedactingStream redacting = new RedactingStream(file, redactor(context), MAX_BODY_BYTES);
            try {
                new LogComposer(LogExport.sections()).write(context, redacting);
            } finally {
                redacting.finish();
            }
        }
    }

    private static RedactingStream.Redactor redactor(Context context) {
        AccountMask account = AccountMask.forContext(context);
        return line -> account.apply(SecretRedactor.redact(line));
    }
}
