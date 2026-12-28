package app.revanced.extension.soundcloud.login;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.debug.LogExport;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Lang;

/**
 * The "sign-in does not work?" pill of the sign-in screen: what to do when SoundCloud answers a sign-in with something
 * else than the app, most often when a Google account is not linked to the SoundCloud account of that address (SoundCloud
 * then shows its registration form, the video of #120), and the way to the logs, which now say where the sign-in stopped
 * ({@link SignInStages}). Shown next to "Save logs" by {@link LoginLogsButton}.
 * <p>
 * The advice includes what the phone says right now (#204): Private DNS on top of a VPN (it wins over the VPN's DNS and
 * breaks the sign-in), the official SoundCloud taking the returning link, and the page translation.
 */
final class SignInHelp {
    /** The original app: installed next to Arsound, it may take the sign-in link back from the browser. */
    private static final String OFFICIAL_SOUNDCLOUD = "com.soundcloud.android";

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
                                    + "to us. The log now says where SoundCloud stopped and what it answered.")
                            + environmentHints(activity))
                    .setPositiveButton(Lang.text("Понятно", "OK"), null)
                    .setNeutralButton(Lang.text("Сменить аккаунт в браузере", "Switch browser session"),
                            (dialog, which) -> openBrowserLogout(activity))
                    .setNegativeButton(Lang.text("Сохранить логи", "Save logs"),
                            (dialog, which) -> LogExport.save(activity, false))
                    .show();
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: the help was not shown", ex);
        }
    }

    /** Opens SoundCloud's sign-out page in the browser so a stuck auto-login session can be changed. */
    private static void openBrowserLogout(Activity activity) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://soundcloud.com/logout")));
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: could not open browser sign-out page", ex);
        }
    }

    /** Pure helper: VPN exists on the phone, but Arsound's active route is not using it (split tunneling, #257). */
    static boolean isSplitTunnelVpn(boolean activeHasVpn, boolean anyNetworkHasVpn) {
        return !activeHasVpn && anyNetworkHasVpn;
    }

    enum FailureHint { OFFLINE, NETWORK, TOKEN, NONE }

    static FailureHint failureHint(String failure) {
        if (failure == null) return FailureHint.NONE;
        switch (failure.substring(failure.lastIndexOf('$') + 1)) {
            case "NetworkUnavailable": return FailureHint.OFFLINE;
            case "NetworkError": return FailureHint.NETWORK;
            case "FailedToFetchToken": return FailureHint.TOKEN;
            default: return FailureHint.NONE;
        }
    }

    /** What this phone's settings say about the sign-in, one hint per paragraph; empty when nothing is known. */
    private static String environmentHints(Activity activity) {
        List<String> hints = new ArrayList<>();
        FailureHint hint = failureHint(SignInStages.lastFailure());
        if (hint == FailureHint.OFFLINE) {
            hints.add(Lang.text(
                    "При последней попытке входа не было подключения к интернету. Проверьте Wi-Fi или мобильную сеть и повторите вход.",
                    "There was no internet connection when you last tried to sign in. Check Wi-Fi or mobile data and try again."));
        } else if (hint == FailureHint.NETWORK) {
            hints.add(Lang.text(
                    "При входе произошла сетевая ошибка. Проверьте подключение к интернету и доступ к SoundCloud.",
                    "A network error interrupted sign-in. Check your internet connection and access to SoundCloud."));
        } else if (hint == FailureHint.TOKEN) {
            hints.add(Lang.text(
                    "Arsound не удалось получить токен входа. Проверьте настройки DNS. Если используете VPN, убедитесь, что он включён для Arsound.",
                    "Arsound could not fetch the sign-in token. Check your DNS settings. If you use a VPN, make sure it covers Arsound."));
        }
        try {
            ConnectivityManager manager = activity.getSystemService(ConnectivityManager.class);
            Network active = manager == null ? null : manager.getActiveNetwork();
            NetworkCapabilities capabilities = active == null ? null : manager.getNetworkCapabilities(active);
            LinkProperties properties = active == null ? null : manager.getLinkProperties(active);
            boolean vpn = capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            boolean anyVpn = vpn;
            if (!vpn && manager != null) {
                for (Network network : manager.getAllNetworks()) {
                    NetworkCapabilities netCaps = manager.getNetworkCapabilities(network);
                    if (netCaps != null && netCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        anyVpn = true;
                        break;
                    }
                }
            }
            if (isSplitTunnelVpn(vpn, anyVpn)) {
                hints.add(Lang.text(
                        "На телефоне включён VPN, но Arsound идёт в обход него (раздельное туннелирование). "
                                + "Браузер открывает SoundCloud через VPN, а сам Arsound — без него, поэтому вход "
                                + "срывается. Добавьте Arsound в список VPN или выключите раздельное туннелирование "
                                + "на время входа.",
                        "A VPN is on, but Arsound is excluded from it (split tunneling). The browser reaches "
                                + "SoundCloud through the VPN while Arsound does not, so the sign-in fails. Include "
                                + "Arsound in your VPN or turn off split tunneling while signing in."));
            }
            boolean privateDns = Build.VERSION.SDK_INT >= 28 && properties != null && properties.isPrivateDnsActive();
            if (vpn && privateDns) {
                String server = properties.getPrivateDnsServerName();
                String named = server == null ? "" : " (" + server + ")";
                hints.add(Lang.text(
                        "Включены VPN и «Частный DNS»" + named + ". Частный DNS главнее DNS VPN и часто ломает вход: "
                                + "выключите его на время входа.",
                        "A VPN and Private DNS are on" + named + ". Private DNS wins over the VPN's DNS and often "
                                + "breaks the sign-in: turn it off while signing in."));
            }
            if (vpn) {
                hints.add(Lang.text(
                        "Если не помогает, смените сервер VPN или попробуйте другой браузер.",
                        "If that does not help, change the VPN server or try another browser."));
            }
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: could not read the network", ex);
        }
        try {
            activity.getPackageManager().getPackageInfo(OFFICIAL_SOUNDCLOUD, 0);
            hints.add(Lang.text(
                    "Установлен официальный SoundCloud: при возврате из браузера выбирайте Arsound, иначе код "
                            + "входа уйдёт ему.",
                    "The official SoundCloud is installed: when the browser comes back, choose Arsound, or the "
                            + "sign-in code goes to it."));
        } catch (PackageManager.NameNotFoundException ignored) {
            // Not installed.
        }
        hints.add(Lang.text(
                "Если страница пишет «Our robots think you are a robot» (чаще при регистрации): смените сервер VPN "
                        + "и отключите блокировщик рекламы, либо создайте аккаунт на soundcloud.com в обычном браузере "
                        + "или через Google, а затем войдите здесь.",
                "If the page says \"Our robots think you are a robot\" (most often during sign-up): switch the VPN "
                        + "server and turn off any ad-blocker, or create the account on soundcloud.com in a regular "
                        + "browser or via Google, then sign in here."));
        hints.add(Lang.text(
                "Если браузер сразу возвращает обратно и не даёт выбрать способ входа или регистрации — в нём "
                        + "уже сохранён вход в SoundCloud. Нажмите «Сменить аккаунт в браузере» ниже (или очистите "
                        + "cookie для soundcloud.com в браузере) и попробуйте снова.",
                "If the browser immediately bounces back without letting you choose a sign-in or sign-up method, "
                        + "it already has a saved SoundCloud session. Tap \"Switch browser session\" below (or clear "
                        + "cookies for soundcloud.com in your browser) and try again."));
        hints.add(Lang.text(
                "Если страница входа открылась на русском, отключите автоперевод страницы.",
                "If the sign-in page is translated, turn the page translation off."));
        return "\n\n" + String.join("\n\n", hints);
    }
}
