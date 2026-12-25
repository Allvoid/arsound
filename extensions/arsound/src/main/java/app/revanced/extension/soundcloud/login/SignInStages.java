package app.revanced.extension.soundcloud.login;

import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.debug.SecretRedactor;

/**
 * What the log says about a sign-in that did not work: the answer the browser brought back and the answer SoundCloud
 * gave to it. Without these lines a "could not sign in" report shows only the dialog (support tickets #120, #119 and
 * #104): the sign-in of SoundCloud passes through a browser and a server, and the app itself never says where it stopped.
 * <p>
 * Two places are hooked ({@code misc/account/SignInStagesPatch}): the deep link that returns from the browser
 * ({@link #onAuthIntent}, called from {@code AuthenticationActivity.onNewIntent}) and the result SoundCloud made of it
 * ({@link #onWebAuthResult}, called from {@code AuthenticationViewModel}, whose answer is one of {@code Success},
 * {@code FailedToRegister}, {@code Failure}, {@code NetworkUnavailable}). The names of SoundCloud's own errors are what
 * tells the cases apart: {@code SignInError$Unauthorized} is the 401 of a refused session,
 * {@code WebAuthError$FailedToFetchMeObject} the 401 of the profile right after the token,
 * {@code SignUpError$EmailError$Taken} a sign-up with the address of an account that exists (the "Google leads to the
 * registration form" of #120), {@code WebAuthError$NetworkError} the network.
 * <p>
 * Nothing here writes a code, a token or an address of the user: the code of the callback and the tokens are replaced
 * by {@link SecretRedactor}, the address itself goes in as scheme and host only.
 */
public final class SignInStages {
    /** When the browser was opened for a sign-in (uptime), 0 when none is open; cleared by the returning link. */
    private static volatile long browserOpenedAt;
    private static volatile String browserPackage = "unknown";
    /** Last auth failure kind or error name observed in this session, for {@link SignInHelp}. */
    private static volatile String lastFailure;

    private SignInStages() {
    }

    static String lastFailure() {
        return lastFailure;
    }

    /**
     * Injection point: the custom tab is about to open ({@code RealNavigationResolver}, the browser package and the
     * address). Only the SoundCloud pages are noted: they are the sign-in, the rest of the custom tabs is noise.
     */
    public static void onBrowserStart(String browserPackage, Uri uri) {
        try {
            String host = uri == null ? null : uri.getHost();
            if (host == null || !host.contains("soundcloud.com")) return;
            SignInStages.browserPackage = browserPackage == null ? "none" : browserPackage;
            browserOpenedAt = SystemClock.uptimeMillis();
            lastFailure = null;
            Logger.printInfo(() -> "Sign-in: opening the browser " + SignInStages.browserPackage + " for " + host);
        } catch (Throwable ex) {
            Logger.printException(() -> "Sign-in: could not note the browser", ex);
        }
    }

    /**
     * Injection point: {@code AuthenticationActivity.onResume}. A deep link back delivers {@code onNewIntent} first,
     * which clears the mark ({@link #onAuthIntent}); a resume with the mark still set means the browser came back
     * without the {@code sc://auth} answer (the user closed it, or the page went elsewhere).
     */
    public static void onAuthenticationResumed() {
        try {
            long openedAt = browserOpenedAt;
            if (openedAt == 0) return;
            browserOpenedAt = 0;
            long waited = SystemClock.uptimeMillis() - openedAt;
            String browser = browserPackage;
            Logger.printInfo(() -> "Sign-in: back from the browser " + browser + " after " + waited
                    + " ms without the sc://auth answer");
        } catch (Throwable ex) {
            Logger.printException(() -> "Sign-in: could not note the return", ex);
        }
    }

    /**
     * Injection point: the app was opened by the address the sign-in page returns to ({@code sc://auth?...}). Says
     * whether the address carried a code (the browser came back), an error (SoundCloud refused), or neither (the page
     * went somewhere else: another host of the same scheme, or a link that opened the app by accident).
     */
    public static void onAuthIntent(Intent intent) {
        try {
            // The browser did come back: the return without an answer must not be reported on resume.
            browserOpenedAt = 0;
            if (intent == null) {
                Logger.printInfo(() -> "Sign-in: the app was opened without an intent");
                return;
            }
            Uri data = intent.getData();
            if (data == null) {
                Logger.printInfo(() -> "Sign-in: the app was opened without an address (action " + intent.getAction() + ")");
                return;
            }
            // The address without its query: the code and the tokens live there.
            String where = data.getScheme() + "://" + data.getHost() + (data.getPath() == null ? "" : data.getPath());
            List<String> names = new ArrayList<>();
            String error = null;
            String description = null;
            try {
                for (String name : data.getQueryParameterNames()) {
                    names.add(name);
                    if ("error".equals(name) || "error_code".equals(name)) error = data.getQueryParameter(name);
                    else if ("error_description".equals(name) || "error_message".equals(name)) {
                        description = data.getQueryParameter(name);
                    }
                }
            } catch (RuntimeException ignored) {
                // An address that cannot be taken apart still says which address it was.
            }
            String parameters = names.isEmpty() ? "none" : String.join(", ", names);
            String refused = error == null ? "" : "; the page said \"" + error + "\""
                    + (description == null ? "" : " (" + clip(description) + ")");
            Logger.printInfo(() -> "Sign-in: the browser came back to " + where + " with " + parameters + refused);
            if (names.contains("code")) app.revanced.extension.soundcloud.local.SavedPlaylist.onSignedIn();
        } catch (Throwable ex) {
            Logger.printException(() -> "Sign-in: could not read the answer of the browser", ex);
        }
    }

    /**
     * Injection point: SoundCloud's answer to the sign-in the browser made, as its own class of the answer says it
     * ({@code Success}, {@code FailedToRegister}, {@code Failure}, {@code NetworkUnavailable}); for a failure, the name
     * of SoundCloud's error inside it and its text, without tokens.
     */
    public static void onWebAuthResult(Object result) {
        try {
            if (result == null) {
                Logger.printInfo(() -> "Sign-in: SoundCloud's answer is empty");
                return;
            }
            final String kind = simpleName(result.getClass());
            final String stage = stageOf(kind);
            if ("Success".equals(kind)) {
                lastFailure = null;
                Logger.printInfo(() -> "Sign-in: SoundCloud let the account in (the browser's token was taken)");
                app.revanced.extension.soundcloud.local.SavedPlaylist.onSignedIn();
                return;
            }
            Object error = null;
            if ("Failure".equals(kind) || "FailedToRegister".equals(kind)) {
                Object event = field(result, kindsOfFailure(kind));
                if (event != null) error = field(event, "error", "a");
            }
            // Keep the error type separate from arbitrary text in the diagnostic log.
            lastFailure = error == null ? kind : simpleName(error.getClass());
            final String why = error == null ? "" : reasonOf(error);
            Logger.printInfo(() -> "Sign-in: SoundCloud's answer is \"" + kind + "\"" + stage + why);
        } catch (Throwable ex) {
            Logger.printException(() -> "Sign-in: could not read SoundCloud's answer", ex);
        }
    }

    /** What each kind of answer means as a step of the sign-in. */
    private static String stageOf(String kind) {
        switch (kind) {
            case "FailedToRegister":
                return " (the browser gave a token, but SoundCloud did not take the account)";
            case "Failure":
                return " (the browser's sign-in did not get as far as a token)";
            case "NetworkUnavailable":
                return " (the phone had no network for the browser)";
            case "Initial":
                return " (nothing was answered yet)";
            default:
                return "";
        }
    }

    /**
     * The fields of an answer that hold SoundCloud's error: {@code trackingEvent} of {@code Failure}, and
     * {@code erroredEvent} of {@code FailedToRegister} (the names are the class's own, kept by SoundCloud).
     */
    private static String[] kindsOfFailure(String kind) {
        return "Failure".equals(kind) ? new String[]{"trackingEvent", "a"} : new String[]{"erroredEvent", "b"};
    }

    /**
     * The name of SoundCloud's error and its text: the answer holds an {@code ErroredEvent} whose first field is the
     * {@code Error} itself. Read by reflection and read defensively: a shape that changed only leaves the line shorter.
     */
    private static String reasonOf(Object error) {
        String name = simpleName(error.getClass());
        String text = textOf(error);
        return ": " + name + (text.isEmpty() ? "" : " \"" + text + "\"");
    }

    /** The text of an error object: its own text field, kept short and with the secrets taken out. */
    private static String textOf(Object error) {
        for (Class<?> type = error.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType() != String.class) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(error);
                    if (value instanceof String && !((String) value).isEmpty()) return clip((String) value);
                } catch (RuntimeException | IllegalAccessException ignored) {
                    // An unreadable field says nothing; the name of the error still does.
                }
            }
        }
        return "";
    }

    private static Object field(Object target, String... names) {
        if (target == null) return null;
        for (String name : names) {
            for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(target);
                } catch (NoSuchFieldException ignored) {
                    // Another name of the same field in this version; the next one is tried.
                } catch (RuntimeException | IllegalAccessException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    /** {@code ErroredEvent$Error$WebAuthError$FailedToFetchMeObject} as {@code WebAuthError$FailedToFetchMeObject}. */
    static String simpleName(Class<?> type) {
        String name = type.getName();
        int error = name.indexOf("ErroredEvent$Error$");
        if (error >= 0) name = name.substring(error + "ErroredEvent$Error$".length());
        else {
            int inner = name.lastIndexOf('$');
            if (inner >= 0) name = name.substring(inner + 1);
        }
        return name;
    }

    /** The text as far as the log can keep it, with what lets someone sign in as the user taken out. */
    static String clip(String text) {
        String redacted = SecretRedactor.redact(text).replace('\n', ' ').replace('\r', ' ');
        return redacted.length() <= MAX_TEXT ? redacted : redacted.substring(0, MAX_TEXT) + "…";
    }

    private static final int MAX_TEXT = 200;
}
