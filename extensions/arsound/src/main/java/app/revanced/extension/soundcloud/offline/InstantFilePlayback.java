package app.revanced.extension.soundcloud.offline;

import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;
import app.revanced.extension.soundcloud.shared.Reflect;
import app.revanced.extension.soundcloud.shared.Rx;

/**
 * Starts downloaded tracks from their file without waiting for SoundCloud.
 * <p>
 * Before playing a track SoundCloud waits for two things together: the track from its repository
 * ({@code SYNC_MISSING}, which goes to the server when the stored copy is missing or stale) and the
 * notification metadata. Neither has a timeout. On a network that accepts connections but never
 * answers (filtered or throttled), the player stayed in "buffering" forever although the file was
 * on the phone, and switching tracks queued up behind the stuck request.
 * <p>
 * Now a downloaded track gets its playback item straight from the file, and no track waits for the
 * metadata at all. The metadata carries the 500x500 cover for the notification: it takes about 1.5 s
 * even on a good connection, many seconds on a slow one, and never comes offline. It is set on the
 * notification by itself when it arrives, so waiting for it only delayed the sound. Worse, while a
 * streamed track waited, the previous one kept playing: the player screen already showed the new
 * track at 0:00 and the old track's position, and the notification the old title.
 * <p>
 * Instead of the metadata, playback gets Arsound's own failure right away. SoundCloud also starts
 * the current track on its first metadata if the player is playing (this is how a skip starts the
 * next track), so the own failure counts as that first metadata. Otherwise the real metadata,
 * arriving later, restarted the track that was already playing.
 */
@SuppressWarnings("unused")
public final class InstantFilePlayback {
    private static final Handler handler = new Handler(Looper.getMainLooper());

    /** A failure of its own, so it can be told apart from SoundCloud's shared failure. */
    private static volatile Object instantFailure;

    private InstantFilePlayback() {
    }

    /** The path of a local (imported or downloaded) file of the track, or its media store URI; null if none can be opened. */
    static String playableFileSource(Object trackUrn) {
        if (trackUrn == null) return null;
        java.io.File imported = app.revanced.extension.soundcloud.local.LocalAdditions.importedFileOf(trackUrn);
        if (imported != null && imported.isFile()) return imported.getPath();
        return DownloadTrackPatch.playableSource(DownloadTrackPatch.parseTrackId(trackUrn));
    }

    /**
     * Injection point. Called with the playback item SoundCloud is about to wait for.
     * <p>
     * The item is built lazily ({@code MaybeDefer(Supplier)}): SoundCloud subscribes to this chain twice, once only
     * for the notification metadata (the item is thrown away) and once for playback. Built eagerly, the start
     * position of the smooth transition was worked out twice, the first time for nothing, and the second, later
     * value was the only one used (#208). Now only a real subscription touches it.
     *
     * @param maybe           {@code Maybe<PlaybackItem>} built by SoundCloud.
     * @param trackSourceInfo The {@code TrackSourceInfo} of the queue item.
     * @param position        The start position in milliseconds.
     * @param trackUrn        The {@code TrackUrn}.
     * @return A {@code Maybe} with a file playback item, or the original one.
     */
    public static Object deferredPlaybackItem(Object maybe, Object trackSourceInfo, long position, Object trackUrn) {
        try {
            ClassLoader loader = maybe.getClass().getClassLoader();
            Class<?> supplierClass = Reflect.type(loader, "io.reactivex.rxjava3.functions.Supplier");
            Object supplier = Proxy.newProxyInstance(loader, new Class<?>[]{supplierClass}, (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
                return playbackItem(maybe, trackSourceInfo, position, trackUrn);
            });
            // Maybe.defer is gone from the shrunk RxJava, but MaybeDefer itself is still there: SoundCloud
            // constructs it directly too.
            Class<?> deferClass = Reflect.type(loader, "io.reactivex.rxjava3.internal.operators.maybe.MaybeDefer");
            return deferClass.getConstructor(supplierClass).newInstance(supplier);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not defer the playback item", ex);
            return maybe;
        }
    }

    /**
     * Builds the file playback item of a downloaded track, or returns SoundCloud's own.
     *
     * @param maybe           {@code Maybe<PlaybackItem>} built by SoundCloud.
     * @param trackSourceInfo The {@code TrackSourceInfo} of the queue item.
     * @param position        The start position in milliseconds.
     * @param trackUrn        The {@code TrackUrn}.
     * @return A {@code Maybe} with a file playback item, or the original one.
     */
    private static Object playbackItem(Object maybe, Object trackSourceInfo, long position, Object trackUrn) {
        java.io.File imported = app.revanced.extension.soundcloud.local.LocalAdditions.importedFileOf(trackUrn);
        String source = imported != null && imported.isFile()
                ? imported.getPath()
                : DownloadTrackPatch.playableSource(DownloadTrackPatch.parseTrackId(trackUrn));
        if (source == null) return maybe;
        // The smooth transition already plays its beginning in a second player: it goes on from there.
        if (imported == null) {
            position = app.revanced.extension.soundcloud.player.CrossfadeOverlap.startPosition(
                    DownloadTrackPatch.parseTrackId(trackUrn), position);
        }
        try {
            ClassLoader loader = maybe.getClass().getClassLoader();
            Class<?> streamClass = Reflect.type(loader, "com.soundcloud.android.playback.core.stream.Stream");
            Class<?> fileStreamClass = Reflect.type(loader, "com.soundcloud.android.playback.core.stream.Stream$FileStream");
            Class<?> knownClass = Reflect.type(loader, "com.soundcloud.android.playback.core.stream.Metadata$Known");
            Class<?> streamsClass = Reflect.type(loader, "com.soundcloud.android.playback.core.stream.Streams");
            Class<?> itemClass = Reflect.type(loader, "com.soundcloud.android.playback.AudioPlaybackItem");
            Object itemUrn = imported != null
                    ? app.revanced.extension.soundcloud.local.LocalAdditions.localTrackUrnFor(loader, imported, trackUrn)
                    : trackUrn;

            // Same arguments as SoundCloud uses for imported files: no metadata, default flags.
            Object fileStream = fileStreamClass.getConstructor(String.class, knownClass, int.class)
                    .newInstance(source, null, 14);
            Object none = Reflect.type(loader, "com.soundcloud.android.playback.core.stream.Stream$None")
                    .getConstructor().newInstance();
            Object streams = streamsClass.getConstructor(streamClass, streamClass).newInstance(fileStream, none);
            Object item = itemClass.getConstructor(streamsClass, long.class, long.class,
                            Reflect.type(loader, "com.soundcloud.android.playback.core.PlaybackItem$FadeOut"),
                            Reflect.type(loader, "com.soundcloud.android.foundation.attribution.TrackSourceInfo"),
                            Reflect.type(loader, "com.soundcloud.android.foundation.domain.TrackUrn"))
                    .newInstance(streams, position, 0L, null, trackSourceInfo, itemUrn);

            Class<?> maybeClass = Reflect.type(loader, "io.reactivex.rxjava3.core.Maybe");
            for (Method method : maybeClass.getMethods()) {
                if (Modifier.isStatic(method.getModifiers())
                        && method.getReturnType().getSimpleName().equals("MaybeJust")) {
                    final boolean isImported = imported != null;
                    Logger.printInfo(() -> (isImported ? "Playing imported file right away: " : "Playing downloaded file right away: ")
                            + trackUrn + " via " + DownloadedPlaybackPatch.route(source));
                    return method.invoke(null, item);
                }
            }
            throw new IllegalStateException("Maybe.just not found");
        } catch (Exception ex) {
            Logger.printException(() -> "Could not play local file right away", ex);
            return maybe;
        }
    }

    /**
     * Injection point. Called with the notification metadata SoundCloud waits for before playing.
     *
     * @param metadata  {@code Observable<MediaMetadataFetchResult>}.
     * @param queueItem The {@code PlayQueueItemWithContext}.
     * @return The metadata, not waited for: a failure of its own comes on the next turn of the main thread, so
     * SoundCloud starts playback at once, downloaded and streamed tracks alike; the real metadata still follows.
     */
    public static Object metadata(Object metadata, Object queueItem) {
        try {
            ClassLoader loader = metadata.getClass().getClassLoader();
            Object failure = instantFailure(loader);

            Class<?> sourceClass = Reflect.type(loader, "io.reactivex.rxjava3.core.ObservableSource");
            Object delayedFailure = delayedItem(loader, sourceClass, failure);

            // merge(metadata, delayedFailure): whichever comes first is used to start playback.
            return Rx.merge(metadata, delayedFailure);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not limit the metadata wait", ex);
            return metadata;
        }
    }

    /**
     * Injection point. Called with each notification metadata result of the current queue item.
     *
     * @param result A {@code MediaMetadataFetchResult}.
     * @return Whether it is the failure a track starts with, which SoundCloud should treat
     * as its first metadata.
     */
    public static boolean isStartWithoutMetadata(Object result) {
        return result != null && result == instantFailure;
    }

    private static Object instantFailure(ClassLoader loader) throws Exception {
        Object failure = instantFailure;
        if (failure == null) {
            Constructor<?> constructor = Reflect.type(loader, "com.soundcloud.android.playback.players.queue.MediaMetadataFetchResult$Failure")
                    .getDeclaredConstructor();
            constructor.setAccessible(true);
            failure = constructor.newInstance();
            instantFailure = failure;
        }
        return failure;
    }

    /** An ObservableSource that emits one item on the next main loop turn and completes. */
    private static Object delayedItem(ClassLoader loader, Class<?> sourceClass, Object value) throws Exception {
        Class<?> disposableClass = Reflect.type(loader, "io.reactivex.rxjava3.disposables.Disposable");
        Class<?> observerClass = Reflect.type(loader, "io.reactivex.rxjava3.core.Observer");
        Method onSubscribe = observerClass.getMethod("onSubscribe", disposableClass);
        Method onNext = observerClass.getMethod("onNext", Object.class);
        Method onComplete = observerClass.getMethod("onComplete");

        return Proxy.newProxyInstance(loader, new Class<?>[]{sourceClass}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);

            Object observer = args[0];
            AtomicBoolean disposed = new AtomicBoolean();
            Object disposable = Proxy.newProxyInstance(loader, new Class<?>[]{disposableClass}, (p, m, a) -> {
                if (m.getDeclaringClass() == Object.class) return objectMethod(p, m, a);
                if (m.getReturnType() == boolean.class) return disposed.get();
                disposed.set(true);
                return null;
            });
            onSubscribe.invoke(observer, disposable);
            handler.post(() -> {
                if (disposed.getAndSet(true)) return;
                try {
                    Logger.printInfo(() -> "Starting the track without waiting for the metadata");
                    onNext.invoke(observer, value);
                    onComplete.invoke(observer);
                } catch (Exception ex) {
                    Logger.printException(() -> "Delayed metadata failure", ex);
                }
            });
            return null;
        });
    }

    private static Object objectMethod(Object proxy, Method method, Object[] args) {
        switch (method.getName()) {
            case "equals":
                return proxy == args[0];
            case "hashCode":
                return System.identityHashCode(proxy);
            default:
                return "Arsound" + method.getDeclaringClass().getSimpleName();
        }
    }
}
