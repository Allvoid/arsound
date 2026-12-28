package app.revanced.extension.soundcloud.upsell;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.navbar.BottomTabs;
import app.revanced.extension.soundcloud.settings.Settings;

/**
 * Hides what sells a subscription: the offer screen, the Upgrade tab of the bottom bar, the banner of the library
 * and the marketing popups. Each hook is switched by its own setting.
 */
@SuppressWarnings("unused")
public final class HidePaywallPatch {
    /** The bottom bar tabs (by class name) that open the subscription shop. */
    private static final Set<String> UPGRADE_TABS = new HashSet<>(Arrays.asList(
            "GoNavigationTarget", "GoPlusNavigationTarget", "ProUnlimitedNavigationTarget"));

    private static volatile String pendingPreviewUrn;
    private static volatile long pendingPreviewUntilMs;
    private static final long PREVIEW_WINDOW_MS = 15_000L;

    private HidePaywallPatch() {
    }

    /** Whether the tab opens the subscription shop. */
    public static boolean isUpgradeTab(Object tab) {
        return tab != null && UPGRADE_TABS.contains(tab.getClass().getSimpleName());
    }

    /**
     * Injection point. Called with the intent that opens the subscription offer screen.
     *
     * @return An intent to an invisible screen that closes right away, so the offer screen never shows,
     * or the original intent if the offers are not hidden.
     */
    public static Intent filterPaywallIntent(Intent intent) {
        if (intent == null || !Settings.isHideSubscriptionOffersEnabled()) return intent;

        ComponentName component = intent.getComponent();
        if (component == null) return intent;

        Logger.printDebug(() -> "Replacing subscription offer screen intent");
        Intent replacement = new Intent();
        replacement.setComponent(new ComponentName(component.getPackageName(), EmptyActivity.class.getName()));
        replacement.addFlags(intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
        replacement.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        return replacement;
    }

    /**
     * Injection point. Fallback for offer screens opened without the patched intent builders.
     *
     * @return True if the screen was closed and its setup must be skipped.
     */
    public static boolean hidePaywall(Activity activity) {
        if (!Settings.isHideSubscriptionOffersEnabled()) return false;

        activity.finish();
        activity.overridePendingTransition(0, 0);
        return true;
    }

    /**
     * Injection point. Called in {@code DefaultTrackEngagements.play} with the track's {@code Availability}.
     * While subscription offers are hidden, tapping a Go/Go+ ({@code UPSELLABLE}) track would otherwise open
     * {@link EmptyActivity} and do nothing; treating it as {@code AVAILABLE} lets SoundCloud's own player play
     * the 30-second preview stream instead. Geo-blocked ({@code BLOCKED}) and non-subscription tracks stay untouched.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Object allowGoPlusPreview(Object availability, Object playParams) {
        if (availability == null || !Settings.isHideSubscriptionOffersEnabled()) return availability;
        if (!"UPSELLABLE".equals(String.valueOf(availability))) return availability;
        try {
            if (playParams != null) {
                Object urn = playParams.getClass().getMethod("getTrackToPlay").invoke(playParams);
                if (urn != null) {
                    pendingPreviewUrn = String.valueOf(urn);
                    pendingPreviewUntilMs = android.os.SystemClock.elapsedRealtime() + PREVIEW_WINDOW_MS;
                }
            }
            Object available = Enum.valueOf((Class<Enum>) availability.getClass(), "AVAILABLE");
            Logger.printInfo(() -> "GoPlusPreview: allowing 30s preview for " + pendingPreviewUrn);
            return available;
        } catch (Exception ex) {
            Logger.printException(() -> "allowGoPlusPreview failure", ex);
            return availability;
        }
    }

    /**
     * Injection point. Called in {@code PlayQueueFactory.c} with the result of {@code Track.getSnipped()}.
     * Returns {@code false} only for the Go/Go+ track the user just tapped, so SoundCloud's queue filter keeps it
     * and plays its 30-second preview while still skipping snipped tracks in normal playlists and autoplay.
     */
    public static boolean filterSnippedForPreview(boolean snipped, Object queueItem) {
        if (!snipped || queueItem == null || !Settings.isHideSubscriptionOffersEnabled()) return snipped;
        String pending = pendingPreviewUrn;
        if (pending == null || android.os.SystemClock.elapsedRealtime() > pendingPreviewUntilMs) return true;
        try {
            Object urn = queueItem.getClass().getMethod("getUrn").invoke(queueItem);
            if (urn != null && pending.equals(String.valueOf(urn))) {
                Logger.printInfo(() -> "GoPlusPreview: keeping tapped preview in queue: " + pending);
                return false;
            }
        } catch (Exception ex) {
            Logger.printException(() -> "filterSnippedForPreview failure", ex);
        }
        return true;
    }

    /**
     * Injection point. Called on a background thread in {@code PlaybackItemOperations$playbackItemForTrack$1.apply}
     * when no downloaded file exists. For a Go/Go+ track the user just tapped, resolves the unencrypted 30-second
     * preview stream via {@code api-v2} so playback does not fail on SoundCloud's DRM licence check (HTTP 404).
     */
    public static String previewStreamUrl(Object track) {
        if (track == null || !Settings.isHideSubscriptionOffersEnabled()) return null;
        String pending = pendingPreviewUrn;
        if (pending == null || android.os.SystemClock.elapsedRealtime() > pendingPreviewUntilMs) return null;
        try {
            Object urnObj = track.getClass().getMethod("getTrackUrn").invoke(track);
            String urn = urnObj == null ? null : String.valueOf(urnObj);
            if (urn == null || !pending.equals(urn)) return null;
            boolean blocked = Boolean.TRUE.equals(track.getClass().getMethod("getBlocked").invoke(track));
            boolean snipped = Boolean.TRUE.equals(track.getClass().getMethod("getSnipped").invoke(track));
            if (blocked || !snipped) return null;
            int colon = urn.lastIndexOf(':');
            String id = colon >= 0 ? urn.substring(colon + 1) : urn;
            String url = app.revanced.extension.soundcloud.download.ClientProfiles.resolvePreviewUrl(id);
            if (url != null) {
                Logger.printInfo(() -> "GoPlusPreview: resolved 30s preview stream for " + urn);
            }
            return url;
        } catch (Exception ex) {
            Logger.printException(() -> "previewStreamUrl failure", ex);
            return null;
        }
    }

    /**
     * Injection point. Called with the bottom bar tabs before the menu is built.
     *
     * @return The tabs without the Upgrade tab if it is hidden and with the tabs the user took out at the end.
     */
    public static List<?> filterNavigationTabs(List<?> tabs) {
        Logger.printDebug(() -> "Bottom bar tabs before: " + names(tabs)
                + ", hiding the Upgrade tab: " + Settings.isHideUpgradeTabEnabled());
        if (tabs == null) return null;
        List<?> kept = tabs;
        if (Settings.isHideUpgradeTabEnabled()) {
            List<Object> filtered = new ArrayList<>(tabs.size());
            for (Object tab : tabs) {
                String name = tab == null ? "" : tab.getClass().getSimpleName();
                if (UPGRADE_TABS.contains(name)) {
                    Logger.printDebug(() -> "Hiding bottom bar tab " + name);
                    continue;
                }
                filtered.add(tab);
            }
            kept = filtered;
        }
        // The tabs the user took out of the bar go to the end of the list, see BottomTabs.
        List<?> arranged = BottomTabs.arrange(kept);
        Logger.printDebug(() -> "Bottom bar tabs after: " + names(arranged));
        return arranged;
    }

    /**
     * Injection point. Called when a bottom bar tab is tapped, before the screen is switched.
     * <p>
     * SoundCloud addresses a tab by its position in the tab list, so this records which position was
     * tapped and which tab it landed on. A tab that opens the screen of another one shows up here.
     */
    public static void logNavigationTap(Object navigationView, android.view.MenuItem item) {
        try {
            int tapped = item == null ? -1 : item.getItemId();
            CharSequence title = item == null ? "" : item.getTitle();
            int selected = selectedItemId(navigationView);
            Logger.printDebug(() -> "Bottom bar tap: position " + tapped + " (" + title + ")"
                    + ", position now selected " + selected);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not log the bottom bar tap", ex);
        }
    }

    /** The bottom bar keeps the selected tab as the position it had when the bar was built. */
    private static int selectedItemId(Object mainNavigationView) throws Exception {
        if (mainNavigationView == null) return -1;

        java.lang.reflect.Field field = mainNavigationView.getClass().getDeclaredField("navigationView");
        field.setAccessible(true);
        Object bar = field.get(mainNavigationView);
        if (bar == null) return -1;

        return (int) bar.getClass().getMethod("getSelectedItemId").invoke(bar);
    }

    private static String name(Object target) {
        return target == null ? "none" : target.getClass().getSimpleName();
    }

    private static String names(List<?> tabs) {
        if (tabs == null) return "none";

        StringBuilder text = new StringBuilder();
        for (int i = 0; i < tabs.size(); i++) {
            if (i != 0) text.append(", ");
            text.append(i).append('=').append(name(tabs.get(i)));
        }
        return text.toString();
    }

    /**
     * Injection point. Called with SoundCloud's answer to whether the library may show its
     * "Get SoundCloud Go+" banner.
     *
     * @return False while subscription offers are hidden, otherwise the original answer.
     */
    public static boolean filterUpsellBanner(boolean canDisplay) {
        if (!canDisplay || !Settings.isHideSubscriptionOffersEnabled()) return canDisplay;

        Logger.printDebug(() -> "Hiding the subscription banner in the library");
        return false;
    }

    /**
     * MoEngage in-app messages are marketing popups, mostly subscription offers.
     */
    public static boolean hideInAppMessages() {
        return Settings.isHideSubscriptionOffersEnabled();
    }
}
