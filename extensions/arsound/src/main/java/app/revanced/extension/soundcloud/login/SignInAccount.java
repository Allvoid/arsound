package app.revanced.extension.soundcloud.login;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.AccountManagerCallback;
import android.accounts.AccountManagerFuture;
import android.accounts.AuthenticatorDescription;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Lang;
import app.revanced.extension.soundcloud.shared.Reflect;
import app.revanced.extension.soundcloud.shared.Toasts;

/**
 * SoundCloud's sign-in puts the new account into Android's account manager ({@code AccountOperations}, patched by
 * {@code misc/account/SignInAccountPatch}). Android can refuse it with a bare {@code false}: then SoundCloud shows only
 * "Could not sign in. Try again", although the token was already received.
 * <p>
 * Android 14 / HyperOS refuses ({@code AccountManagerService.addAccountInternal}) when the user is locked, when a row
 * with the same name and type is already in its database but hidden from the app, when the phone holds more than 100
 * accounts of all apps, or when the system account service fails to insert the row. First we retry under alternate
 * names; if Android still refuses every name, we store the account in Arsound's private {@link FallbackAccountStore}
 * and transparently serve SoundCloud's {@code AccountManager} reads/writes/removals from it so sign-in succeeds anyway.
 */
@SuppressWarnings("unused")
public final class SignInAccount {
    /** How many other names are tried after the usual one is refused. */
    static final int ALTERNATE_NAMES = 3;
    /** Android's own limit on the length of an account name. */
    static final int MAX_NAME_LENGTH = 200;
    /** SoundCloud shows its own error dialog after the refusal: Arsound's explanation comes above it. */
    private static final long EXPLAIN_DELAY_MS = 900;

    /** The sign-in screen on top, to show the explanation over; set by {@link LoginLogsButton}. */
    private static WeakReference<Activity> signInScreen = new WeakReference<>(null);
    /** SoundCloud's {@code AccountOperations} singleton, used to run {@code UserDataPurger} when removing a fallback account. */
    private static volatile WeakReference<Object> accountOperationsRef = new WeakReference<>(null);

    private SignInAccount() {
    }

    static void onSignInScreen(Activity activity) {
        signInScreen = new WeakReference<>(activity);
    }

    /** Injection point: remembers {@code AccountOperations} so fallback logout can invoke {@code UserDataPurger}. */
    public static void onAccountOperationsCreated(Object accountOperations) {
        if (accountOperations != null) accountOperationsRef = new WeakReference<>(accountOperations);
    }

    /**
     * Injection point: replaces {@code AccountManager.addAccountExplicitly} in SoundCloud's sign-in. Returns the
     * account that went in (the given one, one under another name, or one kept in {@link FallbackAccountStore}),
     * or null when neither Android nor local fallback could store it.
     */
    public static Account add(AccountManager manager, Account account, String password, Bundle extras) {
        Context context = Utils.getContext();
        try {
            if (manager.addAccountExplicitly(account, password, extras)) {
                FallbackAccountStore.clear(context);
                return account;
            }
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: addAccountExplicitly threw", ex);
        }

        Logger.printInfo(() -> "Sign-in: Android refused to add the account; " + describe(manager, account));
        for (int attempt = 1; attempt <= ALTERNATE_NAMES; attempt++) {
            String name = alternateName(account.name, attempt);
            if (name == null) break;
            Account other = new Account(name, account.type);
            try {
                if (manager.addAccountExplicitly(other, password, extras)) {
                    FallbackAccountStore.clear(context);
                    Logger.printInfo(() -> "Sign-in: added under another name (" + name.length()
                            + " chars): Android keeps a hidden account under the usual one");
                    return other;
                }
            } catch (RuntimeException ex) {
                Logger.printException(() -> "Sign-in: adding under another name failed", ex);
                break;
            }
        }
        Logger.printInfo(() -> "Sign-in: Android refused every name too; " + describe(manager, account));
        if (FallbackAccountStore.saveAccount(context, account)) {
            Logger.printInfo(() -> "Sign-in: stored account in Arsound local fallback store");
            return account;
        }
        explainLater();
        return null;
    }

    /** Injection point: SoundCloud's sign-in goes on as if {@code addAccountExplicitly} returned this. */
    public static boolean added(Object account) {
        return account != null;
    }

    /** Injection point: replaces {@code AccountManager.getAccountsByType} in SoundCloud's account code. */
    public static Account[] getAccountsByType(AccountManager manager, String type) {
        Account[] accounts = null;
        try {
            accounts = manager.getAccountsByType(type);
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: getAccountsByType failed", ex);
        }
        if (accounts != null && accounts.length > 0) return accounts;
        Account fallback = FallbackAccountStore.getAccount(Utils.getContext(), type);
        if (fallback != null) return new Account[]{fallback};
        return accounts != null ? accounts : new Account[0];
    }

    /** Injection point: replaces {@code AccountManager.setUserData} in SoundCloud's account code. */
    public static void setUserData(AccountManager manager, Account account, String key, String value) {
        Context context = Utils.getContext();
        if (FallbackAccountStore.owns(context, account)) {
            FallbackAccountStore.setUserData(context, account, key, value);
            return;
        }
        manager.setUserData(account, key, value);
    }

    /** Injection point: replaces {@code AccountManager.getUserData} in SoundCloud's account code. */
    public static String getUserData(AccountManager manager, Account account, String key) {
        Context context = Utils.getContext();
        if (FallbackAccountStore.owns(context, account)) {
            return FallbackAccountStore.getUserData(context, account, key);
        }
        return manager.getUserData(account, key);
    }

    /** Injection point: replaces {@code AccountManager.setAuthToken} in SoundCloud's account code. */
    public static void setAuthToken(AccountManager manager, Account account, String authTokenType, String authToken) {
        Context context = Utils.getContext();
        if (FallbackAccountStore.owns(context, account)) {
            FallbackAccountStore.setAuthToken(context, account, authTokenType, authToken);
            return;
        }
        manager.setAuthToken(account, authTokenType, authToken);
    }

    /** Injection point: replaces {@code AccountManager.peekAuthToken} in SoundCloud's account code. */
    public static String peekAuthToken(AccountManager manager, Account account, String authTokenType) {
        Context context = Utils.getContext();
        if (FallbackAccountStore.owns(context, account)) {
            return FallbackAccountStore.peekAuthToken(context, account, authTokenType);
        }
        return manager.peekAuthToken(account, authTokenType);
    }

    /** Injection point: replaces {@code AccountManager.removeAccountExplicitly} in SoundCloud's account code. */
    public static boolean removeAccountExplicitly(AccountManager manager, Account account) {
        Context context = Utils.getContext();
        if (FallbackAccountStore.owns(context, account)) {
            FallbackAccountStore.clear(context);
            return true;
        }
        return manager.removeAccountExplicitly(account);
    }

    /** Injection point: replaces {@code AccountManager.removeAccount} in SoundCloud's account code. */
    @SuppressWarnings("deprecation")
    public static AccountManagerFuture<Boolean> removeAccount(
            AccountManager manager, Account account, AccountManagerCallback<Boolean> callback, Handler handler) {
        Context context = Utils.getContext();
        if (!FallbackAccountStore.owns(context, account)) {
            return manager.removeAccount(account, callback, handler);
        }
        FallbackAccountStore.clear(context);
        Logger.printInfo(() -> "Sign-in: removed fallback account, running user data purge");
        triggerFallbackPurge();
        AccountManagerFuture<Boolean> future = new CompletedAccountFuture();
        if (callback != null) {
            Handler target = handler != null ? handler : new Handler(Looper.getMainLooper());
            target.post(() -> callback.run(future));
        }
        return future;
    }

    /** Injection point: skips system sync registration for a local fallback account that Android does not know about. */
    public static void setIsSyncable(Account account, String authority, int syncable) {
        if (FallbackAccountStore.owns(Utils.getContext(), account)) return;
        ContentResolver.setIsSyncable(account, authority, syncable);
    }

    /** Injection point: skips system sync registration for a local fallback account. */
    public static void setSyncAutomatically(Account account, String authority, boolean sync) {
        if (FallbackAccountStore.owns(Utils.getContext(), account)) return;
        ContentResolver.setSyncAutomatically(account, authority, sync);
    }

    /** Injection point: skips periodic sync registration for a local fallback account. */
    public static void addPeriodicSync(Account account, String authority, Bundle extras, long pollFrequency) {
        if (FallbackAccountStore.owns(Utils.getContext(), account)) return;
        ContentResolver.addPeriodicSync(account, authority, extras, pollFrequency);
    }

    /**
     * Runs SoundCloud's {@code UserDataPurger} when a fallback account is removed (Android's
     * {@code AuthenticatorService.getAccountRemovalAllowed} is not invoked for accounts outside {@code AccountManager}).
     */
    private static void triggerFallbackPurge() {
        Utils.runOnBackgroundThread(() -> {
            try {
                Object ops = accountOperationsRef.get();
                if (ops == null) {
                    Logger.printInfo(() -> "Sign-in: no AccountOperations reference for fallback purge");
                    return;
                }
                Field purgerField = Reflect.field(ops.getClass(),
                        f -> f.getType().getName().endsWith(".UserDataPurger"));
                if (purgerField == null) return;
                Object purger = purgerField.get(ops);
                if (purger == null) return;
                Method purgeMethod = Reflect.method(purger.getClass(),
                        m -> m.getParameterTypes().length == 0
                                && m.getReturnType().getName().contains("Completable"));
                if (purgeMethod == null) return;
                Object completable = purgeMethod.invoke(purger);
                if (completable != null) AccountSwitch.subscribePurge(completable);
            } catch (Throwable ex) {
                Logger.printException(() -> "Sign-in: fallback user data purge failed", ex);
            }
        });
    }

    private static final class CompletedAccountFuture implements AccountManagerFuture<Boolean> {
        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return false;
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public boolean isDone() {
            return true;
        }

        @Override
        public Boolean getResult() {
            return Boolean.TRUE;
        }

        @Override
        public Boolean getResult(long timeout, TimeUnit unit) {
            return Boolean.TRUE;
        }
    }

    /**
     * The name for the given retry: the usual one with " (2)", " (3)" and so on, cut so it stays within Android's
     * limit; null when nothing is left to add a number to.
     */
    static String alternateName(String name, int attempt) {
        if (name == null || name.isEmpty() || attempt < 1) return null;
        String suffix = " (" + (attempt + 1) + ")";
        int keep = Math.min(name.length(), MAX_NAME_LENGTH - suffix.length());
        if (keep <= 0) return null;
        return name.substring(0, keep) + suffix;
    }

    /** What the app can see of the refusal, for the logs (no account names: they are the user's). */
    private static String describe(AccountManager manager, Account account) {
        StringBuilder text = new StringBuilder();
        text.append("name length ").append(account.name == null ? -1 : account.name.length());
        try {
            text.append(", accounts of this type the app sees ").append(manager.getAccountsByType(account.type).length);
            text.append(", accounts of all apps the app sees ").append(manager.getAccounts().length);
            boolean hasAuth = false;
            for (AuthenticatorDescription desc : manager.getAuthenticatorTypes()) {
                if (account.type != null && account.type.equals(desc.type)) {
                    hasAuth = true;
                    break;
                }
            }
            text.append(", authenticator registered ").append(hasAuth);
        } catch (RuntimeException ex) {
            text.append(", accounts not readable: ").append(ex.getClass().getSimpleName());
        }
        try {
            Context context = Utils.getContext();
            UserManager users = context == null ? null : (UserManager) context.getSystemService(Context.USER_SERVICE);
            if (users != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                text.append(", user unlocked ").append(users.isUserUnlocked());
                text.append(", disallow modify ").append(users.hasUserRestriction(UserManager.DISALLOW_MODIFY_ACCOUNTS));
            }
        } catch (RuntimeException ignored) {
        }
        return text.toString();
    }

    private static void explainLater() {
        Utils.runOnMainThreadDelayed(SignInAccount::explain, EXPLAIN_DELAY_MS);
    }

    private static void explain() {
        String message = Lang.text(
                "SoundCloud пустил вас, но система Android на этом телефоне отказалась сохранить аккаунт. "
                        + "Это ошибка системы на устройстве, а не Arsound (в оригинальном SoundCloud будет та же ошибка) — "
                        + "писать в поддержку Arsound по ней не нужно.\n\n"
                        + "Возможные причины и что сделать:\n"
                        + "1. На телефоне больше 100 аккаунтов всех приложений (Google, Telegram и др.). "
                        + "Откройте Настройки → Аккаунты (на Xiaomi: «Аккаунты и синхронизация», это НЕ «Mi Аккаунт») "
                        + "и удалите лишние.\n"
                        + "2. Сбой системной службы аккаунтов Android / HyperOS (особенно если не даёт войти и в "
                        + "оригинальный SoundCloud или в «Mi Аккаунт» в настройках). Перезагрузите телефон, проверьте "
                        + "обновления системы или очистите лишние профили / Второе пространство.",
                "SoundCloud let you in, but Android on this phone refused to save the account. "
                        + "This is a system issue on the device, not an Arsound bug (the official SoundCloud app fails "
                        + "the same way) — there is no need to report it to Arsound.\n\n"
                        + "Likely causes and what to try:\n"
                        + "1. The phone holds more than 100 accounts across all apps (Google, Telegram, etc.). "
                        + "Open Settings → Accounts (on Xiaomi: Accounts & sync — NOT Mi Account) and remove unused ones.\n"
                        + "2. A broken Android / HyperOS account service (especially if adding accounts also fails in "
                        + "the official SoundCloud app or Mi Account in Settings). Reboot the phone, check for system "
                        + "updates, or check Second Space / extra user profiles.");
        Activity activity = signInScreen.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Context context = Utils.getContext();
            if (context != null) Toasts.showLong(context, message);
            return;
        }
        try {
            new ArsoundDialog(activity)
                    .setTitle(Lang.text("Проблема на телефоне: Android не сохранил аккаунт",
                            "Device issue: Android did not save the account"))
                    .setMessage(message)
                    .setPositiveButton(Lang.text("Понятно", "OK"), null)
                    .show();
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: the explanation was not shown", ex);
            Toasts.showLong(activity, message);
        }
    }
}
