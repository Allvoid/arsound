package app.revanced.extension.soundcloud.player;

import java.util.concurrent.atomic.AtomicBoolean;

import app.revanced.extension.shared.Logger;

/**
 * Keeps music playing across automatic track transitions (#199).
 * <p>
 * Before every start and resume SoundCloud's {@code LocalPlayback.o()} asks Android for the audio focus,
 * and {@code PlaybackManager} silently gives up when the answer is not {@code GRANTED}. On Android 15-17 a
 * request made in the background while the app already holds the focus (the automatic next track) may answer
 * {@code FAILED} or {@code DELAYED}: the player stays in {@code STATE_ENDED} with nothing playing, and even a
 * later {@code AUDIOFOCUS_GAIN} does not resume it. The guard remembers when the focus is held, skips a
 * request that would ask for it again, and treats a refusal of such a request as "keep playing".
 * <p>
 * The decisions are plain booleans, so they are tested on the JVM.
 */
@SuppressWarnings("unused")
public final class AudioFocusGuard {
    /** {@code AudioManager.AUDIOFOCUS_GAIN}. */
    private static final int FOCUS_GAIN = 1;
    /** {@code AudioManager.AUDIOFOCUS_LOSS}. */
    private static final int FOCUS_LOSS = -1;
    /** {@code AudioManager.AUDIOFOCUS_LOSS_TRANSIENT}. */
    private static final int FOCUS_LOSS_TRANSIENT = -2;
    /** {@code AudioManager.AUDIOFOCUS_REQUEST_GRANTED}. */
    public static final int REQUEST_GRANTED = 1;

    private static final AtomicBoolean hasFocus = new AtomicBoolean(false);
    private static final AtomicBoolean warnedRefusal = new AtomicBoolean(false);

    private AudioFocusGuard() {
    }

    /** Injection point: the start of {@code LocalPlayback.o()}. True skips a request for the held focus. */
    public static boolean skipRequest() {
        if (!hasFocus.get()) return false;
        // The skipped request is still a start of playback: the foreground promotion that rides on a granted
        // request (Android 17, window visible) must not be lost with it.
        MediaForegroundGuard.onPlaybackRequested(true);
        return true;
    }

    /**
     * Injection point: every return of {@code LocalPlayback.o()}, with the platform's answer
     * ({@code AUDIOFOCUS_REQUEST_GRANTED/FAILED/DELAYED}).
     *
     * @return Whether the player may start.
     */
    public static boolean onRequestResult(int result) {
        boolean held = hasFocus.get();
        if (result == REQUEST_GRANTED) {
            hasFocus.set(true);
            return true;
        }
        boolean mayPlay = mayPlay(held, result);
        if (held && warnedRefusal.compareAndSet(false, true)) {
            Logger.printInfo(() -> "Audio focus: request answered " + result
                    + " while the focus is held, keeping playback");
        }
        return mayPlay;
    }

    /** Injection point of the app's focus listener: {@code AudioManager.OnAudioFocusChangeListener}. */
    public static void onFocusChange(int change) {
        if (change == FOCUS_GAIN) {
            hasFocus.set(true);
        } else if (change == FOCUS_LOSS || change == FOCUS_LOSS_TRANSIENT) {
            hasFocus.set(false);
        }
        // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK still holds the focus.
    }

    /** Injection point of {@code LocalPlayback.stop()}, right after the focus is abandoned. */
    public static void onAbandon() {
        hasFocus.set(false);
    }

    /**
     * Pure: whether the player may start after the platform answered [result] and it held the focus
     * ([holdsFocus]) before the request. A grant always allows it; a refusal only when the focus was
     * already held, since the refusal then says nothing about the focus actually in use.
     */
    public static boolean mayPlay(boolean holdsFocus, int result) {
        return result == REQUEST_GRANTED || holdsFocus;
    }

    /**
     * Pure: a {@code STATE_ENDED} event with {@code playWhenReady == false} is the echo of a track that has
     * already ended (the user pressed pause on the ended player), not a new completion.
     *
     * @param playWhenReady The first argument of {@code onPlayerStateChanged}.
     * @param playbackState The second argument of {@code onPlayerStateChanged} ({@code STATE_ENDED == 4}).
     */
    public static boolean ignoreEndedWhilePaused(boolean playWhenReady, int playbackState) {
        return !playWhenReady && playbackState == 4;
    }
}
