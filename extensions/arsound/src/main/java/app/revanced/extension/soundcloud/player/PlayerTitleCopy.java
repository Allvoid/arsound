package app.revanced.extension.soundcloud.player;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.WeakHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;

/**
 * Copies the current track's artist and title on a long press of the title / artist block in the full-screen player.
 * <p>
 * SoundCloud attaches {@link View.OnClickListener} to {@code profile_link} and {@code track_page_title} (leaving
 * {@code track_page_user} non-clickable so taps on the artist name go to {@code profile_link}). Attaching a
 * {@link View.OnLongClickListener} that returns {@code true} suppresses the click on release (so the user is never
 * navigated away after a long press) while leaving normal short taps completely untouched.
 */
public final class PlayerTitleCopy {
    private static final int TOAST_PREVIEW_MAX = 72;

    private static boolean idsLoaded;
    private static int profileLinkId;
    private static int titleId;
    private static int userId;

    private static final WeakHashMap<View, PageBinding> BINDINGS = new WeakHashMap<>();

    private static final class PageBinding {
        String title;
        String artist;
        boolean syncPosted;
        final View.OnLongClickListener listener;
        final Runnable syncListeners;

        PageBinding(View page) {
            this.listener = v -> copyFromPage(page, v, this);
            this.syncListeners = () -> {
                syncPosted = false;
                applyListeners(page, this);
            };
        }
    }

    private PlayerTitleCopy() {
    }

    /**
     * Attaches the long-press copy handler to the title/artist block of a player page and updates the fallback
     * track metadata for that page. Safe to call on every bind; catches all exceptions.
     */
    public static void attach(View page, String title, String artist) {
        if (page == null) return;
        try {
            loadIds();
            PageBinding binding = BINDINGS.get(page);
            if (binding == null) {
                binding = new PageBinding(page);
                BINDINGS.put(page, binding);
            }
            binding.title = title;
            binding.artist = artist;
            applyListeners(page, binding);
            // TrackPagePresenter sets OnClickListener right after our bind hook runs; re-sync once after bind finishes
            // so we only set long-click on children that are actually clickable (never swallowing short taps meant for profile_link).
            if (!binding.syncPosted) {
                binding.syncPosted = true;
                page.post(binding.syncListeners);
            }
        } catch (Throwable ex) {
            Logger.printException(() -> "PlayerTitleCopy: could not attach to player page", ex);
        }
    }

    private static void applyListeners(View page, PageBinding binding) {
        try {
            View profileLink = profileLinkId != 0 ? page.findViewById(profileLinkId) : null;
            View titleView = titleId != 0 ? page.findViewById(titleId) : null;
            View userView = userId != 0 ? page.findViewById(userId) : null;

            if (profileLink != null) {
                profileLink.setOnLongClickListener(binding.listener);
            }
            syncChild(titleView, profileLink, binding.listener);
            syncChild(userView, profileLink, binding.listener);
        } catch (Throwable ex) {
            Logger.printException(() -> "PlayerTitleCopy: could not sync listeners", ex);
        }
    }

    private static void syncChild(View child, View profileLink, View.OnLongClickListener listener) {
        if (child == null) return;
        if (child.isClickable() || profileLink == null) {
            child.setOnLongClickListener(listener);
        } else {
            child.setOnLongClickListener(null);
            child.setLongClickable(false);
        }
    }

    private static boolean copyFromPage(View page, View pressed, PageBinding binding) {
        try {
            String visibleTitle = readText(page, titleId);
            String visibleArtist = readText(page, userId);
            String title = !visibleTitle.isEmpty() ? visibleTitle : normalize(binding.title);
            String artist = !visibleArtist.isEmpty() ? visibleArtist : normalize(binding.artist);
            String formatted = formatTrackText(artist, title);
            if (formatted == null) return false;

            Context context = pressed.getContext();
            if (context == null) return false;
            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return false;

            clipboard.setPrimaryClip(ClipData.newPlainText("Arsound track", formatted));
            pressed.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);

            String preview = formatted.length() > TOAST_PREVIEW_MAX
                    ? formatted.substring(0, TOAST_PREVIEW_MAX - 1).trim() + "…"
                    : formatted;
            Toast.makeText(
                    context.getApplicationContext(),
                    text("Скопировано: " + preview, "Copied: " + preview),
                    Toast.LENGTH_SHORT
            ).show();
            return true;
        } catch (Throwable ex) {
            Logger.printException(() -> "PlayerTitleCopy: failed to copy track info", ex);
            return false;
        }
    }

    /** Formats artist and title for clipboard copy, avoiding "Artist — Artist - Title" duplication. */
    public static String formatTrackText(String artist, String title) {
        String cleanArtist = normalize(artist);
        String cleanTitle = normalize(title);
        if (cleanArtist.isEmpty() && cleanTitle.isEmpty()) return null;
        if (cleanArtist.isEmpty()) return cleanTitle;
        if (cleanTitle.isEmpty()) return cleanArtist;
        if (startsWithArtistPrefix(cleanTitle, cleanArtist)) return cleanTitle;
        return cleanArtist + " — " + cleanTitle;
    }

    private static boolean startsWithArtistPrefix(String title, String artist) {
        if (title.length() <= artist.length()) return false;
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        String lowerArtist = artist.toLowerCase(Locale.ROOT);
        if (!lowerTitle.startsWith(lowerArtist)) return false;
        int i = artist.length();
        while (i < title.length() && Character.isWhitespace(title.charAt(i))) i++;
        if (i >= title.length()) return false;
        char sep = title.charAt(i);
        return sep == '-' || sep == '–' || sep == '—';
    }

    private static String readText(View page, int id) {
        if (page == null || id == 0) return "";
        View view = page.findViewById(id);
        if (!(view instanceof TextView)) return "";
        CharSequence cs = ((TextView) view).getText();
        return cs == null ? "" : normalize(cs.toString());
    }

    private static String normalize(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        StringBuilder out = new StringBuilder(trimmed.length());
        boolean inSpace = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!inSpace) {
                    out.append(' ');
                    inSpace = true;
                }
            } else {
                out.append(c);
                inSpace = false;
            }
        }
        return out.toString();
    }

    private static void loadIds() {
        if (idsLoaded) return;
        profileLinkId = Utils.getResourceIdentifier(ResourceType.ID, "profile_link");
        titleId = Utils.getResourceIdentifier(ResourceType.ID, "track_page_title");
        userId = Utils.getResourceIdentifier(ResourceType.ID, "track_page_user");
        idsLoaded = true;
    }
}
