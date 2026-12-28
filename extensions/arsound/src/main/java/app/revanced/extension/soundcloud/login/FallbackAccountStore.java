package app.revanced.extension.soundcloud.login;

import android.accounts.Account;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;

import app.revanced.extension.shared.Logger;

/**
 * Private app-local fallback storage for SoundCloud's single account when Android's {@link android.accounts.AccountManager}
 * refuses {@code addAccountExplicitly} for every account name (seen on Xiaomi HyperOS / MIUI and phones over the 100-account
 * system limit).
 * <p>
 * Unused on phones where {@code AccountManager} accepts the account normally. Stored in {@code MODE_PRIVATE} preferences
 * excluded from cloud backup ({@code allowBackup=false}), keeping the same six fields SoundCloud writes into
 * {@code AccountManager}: account name/type, {@code currentUserId}, {@code scope}, {@code expires_in},
 * {@code KEY_USER_EMAIL}, {@code access_token} and {@code refresh_token}.
 */
final class FallbackAccountStore {
    private static final String PREFS_NAME = "arsound_fallback_account";
    private static final String KEY_NAME = "name";
    private static final String KEY_TYPE = "type";
    static final String USER_DATA_PREFIX = "ud:";
    static final String AUTH_TOKEN_PREFIX = "at:";

    private FallbackAccountStore() {
    }

    private static SharedPreferences prefs(Context context) {
        return context == null ? null : context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Pure helper: whether two (name, type) pairs identify the same account. */
    static boolean isSameAccount(String storedName, String storedType, String name, String type) {
        return storedName != null && storedType != null
                && !storedName.isEmpty() && !storedType.isEmpty()
                && storedName.equals(name) && storedType.equals(type);
    }

    /** Pure helper: key used to persist a user-data entry. */
    static String userDataKey(String key) {
        return key == null ? null : USER_DATA_PREFIX + key;
    }

    /** Pure helper: key used to persist an auth-token entry. */
    static String authTokenKey(String tokenType) {
        return tokenType == null ? null : AUTH_TOKEN_PREFIX + tokenType;
    }

    /** Stores an account locally, replacing any previous fallback account. */
    static synchronized boolean saveAccount(Context context, Account account) {
        if (account == null || account.name == null || account.type == null
                || account.name.isEmpty() || account.type.isEmpty()) {
            return false;
        }
        SharedPreferences sp = prefs(context);
        if (sp == null) return false;
        try {
            SharedPreferences.Editor editor = sp.edit();
            if (!isSameAccount(sp.getString(KEY_NAME, null), sp.getString(KEY_TYPE, null),
                    account.name, account.type)) {
                editor.clear();
            }
            editor.putString(KEY_NAME, account.name);
            editor.putString(KEY_TYPE, account.type);
            return editor.commit();
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Sign-in: could not write fallback account", ex);
            return false;
        }
    }

    /** Returns the stored fallback account matching {@code type}, or {@code null} when none is kept. */
    static synchronized Account getAccount(Context context, String type) {
        if (type == null || type.isEmpty()) return null;
        SharedPreferences sp = prefs(context);
        if (sp == null) return null;
        String name = sp.getString(KEY_NAME, null);
        String storedType = sp.getString(KEY_TYPE, null);
        if (name == null || name.isEmpty() || !type.equals(storedType)) return null;
        return new Account(name, storedType);
    }

    /** True when {@code account} is the account currently held by this fallback store. */
    static synchronized boolean owns(Context context, Account account) {
        if (account == null) return false;
        SharedPreferences sp = prefs(context);
        if (sp == null) return false;
        return isSameAccount(sp.getString(KEY_NAME, null), sp.getString(KEY_TYPE, null),
                account.name, account.type);
    }

    static synchronized boolean setUserData(Context context, Account account, String key, String value) {
        if (!owns(context, account)) return false;
        String encoded = userDataKey(key);
        if (encoded == null) return true;
        SharedPreferences sp = prefs(context);
        if (sp == null) return false;
        SharedPreferences.Editor editor = sp.edit();
        if (value == null) editor.remove(encoded);
        else editor.putString(encoded, value);
        editor.commit();
        return true;
    }

    static synchronized String getUserData(Context context, Account account, String key) {
        if (!owns(context, account)) return null;
        String encoded = userDataKey(key);
        if (encoded == null) return null;
        SharedPreferences sp = prefs(context);
        return sp == null ? null : sp.getString(encoded, null);
    }

    static synchronized boolean setAuthToken(Context context, Account account, String tokenType, String token) {
        if (!owns(context, account)) return false;
        String encoded = authTokenKey(tokenType);
        if (encoded == null) return true;
        SharedPreferences sp = prefs(context);
        if (sp == null) return false;
        SharedPreferences.Editor editor = sp.edit();
        if (token == null) editor.remove(encoded);
        else editor.putString(encoded, token);
        editor.commit();
        return true;
    }

    static synchronized String peekAuthToken(Context context, Account account, String tokenType) {
        if (!owns(context, account)) return null;
        String encoded = authTokenKey(tokenType);
        if (encoded == null) return null;
        SharedPreferences sp = prefs(context);
        return sp == null ? null : sp.getString(encoded, null);
    }

    /** Clears any stored fallback account and its tokens/user-data. */
    static synchronized void clear(Context context) {
        SharedPreferences sp = prefs(context);
        if (sp == null) return;
        Map<String, ?> all = sp.getAll();
        if (all == null || all.isEmpty()) return;
        sp.edit().clear().commit();
    }
}
