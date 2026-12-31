package app.revanced.extension.soundcloud.player;

import android.app.Service;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.SystemClock;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.shared.Reflect;
import app.revanced.extension.soundcloud.update.UpdateChecker;

/**
 * Keeps SoundCloud's media service in foreground during playback. Android 17 also requires a target-37 app to
 * promote its service with while-in-use capabilities. Promoting it while the player is visible lets Android grant
 * those capabilities before the user switches apps or locks the screen.
 */
public final class MediaForegroundGuard {
    private static final long REPIN_COOLDOWN_MS = 3_000;
    private static final String START_NOTIFICATION_METHOD = "b";
    private static final String UPDATE_NOTIFICATION_METHOD = "d";
    private static final int STATE_PLAYING = 3;
    private static final int STATE_BUFFERING = 6;

    private static volatile WeakReference<Object> notificationManager = new WeakReference<>(null);
    private static volatile WeakReference<Service> mediaService = new WeakReference<>(null);
    private static volatile long lastCheckAt;
    private static final PlaybackPromotion promotion = new PlaybackPromotion();
    private static volatile Field managerControllerField;
    private static volatile Field managerServiceField;
    private static volatile Field serviceInForegroundField;
    private static volatile Method controllerMetadataMethod;

    private MediaForegroundGuard() {
    }

    /** Pure helper for tests: notification posting must wait until MediaControllerCompat has non-null metadata. */
    static boolean shouldSkipNotification(boolean hasController, boolean hasMetadata) {
        return !hasController || !hasMetadata;
    }

    /**
     * Pure helper for tests: when metadata arrives while playback is already PLAYING or BUFFERING and the service
     * is not in foreground (for instance because {@code startNotification} was deferred while metadata was null),
     * promote via {@code startNotification()} instead of only calling {@code updateNotification()}.
     */
    static boolean shouldStartNotificationOnMetadata(int playbackState, boolean actuallyInForeground) {
        return (playbackState == STATE_PLAYING || playbackState == STATE_BUFFERING) && !actuallyInForeground;
    }

    /**
     * Injection point at the start of {@code MediaNotificationManager.b()} ({@code startNotification}) and
     * {@code .d()} ({@code updateNotification}): prevents {@code MissingMetadataDescriptionException} when
     * playback transitions to BUFFERING/PLAYING before {@code MediaMetadataCompat} is populated.
     */
    @SuppressWarnings("unused")
    public static boolean shouldSkipNotificationWithoutMetadata(Object manager) {
        if (manager == null) return true;
        try {
            Object controller = readManagerController(manager);
            if (controller == null) return shouldSkipNotification(false, false);
            Object metadata = readControllerMetadata(controller);
            if (shouldSkipNotification(true, metadata != null)) {
                Logger.printDebug(() -> "MediaNotificationManager: skipping notification until metadata arrives");
                return true;
            }
            return false;
        } catch (Throwable ex) {
            Logger.printDebug(() -> "MediaForegroundGuard.shouldSkipNotificationWithoutMetadata failed: " + ex);
            return false;
        }
    }

    /**
     * Injection point replacing {@code manager.d()} inside
     * {@code MediaNotificationManager$mediaControllerCallback$1.a(MediaMetadataCompat)}: if {@code startNotification}
     * was deferred while metadata was null, promotes the service now that metadata is available.
     */
    @SuppressWarnings("unused")
    public static void onMetadataReadyForNotification(Object manager, int playbackState) {
        if (manager == null) return;
        try {
            boolean inForeground = false;
            Service service = readManagerService(manager);
            if (service != null) {
                boolean cached = readServiceInForeground(service);
                inForeground = isActuallyInForeground(manager, service, cached);
            }
            String methodName = shouldStartNotificationOnMetadata(playbackState, inForeground)
                    ? START_NOTIFICATION_METHOD
                    : UPDATE_NOTIFICATION_METHOD;
            manager.getClass().getMethod(methodName).invoke(manager);
        } catch (Throwable ex) {
            Logger.printException(() -> "MediaNotificationManager: metadata notification update failed", ex);
        }
    }

    private static Object readManagerController(Object manager) throws Exception {
        Field field = managerControllerField;
        if (field == null || field.getDeclaringClass() != manager.getClass()) {
            field = Reflect.field(manager.getClass(),
                    candidate -> candidate.getType().getName().endsWith(".MediaControllerCompat"));
            managerControllerField = field;
        }
        return field == null ? null : field.get(manager);
    }

    private static Service readManagerService(Object manager) throws Exception {
        Field field = managerServiceField;
        if (field == null || field.getDeclaringClass() != manager.getClass()) {
            field = Reflect.field(manager.getClass(),
                    candidate -> Service.class.isAssignableFrom(candidate.getType()));
            managerServiceField = field;
        }
        return field == null ? null : (Service) field.get(manager);
    }

    private static boolean readServiceInForeground(Service service) throws Exception {
        Field field = serviceInForegroundField;
        if (field == null || field.getDeclaringClass() != service.getClass()) {
            // MediaService.N0 is initialized by MediaNotificationManager; read it via cached foreground check if absent.
            field = Reflect.field(service.getClass(),
                    candidate -> candidate.getType() == boolean.class && "N0".equals(candidate.getName()));
            serviceInForegroundField = field;
        }
        if (field != null) return field.getBoolean(service);
        return Build.VERSION.SDK_INT >= 29 && hasMediaPlaybackType(readForegroundServiceType(service));
    }

    private static Object readControllerMetadata(Object controller) throws Exception {
        Method method = controllerMetadataMethod;
        if (method == null || !method.getDeclaringClass().isInstance(controller)) {
            method = controller.getClass().getMethod("b");
            controllerMetadataMethod = method;
        }
        return method.invoke(controller);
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
