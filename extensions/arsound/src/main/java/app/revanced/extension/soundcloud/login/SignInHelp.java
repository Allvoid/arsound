package app.revanced.extension.soundcloud.login;

import android.app.Activity;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.debug.LogExport;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Lang;

/**
 * The "sign-in does not work?" pill of the sign-in screen: what to do when SoundCloud answers a sign-in with something
 * else than the app, most often when a Google account is not linked to the SoundCloud account of that address (SoundCloud
 * then shows its registration form, the video of #120), and the way to the logs, which now say where the sign-in stopped
 * ({@link SignInStages}). Shown next to "Save logs" by {@link LoginLogsButton}.
 */
final class SignInHelp {
    private SignInHelp() {
    }

    static void show(Activity activity) {
        try {
            new ArsoundDialog(activity)
                    .setTitle(Lang.text("Вход не проходит?", "The sign-in does not work?"))
                    .setMessage(Lang.text(
                            "Чаще всего так бывает, когда аккаунт SoundCloud создан по почте и паролю, а вход вы "
                                    + "делаете через Google: SoundCloud не связывает такой аккаунт с Google сам и "
                                    + "показывает форму регистрации.\n\n"
                                    + "1. Войдите адресом и паролем этого аккаунта — вход через Google тогда не нужен.\n"
                                    + "2. Хотите входить через Google — привяжите его к этому аккаунту в настройках "
                                    + "аккаунта на soundcloud.com, потом вернитесь сюда.\n\n"
                                    + "Если не помогает: сохраните логи (кнопка рядом) и пришлите их нам. В журнале "
                                    + "теперь видно, на каком шаге SoundCloud остановился и что он ответил.",
                            "Most often this happens when the SoundCloud account was made with an email and a "
                                    + "password, and the sign-in is made with Google: SoundCloud does not link such an "
                                    + "account to Google by itself and shows the registration form instead.\n\n"
                                    + "1. Sign in with the address and the password of that account — Google is not "
                                    + "needed then.\n"
                                    + "2. Want to use Google — link it to that account in its settings on "
                                    + "soundcloud.com, then come back here.\n\n"
                                    + "If that does not help: save the logs (the button next to this one) and send them "
                                    + "to us. The log now says where SoundCloud stopped and what it answered."))
                    .setPositiveButton(Lang.text("Понятно", "OK"), null)
                    .setNegativeButton(Lang.text("Сохранить логи", "Save logs"),
                            (dialog, which) -> LogExport.save(activity, false))
                    .show();
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: the help was not shown", ex);
        }
    }
}
