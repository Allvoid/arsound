package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.debug.ErrorReports;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;

/**
 * "Send a report to the developer": the comment, what exactly will be sent, and the button that puts it in the queue.
 * The report is put together once, in the background, and the preview is read from that same file: what is shown is
 * what is sent.
 */
final class ReportDialog {
    /** The preview shows the start; the whole text goes. A crash log can be many megabytes. */
    private static final int PREVIEW_CHARS = 8000;

    private ReportDialog() {
    }

    static void show(SettingsUi ui) {
        if (!ErrorReports.isConsentEnabled(ui.activity)) {
            askConsent(ui, () -> show(ui));
            return;
        }
        showWithConsent(ui);
    }

    /** Nothing is sent without consent: the switch is asked for first, and the dialog follows a yes. */
    private static void askConsent(SettingsUi ui, Runnable then) {
        new ArsoundDialog(ui.activity)
                .setTitle(text("Отправлять отчёты об ошибках?", "Send error reports?"))
                .setMessage(text(
                        "Без согласия отчёт не отправляется и не ставится в очередь. Отчёт уходит на arapplications.ru "
                                + "с ником и почтой аккаунта, токенами, паролями и cookie, скрытыми перед отправкой.",
                        "Without consent a report is neither sent nor queued. It goes to arapplications.ru with the " +
                                "account's name and e-mail, tokens, passwords and cookies hidden before it leaves."))
                .setPositiveButton(text("Включить", "Turn on"), (dialog, which) -> {
                    ErrorReports.setConsentEnabled(ui.activity, true);
                    then.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void showWithConsent(SettingsUi ui) {
        EditText comment = new EditText(ui.activity);
        comment.setHint(text("Комментарий (необязательно)", "Comment (optional)"));
        comment.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2000)});

        TextView preview = ui.createText("Body.Secondary",
                text("Собираю отчёт…", "Putting the report together…"));
        preview.setTypeface(Typeface.MONOSPACE);
        preview.setTextSize(10);

        LinearLayout column = ui.createColumn();
        column.setPadding(ui.dp(24), ui.dp(4), ui.dp(24), 0);
        column.addView(comment);
        column.addView(preview);

        ErrorReports.Draft[] draft = new ErrorReports.Draft[1];
        boolean[] closed = new boolean[1];
        Dialog[] shown = new Dialog[1];
        shown[0] = new ArsoundDialog(ui.activity)
                .setTitle(text("Отчёт разработчику", "Report to the developer"))
                .setMessage(text("Уходит на arapplications.ru, только с вашего согласия. Ник и почта аккаунта, "
                                + "токены, пароли и cookie скрыты.",
                        "Goes to arapplications.ru, only with your consent. The account's name and e-mail, tokens, "
                                + "passwords and cookies are hidden."))
                .setView(column)
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> discard(draft))
                .setOnDismissListener(dialog -> {
                    // Closed by the back button or a tap outside: the draft goes as well.
                    closed[0] = true;
                    discard(draft);
                })
                .setPositiveButtonKeepingOpen(text("Отправить", "Send"), (dialog, which) -> {
                    ErrorReports.Draft ready = draft[0];
                    if (ready == null) {
                        Toast.makeText(ui.activity, text("Отчёт ещё собирается", "The report is still being put together"),
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    draft[0] = null;
                    String commentText = comment.getText().toString();
                    // The queue is a folder: publishing renames and writes files, so it runs off the UI thread.
                    Utils.runOnBackgroundThread(() -> {
                        try {
                            ready.publish(commentText);
                            Utils.runOnMainThread(() -> {
                                Toast.makeText(ui.activity, text("Отчёт поставлен в очередь", "The report is queued"),
                                        Toast.LENGTH_SHORT).show();
                                dialog.dismiss();
                            });
                        } catch (Exception error) {
                            Utils.runOnMainThread(() -> {
                                // Leave the draft available for another attempt.
                                if (closed[0]) {
                                    Utils.runOnBackgroundThread(ready::discard);
                                    return;
                                }
                                draft[0] = ready;
                                Toast.makeText(ui.activity,
                                        text("Не удалось поставить отчёт в очередь: ", "Could not queue the report: ")
                                                + error.getMessage(), Toast.LENGTH_LONG).show();
                            });
                        }
                    });
                })
                .show();
        if (!shown[0].isShowing()) return;
        TextView send = ArsoundDialog.getButton(shown[0], DialogInterface.BUTTON_POSITIVE);
        if (send != null) send.setEnabled(false);

        ErrorReports.startDraft(ui.activity, new ErrorReports.DraftCallback() {
            @Override
            public void ready(ErrorReports.Draft ready) {
                if (closed[0]) {
                    Utils.runOnBackgroundThread(ready::discard);
                    return;
                }
                draft[0] = ready;
                // The preview reads the draft file: off the UI thread, then the views are filled.
                Utils.runOnBackgroundThread(() -> {
                    String body = ready.preview(PREVIEW_CHARS);
                    Utils.runOnMainThread(() -> {
                        if (closed[0]) return;
                        if (body.isEmpty()) {
                            Toast.makeText(ui.activity, text("Не удалось прочитать отчёт", "Could not read the report"),
                                    Toast.LENGTH_LONG).show();
                            shown[0].dismiss();
                            return;
                        }
                        preview.setText(body);
                        if (send != null) send.setEnabled(true);
                    });
                });
            }

            @Override
            public void failed(Exception error) {
                if (closed[0]) return;
                shown[0].dismiss();
                Toast.makeText(ui.activity,
                        text("Не удалось собрать отчёт: ", "Could not put the report together: ") + error.getMessage(),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private static void discard(ErrorReports.Draft[] draft) {
        if (draft[0] == null) return;
        ErrorReports.Draft ready = draft[0];
        draft[0] = null;
        Utils.runOnBackgroundThread(ready::discard);
    }
}
