package app.revanced.extension.soundcloud.shared;

import android.app.Activity;
import android.os.Build;
import android.view.Window;

/**
 * On Android 8–10 (API &lt; 30, when installed via the lower-minSdk patch), SoundCloud's {@code PlayerFragment} and
 * {@code TrackPagePresenter} call {@code WindowCompat.setDecorFitsSystemWindows(window, false)}, which sets legacy
 * {@code SYSTEM_UI_FLAG_LAYOUT_STABLE | LAYOUT_HIDE_NAVIGATION | LAYOUT_FULLSCREEN} flags on the main activity window.
 * SoundCloud's navigation bar and full-screen player rely on API 30+ insets handling and do not reserve space for the
 * status bar or 3-button navigation bar under those legacy flags, causing the bottom tabs and player header/footer to
 * overlap the system bars.
 * <p>
 * Skipping {@code setDecorFitsSystemWindows(window, false)} for Activity windows on API &lt; 30 keeps the system bars
 * cleanly outside the activity content, with no effect on Android 11+.
 */
@SuppressWarnings("unused")
public final class LegacyEdgeToEdge {
    private LegacyEdgeToEdge() {
    }

    /** Injection point at the start of {@code WindowCompat.setDecorFitsSystemWindows(Window, boolean)}. */
    public static boolean shouldSkip(Window window, boolean decorFitsSystemWindows) {
        if (decorFitsSystemWindows || Build.VERSION.SDK_INT >= 30 || window == null) return false;
        return window.getCallback() instanceof Activity;
    }
}
