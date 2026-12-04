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
 * Guards SoundCloud's {@code MediaService} against stale foreground-service state on Android 14–17 (ticket #172).
 * <p>
 * SoundCloud caches {@code MediaService.B0 = true} once {@code startForeground} runs and afterwards only calls
 * {@code NotificationManager.notify} when playback starts or resumes. If Android or the OEM demotes the service out of
 * foreground (for example after a long pause or a dismissed notification), {@code B0} stays {@code true} while
 * {@link Service#getForegroundServiceType()} drops to {@code 0}. On Android 17 (API 37), Background Audio Hardening
 * then silences the {@code AudioTrack} and denies {@code requestAudioFocus()} a few seconds after the app leaves the
 * screen. Checking {@link Service#getForegroundServiceType()} detects that mismatch and lets SoundCloud re-pin the
 * {@code mediaPlayback} foreground service immediately (and also re-pins while the app is visible if playback resumed
 * without a state transition).
 */
public final class MediaForegroundGuard {
    private static final long REPIN_COOLDOWN_MS = 3_000;
    private static final String START_NOTIFICATION_METHOD = "b";

    private static volatile WeakReference<Object> notificationManager = new WeakReference<>(null);
    private static volatile WeakReference<Service> mediaService = new WeakReference<>(null);
    private static volatile long lastRepinAt;

    private MediaForegroundGuard() {
    }

    /** Whether {@code fgsType} includes {@link ServiceInfo#FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK}. */
    static boolean hasMediaPlaybackType(int fgsType) {
        return (fgsType & ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0;
    }

    /**
     * Pure decision helper for whether SoundCloud's cached foreground flag still matches reality.
     *
     * @param cachedInForeground SoundCloud's cached {@code MediaService.B0}.
     * @param sdkInt             {@link Build.VERSION#SDK_INT}.
     * @param fgsType            {@link Service#getForegroundServiceType()} on API 29+, ignored below.
     * @return {@code true} only when the service is still pinned as {@code mediaPlayback} (or on API &lt; 29).
     */
    static boolean isActuallyInForeground(boolean cachedInForeground, int sdkInt, int fgsType) {
        if (!cachedInForeground) return false;
        if (sdkInt < 29) return true;
        return hasMediaPlaybackType(fgsType);
    }

    /**
     * Injection point in {@code MediaNotificationManager$mediaControllerCallback$1.onPlaybackStateChanged}, right after
     * reading {@code MediaService.B0} for {@code STATE_PLAYING} / {@code STATE_BUFFERING}.
     *
     * @return {@code false} when the service lost its {@code mediaPlayback} foreground type so SoundCloud calls
     * {@code startNotification()} ({@code startForegroundService} + {@code startForeground}) instead of plain
     * {@code notify()}.
     */
    @SuppressWarnings("unused")
    public static boolean isActuallyInForeground(Object manager, Service service, boolean cachedInForeground) {
        if (manager != null) notificationManager = new WeakReference<>(manager);
        if (service != null) mediaService = new WeakReference<>(service);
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
        if (UpdateChecker.resumedActivity() == null) return;
        Service service = mediaService.get();
        Object manager = notificationManager.get();
        if (service == null || manager == null) return;
        int fgsType = readForegroundServiceType(service);
        if (fgsType < 0 || hasMediaPlaybackType(fgsType)) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastRepinAt < REPIN_COOLDOWN_MS) return;
        lastRepinAt = now;
        Logger.printInfo(() -> "MediaService: foreground missing while app visible (fgsType=" + fgsType + "), re-pinning");
        Utils.runOnMainThread(() -> {
            try {
                Method startNotification = manager.getClass().getMethod(START_NOTIFICATION_METHOD);
                startNotification.invoke(manager);
            } catch (Throwable ex) {
                Logger.printException(() -> "MediaService: could not re-pin foreground", ex);
            }
        });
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
