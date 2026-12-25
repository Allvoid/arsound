package app.revanced.extension.soundcloud.player;

/** Tracks the uninterrupted playback for which MediaForegroundGuard saw a visible promotion. */
final class PlaybackPromotion {
    private static final int STATE_READY = 3;
    private enum State { UNKNOWN, PLAYING, PAUSED }

    volatile boolean pinnedWhileVisible;
    private volatile State playback = State.UNKNOWN;

    void reset() {
        playback = State.UNKNOWN;
        pinnedWhileVisible = false;
    }

    void onPlayerStateChanged(boolean playWhenReady, int state) {
        // ExoPlayer reports false/BUFFERING while preparing even the first requested track.
        // Only a pause of a ready player invalidates the promotion made before preparation.
        if (state != STATE_READY) {
            playback = State.UNKNOWN;
        } else if (playWhenReady) {
            playback = State.PLAYING;
        } else {
            playback = State.PAUSED;
            pinnedWhileVisible = false;
        }
    }

    boolean needsRefresh() {
        return playback == State.PLAYING && !pinnedWhileVisible;
    }

    /** A new controller can receive progress without a fresh READY event. */
    boolean allowProgressCheck() {
        return playback != State.PAUSED;
    }
}
