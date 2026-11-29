package app.revanced.extension.soundcloud.ads;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.settings.Settings;

/** Entry points injected into SoundCloud's player-ad controller. */
@SuppressWarnings("unused")
public final class PlaybackAdPatch {
    private PlaybackAdPatch() {
    }

    /**
     * Returning true makes the controller leave before it starts a preroll or midroll fetch.
     * This is deliberately before the network operation and queue mutation, avoiding an empty
     * advertisement item or a playback pause.
     */
    public static boolean blockAdRequest() {
        boolean blocked = Settings.isBlockPlaybackAdsEnabled();
        if (blocked) Logger.printDebug(() -> "Prevented playback advertisement request");
        return blocked;
    }

    /**
     * Injection point. SoundCloud is about to insert a fetched ad before a track of the play queue.
     *
     * @param track The track the ad would play before.
     * @return The track alone, so it replaces itself and no ad is inserted; null to insert the ad.
     */
    public static java.util.List<Object> trackWithoutAds(Object track) {
        if (!Settings.isBlockPlaybackAdsEnabled()) return null;
        Logger.printDebug(() -> "Prevented an ad from being inserted into the play queue");
        return java.util.Collections.singletonList(track);
    }

    /** Guard for the ad feature flag and banner conditions, which are checked often, so no logging. */
    public static boolean isAdsBlocked() {
        return Settings.isBlockPlaybackAdsEnabled();
    }

    /**
     * Injection point. Filters ad and upsell sections out of SoundCloud's section lists (Search, Home, Feed)
     * before view models and dividers are built for them, so neither the card nor an empty gap appears.
     */
    public static java.util.List<?> filterSections(java.util.List<?> sections) {
        if (sections == null || sections.isEmpty()) return sections;
        boolean blockAds = Settings.isBlockPlaybackAdsEnabled();
        boolean hideUpsell = Settings.isHideSubscriptionOffersEnabled();
        if (!blockAds && !hideUpsell) return sections;

        java.util.ArrayList<Object> kept = null;
        int size = sections.size();
        for (int i = 0; i < size; i++) {
            Object section = sections.get(i);
            String name = section == null ? "" : section.getClass().getSimpleName();
            boolean drop = (blockAds && ("PromotedTrack".equals(name) || "BannerAdPlaceholder".equals(name)))
                    || (hideUpsell && "UpsellPlaceholder".equals(name));
            if (drop) {
                if (kept == null) {
                    kept = new java.util.ArrayList<>(size - 1);
                    for (int j = 0; j < i; j++) kept.add(sections.get(j));
                }
                Logger.printDebug(() -> "Filtered section from feed/search: " + name);
            } else if (kept != null) {
                kept.add(section);
            }
        }
        return kept != null ? kept : sections;
    }
}
