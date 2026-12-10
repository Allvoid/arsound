package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.widget.LinearLayout;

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
                text("По умолчанию выключено: без вашего согласия ничего не отправляется и не ставится в очередь. "
                                + "С согласия приложение при сбое отправляет отчёт на arapplications.ru: журнал приложения, "
                                + "сведения о телефоне и сети и ошибку, из-за которой оно закрылось. Ник и почта аккаунта, "
                                + "токены, пароли и cookie скрываются перед отправкой. Неудачная отправка повторяется с "
                                + "паузами (до нескольких часов), успешная удаляет отчёт из очереди. Выключение удаляет очередь.",
                        "Off by default: nothing is sent or even queued without your consent. With it, the app sends a "
                                + "report of a crash to arapplications.ru: the app's log, some facts about the phone and the "
                                + "network, and the error that closed it. The account's name and e-mail, tokens, passwords "
                                + "and cookies are hidden before sending. A failed sending is retried with pauses (up to "
                                + "several hours), a successful one deletes the report from the queue. Turning this off "
                                + "deletes the queue."),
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

        list.addView(ui.createActionRow(
                text("Очередь отправки", "The sending queue"),
                queuedText(),
                view -> new ArsoundDialog(activity)
                        .setTitle(text("Очередь отправки", "The sending queue"))
                        .setMessage(queuedText() + " " + text(
                                "Отправка повторяется при неудаче с паузами (до нескольких часов). Выключение переключателя выше удаляет очередь.",
                                "A failed sending is retried with pauses (up to several hours). Turning the switch above off deletes the queue."))
                        .setPositiveButton(text("Отправить сейчас", "Send now"), (dialog, which) -> ErrorReports.sendNow(activity))
                        .setNegativeButton(text("Закрыть", "Close"), null)
                        .show()).icon("update"));
    }

    private String queuedText() {
        int count = ErrorReports.queuedCount(activity);
        return count == 0
                ? text("Очередь пуста", "The queue is empty")
                : text("Ждут отправки: ", "Waiting to be sent: ") + count;
    }
}
