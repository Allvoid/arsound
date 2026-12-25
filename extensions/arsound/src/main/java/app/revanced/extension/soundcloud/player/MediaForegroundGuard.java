package app.revanced.extension.soundcloud.player;

import android.app.Service;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.SystemClock;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.update.UpdateChecker;

/**
 * Keeps SoundCloud's media service in foreground during playback. Android 17 also requires a target-37 app to
 * promote its service with while-in-use capabilities. Promoting it while the player is visible lets Android grant
 * those capabilities before the user switches apps or locks the screen.
 */
public final class MediaForegroundGuard {
    private static final long REPIN_COOLDOWN_MS = 3_000;
    private static final String START_NOTIFICATION_METHOD = "b";

    private static volatile WeakReference<Object> notificationManager = new WeakReference<>(null);
    private static volatile WeakReference<Service> mediaService = new WeakReference<>(null);
    private static volatile long lastCheckAt;
    private static final PlaybackPromotion promotion = new PlaybackPromotion();

    private MediaForegroundGuard() {
    }

    /** Whether {@code fgsType} includes {@link ServiceInfo#FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK}. */
    static boolean hasMediaPlaybackType(int fgsType) {
        return (fgsType & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0;
    }

    /**
     * Pure decision helper for whether SoundCloud's cached foreground flag still matches reality.
     *
     * @param cachedInForeground SoundCloud's cached foreground flag.
     * @param sdkInt             {@link Build.VERSION#SDK_INT}.
     * @param fgsType            {@link Service#getForegroundServiceType()} on API 29+, ignored below.
     * @return {@code true} only when the service is still pinned as {@code mediaPlayback} (or on API &lt; 29).
     */
    static boolean isActuallyInForeground(boolean cachedInForeground, int sdkInt, int fgsType) {
        if (!cachedInForeground) return false;
        if (sdkInt < 29) return true;
        return hasMediaPlaybackType(fgsType);
    }

    static boolean needsVisiblePromotion(int sdkInt, int fgsType, boolean pinnedWhileVisible) {
        return fgsType >= 0 && (!hasMediaPlaybackType(fgsType) || (sdkInt >= 37 && !pinnedWhileVisible));
    }

    /** The notification controller is ready, including before the first track has reached PLAYING. */
    @SuppressWarnings("unused")
    public static void onNotificationControllerReady(Object manager, Service service) {
        if (mediaService.get() == service && notificationManager.get() == manager) return;
        promotion.reset();
        lastCheckAt = 0;
        notificationManager = new WeakReference<>(manager);
        mediaService = new WeakReference<>(service);
    }

    /** Called after SoundCloud's native startForeground call succeeds. */
    @SuppressWarnings("unused")
    public static void onPromoted(Service service) {
        if (mediaService.get() == service && UpdateChecker.resumedActivity() != null) {
            promotion.pinnedWhileVisible = true;
        }
    }

    @SuppressWarnings("unused")
    public static void onDemoted(Service service) {
        if (mediaService.get() == service) promotion.reset();
    }

    /**
     * A focus interruption can leave the same mediaPlayback service running for the whole pause.
     * Its type does not tell us whether it still has while-in-use capabilities. On focus gain
     * LocalPlayback resumes ExoPlayer directly, without going through onPlaybackRequested.
     */
    static void onPlayerStateChanged(boolean playWhenReady, int state) {
        if (Build.VERSION.SDK_INT < 37) return;
        promotion.onPlayerStateChanged(playWhenReady, state);
        if (!playWhenReady) lastCheckAt = 0;
        if (promotion.needsRefresh()) repinIfVisible();
    }

    /** A background resume gets its first opportunity to refresh when an activity returns. */
    public static void onActivityResumed() {
        if (Build.VERSION.SDK_INT >= 37 && promotion.needsRefresh()) repinIfVisible();
    }

    /** Promote on a successful play request while the window is still visible, before stream preparation. */
    @SuppressWarnings("unused")
    public static void onPlaybackRequested(boolean accepted) {
        if (!accepted || Build.VERSION.SDK_INT < 37 || UpdateChecker.resumedActivity() == null) return;
        Utils.runOnMainThreadNowOrLater(MediaForegroundGuard::promoteIfNeeded);
    }

    /**
     * Injection point in {@code MediaNotificationManager$mediaControllerCallback$1.onPlaybackStateChanged}, right after
     * reading SoundCloud's cached foreground flag for {@code STATE_PLAYING} / {@code STATE_BUFFERING}.
     *
     * @return {@code false} when the service lost its {@code mediaPlayback} foreground type so SoundCloud calls
     * {@code startNotification()} ({@code startForegroundService} + {@code startForeground}) instead of plain
     * {@code notify()}.
     */
    @SuppressWarnings("unused")
    public static boolean isActuallyInForeground(Object manager, Service service, boolean cachedInForeground) {
        onNotificationControllerReady(manager, service);
        if (!cachedInForeground || service == null || Build.VERSION.SDK_INT < 29) return cachedInForeground;
        int fgsType = readForegroundServiceType(service);
        if (fgsType < 0) return cachedInForeground;
        if (!isActuallyInForeground(true, Build.VERSION.SDK_INT, fgsType)) {
            Logger.printInfo(() -> "MediaService: foreground lost while cached=true (fgsType=" + fgsType + "), re-pinning");
            return false;
        }
        return true;
    }

    /**
     * Called during playback progress ({@link PlaybackEvents#onProgress}). When an activity of the app is currently
     * visible (which satisfies Android 17's while-in-use requirement) and {@code MediaService} has lost its
     * {@code mediaPlayback} foreground type, re-pins it on the main thread so playback keeps working once the user
     * leaves the app again.
     */
    static void repinIfVisible() {
        if (Build.VERSION.SDK_INT < 29) return;
        if (!promotion.allowProgressCheck()) return;
        if (UpdateChecker.resumedActivity() == null) return;
        long now = SystemClock.uptimeMillis();
        if (lastCheckAt != 0 && now - lastCheckAt < REPIN_COOLDOWN_MS) return;
        lastCheckAt = now;
        Utils.runOnMainThreadNowOrLater(() -> {
            if (promotion.allowProgressCheck()) promoteIfNeeded();
        });
    }

    private static void promoteIfNeeded() {
        if (UpdateChecker.resumedActivity() == null) return;
        Service service = mediaService.get();
        Object manager = notificationManager.get();
        if (service == null || manager == null) return;
        int fgsType = readForegroundServiceType(service);
        if (!needsVisiblePromotion(Build.VERSION.SDK_INT, fgsType, promotion.pinnedWhileVisible)) return;
        try {
            Logger.printInfo(() -> "MediaService: promoting during visible playback (fgsType=" + fgsType + ")");
            Method startNotification = manager.getClass().getMethod(START_NOTIFICATION_METHOD);
            startNotification.invoke(manager);
        } catch (Exception ex) {
            Logger.printException(() -> "MediaService: could not promote during visible playback", ex);
        }
    }

    /** Current {@link Service#getForegroundServiceType()} of {@code MediaService}, or {@code -1} if unavailable. */
    static int foregroundServiceType() {
        if (Build.VERSION.SDK_INT < 29) return -1;
        Service service = mediaService.get();
        return service == null ? -1 : readForegroundServiceType(service);
    }

    private static int readForegroundServiceType(Service service) {
        try {
            return service.getForegroundServiceType();
        } catch (Throwable ex) {
            return -1;
        }
    }
}
