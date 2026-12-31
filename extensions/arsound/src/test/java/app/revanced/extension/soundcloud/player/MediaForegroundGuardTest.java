package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.pm.ServiceInfo;

import org.junit.Test;

public class MediaForegroundGuardTest {

    @Test
    public void focusResumeNeedsOneNewVisiblePromotionEvenWithTheSameServiceType() {
        PlaybackPromotion promotion = new PlaybackPromotion();
        promotion.pinnedWhileVisible = true;
        promotion.onPlayerStateChanged(true, 3);
        assertFalse(promotion.needsRefresh());

        promotion.onPlayerStateChanged(false, 3);
        assertFalse(promotion.needsRefresh());
        assertFalse(promotion.allowProgressCheck());

        // Focus returns in the background. The service type is still mediaPlayback.
        promotion.onPlayerStateChanged(true, 3);
        assertTrue(promotion.needsRefresh());
        int media = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
        assertTrue(MediaForegroundGuard.needsVisiblePromotion(37, media, promotion.pinnedWhileVisible));
        assertFalse(MediaForegroundGuard.needsVisiblePromotion(36, media, promotion.pinnedWhileVisible));

        // Returning to the activity permits a promotion. Only success consumes the refresh.
        promotion.pinnedWhileVisible = true;
        assertFalse(promotion.needsRefresh());
        promotion.onPlayerStateChanged(true, 3);
        assertFalse(promotion.needsRefresh());
    }

    @Test
    public void initialBufferingAndAutomaticTransitionsKeepTheVisiblePromotion() {
        PlaybackPromotion promotion = new PlaybackPromotion();
        promotion.pinnedWhileVisible = true;
        promotion.onPlayerStateChanged(false, 2);
        promotion.onPlayerStateChanged(true, 2);
        promotion.onPlayerStateChanged(true, 3);
        assertFalse(promotion.needsRefresh());
        promotion.onPlayerStateChanged(true, 4);
        promotion.onPlayerStateChanged(true, 2);
        promotion.onPlayerStateChanged(true, 3);
        assertFalse(promotion.needsRefresh());
        promotion.reset();
        assertFalse(promotion.needsRefresh());
        assertTrue(promotion.allowProgressCheck());
        assertFalse(promotion.pinnedWhileVisible);
    }

    @Test
    public void uncachedServiceIsNeverConsideredInForeground() {
        assertFalse(MediaForegroundGuard.isActuallyInForeground(false, 37, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK));
        assertFalse(MediaForegroundGuard.isActuallyInForeground(false, 28, 0));
    }

    @Test
    public void preApi29TrustsCachedFlag() {
        assertTrue(MediaForegroundGuard.isActuallyInForeground(true, 28, 0));
    }

    @Test
    public void demotedServiceOnApi29PlusIsDetected() {
        // Ticket #172: Android 17 (API 37) demoted MediaService out of foreground while B0 stayed true.
        assertFalse(MediaForegroundGuard.isActuallyInForeground(true, 37, 0));
        assertFalse(MediaForegroundGuard.isActuallyInForeground(true, 37, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC));
    }

    @Test
    public void mediaPlaybackForegroundTypePassesCheck() {
        assertTrue(MediaForegroundGuard.isActuallyInForeground(true, 37, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK));
        int combined = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK | ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
        assertTrue(MediaForegroundGuard.isActuallyInForeground(true, 37, combined));
    }

    @Test
    public void android17PromotesAnExistingServiceWhileTheAppIsVisible() {
        int media = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
        assertTrue(MediaForegroundGuard.needsVisiblePromotion(37, media, false));
        assertTrue(MediaForegroundGuard.needsVisiblePromotion(37, 0, true));
        assertFalse(MediaForegroundGuard.needsVisiblePromotion(37, media, true));
        assertFalse(MediaForegroundGuard.needsVisiblePromotion(36, media, false));
        assertFalse(MediaForegroundGuard.needsVisiblePromotion(37, -1, false));
    }

    @Test
    public void skipsNotificationUntilControllerAndMetadataExist() {
        assertTrue(MediaForegroundGuard.shouldSkipNotification(false, false));
        assertTrue(MediaForegroundGuard.shouldSkipNotification(true, false));
        assertTrue(MediaForegroundGuard.shouldSkipNotification(false, true));
        assertFalse(MediaForegroundGuard.shouldSkipNotification(true, true));
    }

    @Test
    public void metadataArrivalPromotesDeferredActivePlayback() {
        assertTrue(MediaForegroundGuard.shouldStartNotificationOnMetadata(3, false));
        assertTrue(MediaForegroundGuard.shouldStartNotificationOnMetadata(6, false));
        assertFalse(MediaForegroundGuard.shouldStartNotificationOnMetadata(3, true));
        assertFalse(MediaForegroundGuard.shouldStartNotificationOnMetadata(6, true));
        assertFalse(MediaForegroundGuard.shouldStartNotificationOnMetadata(2, false));
        assertFalse(MediaForegroundGuard.shouldStartNotificationOnMetadata(0, false));
    }
}
