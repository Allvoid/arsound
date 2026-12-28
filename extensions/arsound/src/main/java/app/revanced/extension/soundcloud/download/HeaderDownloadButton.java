package app.revanced.extension.soundcloud.download;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;

import java.lang.reflect.Method;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.local.LocalPlaylists;
import app.revanced.extension.soundcloud.shared.KotlinUnit;
import app.revanced.extension.soundcloud.shared.Lang;
import app.revanced.extension.soundcloud.shared.Reflect;
import app.revanced.extension.soundcloud.shared.Urns;
import app.revanced.extension.soundcloud.update.UpdateChecker;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/**
 * The round download button at the top left of a playlist, an album and "Your likes". SoundCloud made it download
 * for its own offline mode, which needs a Go+ subscription, so without one it opened the subscription offer. Here it
 * checks the tracks and downloads the available ones with Arsound, like "Check track downloads" in the menu.
 * Only while "SoundCloud download buttons" is on and the subscription has no downloads, see {@link DownloadButtons}.
 */
@SuppressWarnings("unused")
public final class HeaderDownloadButton {

    private static final Function0<Unit> LIKES_TAP = () -> {
        Activity activity = UpdateChecker.resumedActivity();
        if (activity != null) DownloadPlaylistPatch.checkLikes(activity);
        return KotlinUnit.INSTANCE;
    };

    private HeaderDownloadButton() {
    }

    /**
     * Injection point. Called after the playlist header set up its buttons.
     *
     * @param actionBar The {@code SocialPlayableActionBar} of the header.
     * @param metadata  The {@code PlaylistDetailsMetadata}, which holds the playlist urn.
     */
    public static void onPlaylistHeaderBound(View actionBar, Object metadata) {
        // Turned off, or a subscription with downloads: the button is SoundCloud's own.
        if (!DownloadButtons.interceptsHeaderButton()) return;
        try {
            String playlistId = playlistId(metadata);
            View button = actionBar.findViewById(Utils.getResourceIdentifier(ResourceType.ID, "download_action"));
            if (button == null) return;
            if (!shouldShowForPlaylist(playlistId)) {
                // A playlist made by SoundCloud ("Related tracks", mixes) or local-only ("Импортированные")
                // has no server playlist to check: SoundCloud's own tap opened the hidden subscription offer,
                // so the button did nothing at all.
                button.setVisibility(View.GONE);
                return;
            }
            // Without a subscription and without its offer — or on own private playlists where SoundCloud sets
            // DownloadActionButton$ViewState to null — SoundCloud hides the button AND skips setting its icon
            // drawable on the inner MaterialButton. Restore the download arrow too so the button is visible (#259).
            button.setVisibility(View.VISIBLE);
            ensureDownloadIcon(button);
            View badge = actionBar.findViewById(Utils.getResourceIdentifier(ResourceType.ID, "plan_badge"));
            if (badge != null) badge.setVisibility(View.GONE);
            button.setOnClickListener(v -> DownloadPlaylistPatch.checkPlaylist(v.getContext(), playlistId));
        } catch (Exception ex) {
            Logger.printException(() -> "Could not set up the playlist download button", ex);
        }
    }

    static boolean shouldShowForPlaylist(String playlistId) {
        return playlistId != null && !playlistId.isEmpty()
                && !LocalPlaylists.isLocal("soundcloud:playlists:" + playlistId);
    }

    /**
     * Ensures the inner {@code DownloadActionButtonView} ({@code MaterialButton}) actually has its download arrow
     * icon when SoundCloud omitted {@code DownloadActionButton$ViewState} (e.g. own private playlists or accounts
     * without a Go+ upsell), and hides any unbound progress ring.
     */
    private static void ensureDownloadIcon(View button) {
        if (!(button instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) button;
        boolean iconWasMissing = false;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == null) continue;
            if (child.getClass().getName().endsWith("DownloadActionButtonView")) {
                iconWasMissing = setDefaultIconIfMissing(child);
            }
        }
        if (!iconWasMissing) return;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ProgressBar) child.setVisibility(View.GONE);
        }
    }

    private static boolean setDefaultIconIfMissing(View iconButton) {
        try {
            Method getIcon = iconButton.getClass().getMethod("getIcon");
            if (getIcon.invoke(iconButton) != null) return false;
            Context context = iconButton.getContext();
            int resId = Utils.getResourceIdentifier(ResourceType.DRAWABLE, "ic_actions_download_initial");
            if (resId == 0) return false;
            Drawable drawable = context.getDrawable(resId);
            if (drawable == null) return false;
            Method setIcon = iconButton.getClass().getMethod("setIcon", Drawable.class);
            setIcon.invoke(iconButton, drawable);
            if (iconButton.getContentDescription() == null || iconButton.getContentDescription().length() == 0) {
                iconButton.setContentDescription(Lang.text("Скачать плейлист", "Download playlist"));
            }
            return true;
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not set fallback icon on header download button: " + ex);
            return false;
        }
    }

    /**
     * Injection point. The tap action of the round download button in Compose, which only "Your likes" uses.
     *
     * @return The Arsound check of the liked tracks instead of SoundCloud's offline mode.
     */
    public static Function0<Unit> likesAction(Function0<Unit> original) {
        return DownloadButtons.interceptsHeaderButton() ? LIKES_TAP : original;
    }

    /** The urn is a field of the metadata; field names are obfuscated, so it is found by its value. */
    private static String playlistId(Object metadata) throws IllegalAccessException {
        for (Object value : Reflect.instanceFieldValues(metadata)) {
            if (value == null) continue;
            String playlistId = Urns.playlistId(value.toString());
            if (playlistId != null) return playlistId;
        }
        return null;
    }
}
