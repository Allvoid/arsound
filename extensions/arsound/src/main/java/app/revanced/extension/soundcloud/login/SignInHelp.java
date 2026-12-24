package app.revanced.extension.soundcloud.login;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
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
                    .setNegativeButton(Lang.text("Сохранить логи", "Save logs"),
                            (dialog, which) -> LogExport.save(activity, false))
                    .show();
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: the help was not shown", ex);
        }
    }

    /** Pure helper: VPN exists on the phone, but Arsound's active route is not using it (split tunneling, #257). */
    static boolean isSplitTunnelVpn(boolean activeHasVpn, boolean anyNetworkHasVpn) {
        return !activeHasVpn && anyNetworkHasVpn;
    }

    /** Pure helper: last web-auth error points to Arsound itself failing to reach SoundCloud after browser return. */
    static boolean isTokenFetchOrNetworkFailure(String failure) {
        if (failure == null) return false;
        return failure.contains("FailedToFetchToken")
                || failure.contains("NetworkError")
                || failure.contains("NetworkUnavailable");
    }

    /** What this phone's settings say about the sign-in, one hint per paragraph; empty when nothing is known. */
    private static String environmentHints(Activity activity) {
        List<String> hints = new ArrayList<>();
        if (isTokenFetchOrNetworkFailure(SignInStages.lastFailure())) {
            hints.add(Lang.text(
                    "Последняя попытка оборвалась при получении токена: браузер вернулся в Arsound, но само "
                            + "приложение не смогло связаться с сервером SoundCloud. Обычно это блокировка DNS или "
                            + "VPN не охватывает Arsound.",
                    "The last attempt failed while fetching the token: the browser returned to Arsound, but Arsound "
                            + "itself could not reach SoundCloud's server. This is usually a DNS block or a VPN not "
                            + "covering Arsound."));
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
                "Если страница входа открылась на русском, отключите автоперевод страницы.",
                "If the sign-in page is translated, turn the page translation off."));
        return "\n\n" + String.join("\n\n", hints);
    }
}
