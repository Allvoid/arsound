package app.revanced.extension.soundcloud.shared;

import android.content.Context;

/**
 * Keeps SoundCloud's hardcoded FileProvider authority working after the package rename.
 * <p>
 * {@code ChangePackageNamePatch} renames {@code com.soundcloud.android.fileprovider} in the manifest so Arsound can
 * install next to the official app, while SoundCloud code such as {@code ImageUtils} still passes the original
 * authority string to {@code FileProvider.getUriForFile}.
 */
public final class FileProviderAuthority {
    static final String ORIGINAL_AUTHORITY = "com.soundcloud.android.fileprovider";

    private FileProviderAuthority() {
    }

    /** Injection point at the start of {@code FileProvider.getUriForFile(Context, String, File)}. */
    public static String resolve(Context context, String authority) {
        if (context == null) return authority;
        return resolveForPackage(context.getPackageName(), authority);
    }

    static String resolveForPackage(String packageName, String authority) {
        if (ORIGINAL_AUTHORITY.equals(authority) && packageName != null && !packageName.isEmpty()) {
            return packageName + ".fileprovider";
        }
        return authority;
    }
}
