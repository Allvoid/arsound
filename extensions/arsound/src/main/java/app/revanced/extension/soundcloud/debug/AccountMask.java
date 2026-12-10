package app.revanced.extension.soundcloud.debug;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.content.Context;

import java.util.ArrayList;
import java.util.List;

import app.revanced.extension.shared.Logger;

/**
 * Hides the signed-in SoundCloud account in a report: its name (as Android keeps it, and the short name shown in the
 * app) and its e-mail. A report is read by a person, and the account name says who the user is even when every token
 * is already hidden.
 */
final class AccountMask {
    /** SoundCloud's account type in Android's account manager (see login.AccountSwitch). */
    private static final String ACCOUNT_TYPE = "com.soundcloud.android.account";
    /** SoundCloud's name of the e-mail in the account's user data (see login.AccountSwitch). */
    private static final String EMAIL = "KEY_USER_EMAIL";
    private static final String ACCOUNT_MASK = "<account>";
    private static final String EMAIL_MASK = "<email>";

    private final List<String> names = new ArrayList<>();
    private final List<String> emails = new ArrayList<>();

    private AccountMask() {
    }

    static AccountMask forContext(Context context) {
        AccountMask mask = new AccountMask();
        try {
            AccountManager manager = AccountManager.get(context);
            String own = context.getPackageName();
            for (Account account : manager.getAccounts()) {
                // The mod has its own type (the "Change account type" patch), the original SoundCloud's is kept too.
                if (!account.type.startsWith(own) && !account.type.equals(ACCOUNT_TYPE)) continue;
                add(mask.names, account.name);
                add(mask.names, shownName(account.name));
                add(mask.emails, manager.getUserData(account, EMAIL));
            }
        } catch (Exception ex) {
            // No account read is still a report worth sending; the other masks stay.
            Logger.printException(() -> "Error report: could not read the account to hide it", ex);
        }
        return mask;
    }

    private static void add(List<String> into, String value) {
        if (value != null && !value.isEmpty() && !into.contains(value)) into.add(value);
    }

    /** The name without the user id SoundCloud appends: "nickname-1234" is shown as "nickname". */
    static String shownName(String accountName) {
        if (accountName == null) return "";
        String name = accountName;
        int at = name.indexOf('@');
        if (at > 0) name = name.substring(0, at);
        String shown = name.replaceFirst("-\\d+$", "");
        return shown.isEmpty() ? name : shown;
    }

    String apply(String line) {
        return Masks.mask(Masks.mask(line, emails, EMAIL_MASK), names, ACCOUNT_MASK);
    }
}
