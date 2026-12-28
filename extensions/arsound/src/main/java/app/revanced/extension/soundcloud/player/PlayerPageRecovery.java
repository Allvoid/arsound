package app.revanced.extension.soundcloud.player;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;
import app.revanced.extension.soundcloud.shared.Rx;

/**
 * Prevents the player page and mini-player from getting permanently stuck on "Unavailable" while a track is playing.
 * <p>
 * SoundCloud's {@code TrackPlayerPageDataSource} caches one RxJava {@code BehaviorSubject<TrackItem>} per track URN in
 * an {@code LruCache}, and maps every non-{@code Found} {@code SingleItemResponse} from {@code TrackItemRepository.hotTrack()}
 * into {@code Notification.createOnComplete()} followed by {@code dematerialize()}. A single transient {@code NotFound}
 * (network/VPN hiccup, region-guard transition, or a fresh My Wave track whose Room row is still syncing while
 * {@code InstantFilePlayback} already plays the prefetched file) terminates the {@code BehaviorSubject} permanently
 * and leaves that dead subject in the cache. Every subsequent bind then hits {@code switchIfEmpty(new PlayerTrackState())}
 * and renders "Unavailable" with no title, artist, waveform or play button even though audio plays normally.
 */
@SuppressWarnings("unused")
public final class PlayerPageRecovery {
    private static volatile Class<?> cachedSubjectClass;
    private static volatile Field[] cachedAtomicRefFields;

    private PlayerPageRecovery() {
    }

    /**
     * Injection point. Called right after {@code TrackPlayerPageDataSource.a()} reads a cached {@code BehaviorSubject}
     * from its {@code LruCache}. Returns {@code null} if the cached subject has already completed or errored so the
     * caller creates a fresh subject and re-subscribes to {@code hotTrack(urn)}.
     */
    public static Object aliveSubject(Object subject) {
        if (subject == null) return null;
        try {
            if (isTerminatedSubject(subject)) {
                logInfo("Player page: discarding terminated cached track stream");
                return null;
            }
        } catch (Throwable ex) {
            logDebug("Player page: could not inspect cached track stream: " + ex);
        }
        return subject;
    }

    /**
     * Injection point. Wraps the {@code Observable<SingleItemResponse<TrackItem>>} returned by
     * {@code TrackItemRepository.hotTrack(urn)} in {@code TrackPlayerPageDataSource.a()} so transient {@code NotFound}
     * emissions do not kill the hot subscription before the track finishes syncing into Room.
     */
    public static Object keepHotTrackAlive(Object hotTrackObservable, Object trackUrn) {
        if (hotTrackObservable == null) return null;
        try {
            return Rx.filterObservable(hotTrackObservable, response -> shouldForwardResponse(response, trackUrn));
        } catch (Throwable ex) {
            Logger.printException(() -> "Player page: could not guard hotTrack stream", ex);
            return hotTrackObservable;
        }
    }

    static boolean shouldForwardResponse(Object response, Object trackUrn) {
        if (response == null) return true;
        String className = response.getClass().getName();
        if (!className.endsWith("$NotFound")) return true;

        boolean hasException = readNotFoundException(response) != null;
        boolean locallyPlayable = isLocallyPlayableOrActive(trackUrn);
        if (shouldDropNotFound(hasException, locallyPlayable)) {
            logInfo("Player page: ignoring transient NotFound for " + trackUrn
                    + " (error=" + hasException + ", playable=" + locallyPlayable + ")");
            return false;
        }
        return true;
    }

    static boolean shouldDropNotFound(boolean hasException, boolean locallyPlayableOrActive) {
        return hasException || locallyPlayableOrActive;
    }

    private static boolean isLocallyPlayableOrActive(Object trackUrn) {
        if (trackUrn == null) return false;
        try {
            if (CurrentPlayState.isActiveTrack(trackUrn)) return true;
        } catch (Throwable ignored) {
        }
        try {
            String trackId = DownloadTrackPatch.parseTrackId(trackUrn);
            if (trackId != null && DownloadTrackPatch.playableSource(trackId) != null) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Object readNotFoundException(Object notFound) {
        try {
            Method getException = notFound.getClass().getMethod("getException");
            return getException.invoke(notFound);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Returns true when an RxJava {@code BehaviorSubject} has already reached a terminal state
     * ({@code onComplete} or {@code onError}). Works with both unshrunk RxJava ({@code hasComplete}/{@code hasThrowable})
     * and R8-shrunk RxJava (inspecting the {@code AtomicReference} fields for {@code NotificationLite} or {@code Throwable}).
     */
    static boolean isTerminatedSubject(Object subject) {
        if (subject == null) return false;
        Boolean direct = checkStandardTerminalMethods(subject);
        if (direct != null) return direct;

        for (Field field : atomicRefFieldsOf(subject.getClass())) {
            try {
                Object ref = field.get(subject);
                if (!(ref instanceof AtomicReference)) continue;
                Object value = ((AtomicReference<?>) ref).get();
                if (isTerminalMarker(value)) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static Boolean checkStandardTerminalMethods(Object subject) {
        try {
            Method hasComplete = subject.getClass().getMethod("hasComplete");
            Method hasThrowable = subject.getClass().getMethod("hasThrowable");
            return Boolean.TRUE.equals(hasComplete.invoke(subject))
                    || Boolean.TRUE.equals(hasThrowable.invoke(subject));
        } catch (NoSuchMethodException ignored) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isTerminalMarker(Object value) {
        if (value == null) return false;
        if (value instanceof Throwable) return true;
        String simple = value.getClass().getSimpleName();
        return "NotificationLite".equals(simple) || "ErrorNotification".equals(simple);
    }

    private static void logInfo(String message) {
        try {
            Logger.printInfo(() -> message);
        } catch (Throwable ignored) {
        }
    }

    private static void logDebug(String message) {
        try {
            Logger.printDebug(() -> message);
        } catch (Throwable ignored) {
        }
    }

    private static Field[] atomicRefFieldsOf(Class<?> type) {
        if (cachedSubjectClass == type && cachedAtomicRefFields != null) return cachedAtomicRefFields;
        List<Field> found = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (AtomicReference.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    found.add(field);
                }
            }
        }
        Field[] result = found.toArray(new Field[0]);
        cachedSubjectClass = type;
        cachedAtomicRefFields = result;
        return result;
    }
}
