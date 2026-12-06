package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.pm.ServiceInfo;

import org.junit.Test;

public class MediaForegroundGuardTest {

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
}
