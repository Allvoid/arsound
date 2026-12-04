package app.revanced.extension.soundcloud.debug;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Lang;
import app.revanced.extension.soundcloud.shared.Toasts;

/** "The logs are saved": where the file is, and a button that sends it. */
final class SavedLogsDialog {
    private SavedLogsDialog() {
    }

    /**
     * @param uri The saved file, or null if it cannot be shared (then only the path is shown).
     */
    static void show(Activity activity, String path, Uri uri) {
        ArsoundDialog dialog = new ArsoundDialog(activity)
                .setTitle(Lang.text("Журналы сохранены", "The logs are saved"))
                .setMessage(Lang.text("Файл: ", "File: ") + path + "\n\n"
                        + Lang.text("Отправьте этот файл разработчику.", "Send this file to the developer."));
        if (uri != null) {
            dialog.setNegativeButton(Lang.text("Закрыть", "Close"), null);
            dialog.setPositiveButton(Lang.text("Отправить", "Send"), (d, which) -> share(activity, path, uri));
        } else {
            dialog.setPositiveButton(android.R.string.ok, null);
        }
        dialog.show();
    }

    /**
     * Shares the saved log file. On Android 17 (API 37), {@code MediaStore.Downloads} URIs can throw
     * {@link SecurityException} when passed to {@link Intent#createChooser} via {@link Intent#setClipData}; fall back
     * to a plain {@code ACTION_SEND} without {@code ClipData} and finally to a toast so the app never crashes.
     */
    private static void share(Activity activity, String path, Uri uri) {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(null, uri));
        CharSequence title = Lang.text("Отправить журнал", "Send log");
        try {
            activity.startActivity(Intent.createChooser(send, title));
            return;
        } catch (SecurityException ex) {
            Logger.printException(() -> "SavedLogsDialog: share with ClipData rejected, retrying without ClipData", ex);
        } catch (RuntimeException ex) {
            Logger.printException(() -> "SavedLogsDialog: share failed", ex);
            Toasts.showLong(activity, Lang.text("Файл сохранён: ", "File saved: ") + path);
            return;
        }
        Intent fallback = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(Intent.createChooser(fallback, title));
        } catch (RuntimeException ex) {
            Logger.printException(() -> "SavedLogsDialog: fallback share failed", ex);
            Toasts.showLong(activity, Lang.text("Файл сохранён: ", "File saved: ") + path);
        }
    }

    /** The settings screen has nothing to save yet: the playback log starts after a restart, or is turned off. */
    static void showNoLogs(Activity activity) {
        new ArsoundDialog(activity)
                .setTitle(Lang.text("Журналов пока нет", "No logs yet"))
                .setMessage(PlaybackTimeline.isEnabled()
                        ? Lang.text("Журнал воспроизведения начнёт писаться после перезапуска приложения. "
                                + "Перезапустите SoundCloud, повторите проблему и нажмите кнопку снова.",
                        "The playback log starts after the app restarts. Restart SoundCloud, make the "
                                + "problem happen again and tap the button once more.")
                        : Lang.text("Журнал воспроизведения выключен ниже, в настройках для разработчика.",
                        "The playback log is turned off below, in the developer options."))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }
}
