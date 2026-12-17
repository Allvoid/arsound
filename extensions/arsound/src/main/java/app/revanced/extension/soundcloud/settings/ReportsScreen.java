package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.widget.LinearLayout;

import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.debug.ErrorReports;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;

/**
 * Error reports: the consent switch, sending a report now, and the queue. The work is in
 * {@code debug.ErrorReports}: this screen only shows it and passes the user's choices on.
 */
final class ReportsScreen extends SectionScreen {
    static final String ID = "reports";

    ReportsScreen(SettingsUi ui) {
        super(ui);
    }

    @Override
    String id() {
        return ID;
    }

    @Override
    String title() {
        return text("Отчёты об ошибках", "Error reports");
    }

    @Override
    String description() {
        return text("Отправка журналов сбоев разработчику", "Sending crash logs to the developer");
    }

    @Override
    String summary() {
        return BoolSettings.ERROR_REPORTS_ENABLED.get()
                ? text("Отправка включена", "Sending is on")
                : text("Отправка выключена", "Sending is off");
    }

    @Override
    String iconKey() {
        return "log";
    }

    @Override
    void fill(LinearLayout list) {
        list.addView(ui.createSubHeading(text("Отчёты об ошибках", "Error reports")));
        list.addView(ui.createToggleRow(
                text("Отправлять отчёты об ошибках", "Send error reports"),
                text("Отчёты о сбоях выключены по умолчанию. Если включить, приложение отправит на arapplications.ru "
                                + "журнал приложения, сведения о телефоне и сети и причину сбоя. Ник, почта, токены, пароли "
                                + "и cookie скрываются. После подтверждения сервера отчёт удаляется. Выключение очищает очередь отчётов.",
                        "Crash reports are off by default. When enabled, the app sends its log, device and network details "
                                + "and the cause of the crash to arapplications.ru. Your username, email, tokens, passwords "
                                + "and cookies are masked. Reports are deleted after confirmation. Turning this off clears pending reports."),
                BoolSettings.ERROR_REPORTS_ENABLED,
                (button, checked) -> {
                    if (checked) ErrorReports.onConsentGiven(activity);
                    else ErrorReports.clearQueue(activity);
                }).icon("log"));

        list.addView(ui.createActionRow(
                text("Отправить отчёт разработчику", "Send a report to the developer"),
                text("Покажет, что именно уйдёт, и даст добавить комментарий.",
                        "Shows exactly what will be sent and lets you add a comment."),
                view -> ReportDialog.show(ui)).icon("export"));

        ActionRow queueRow = ui.createActionRow(
                text("Очередь отправки", "The sending queue"),
                text("Считаю…", "Counting…"),
                view -> openQueue());
        list.addView(queueRow.icon("update"));
        // The queue is a folder: count it off the UI thread and fill the row when the number is there.
        ui.fillInBackground(() -> {
            int count = ErrorReports.queuedCount(activity);
            Utils.runOnMainThread(() -> queueRow.description().setText(queuedText(count)));
        });
    }

    private void openQueue() {
        ui.fillInBackground(() -> {
            int count = ErrorReports.queuedCount(activity);
            Utils.runOnMainThread(() -> {
                // The count takes a moment: the settings screen may be closing by now, and a dialog on a
                // finished activity is a BadTokenException.
                if (activity.isFinishing() || activity.isDestroyed()) return;
                new ArsoundDialog(activity)
                        .setTitle(text("Очередь отправки", "The sending queue"))
                        .setMessage(queuedText(count) + " " + text(
                                "Отправка только онлайн. После ошибки повтор через 48 часов, после трёх ошибок подряд — раз в неделю. Выключение очищает очередь отчётов.",
                                "Uploads require internet access. Retries wait 48 hours, then a week after three consecutive failures. Turning this off clears pending reports."))
                        .setPositiveButton(text("Отправить сейчас", "Send now"),
                                (dialog, which) -> ErrorReports.sendNow(activity, true))
                        .setNegativeButton(text("Закрыть", "Close"), null)
                        .show();
            });
        });
    }

    private static String queuedText(int count) {
        return count == 0
                ? text("Очередь пуста", "The queue is empty")
                : text("Ждут отправки: ", "Waiting to be sent: ") + count;
    }
}
