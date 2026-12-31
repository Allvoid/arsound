package app.revanced.extension.soundcloud.player;

/**
 * Pure playback-gating and sizing policy for {@link AnimatedTrackCover}.
 * Separated from Android views so state-sync edge cases are unit-tested directly.
 */
final class AnimatedCoverPolicy {
    static final float MIN_EXPAND_TO_PLAY = 0.25f;

    private AnimatedCoverPolicy() {
    }

    /**
     * Resolves whether a bound player page represents the currently active track.
     * When the playback clock already knows the playing URN, it overrides SoundCloud's lagging page flag
     * (matching {@code LyricsLayer.isCurrentTrack}); otherwise falls back to {@code flagCurrent}.
     */
    static boolean isCurrentTrack(String boundUrn, String boundAudioName, boolean flagCurrent,
                                  String clockUrn, String clockAudioName) {
        if (boundUrn == null && boundAudioName == null) return false;
        if (clockUrn != null) {
            if (boundAudioName != null && clockAudioName != null) {
                return boundAudioName.equals(clockAudioName);
            }
            return clockUrn.equals(boundUrn);
        }
        return flagCurrent;
    }

    /**
     * Uses the last observed sheet slide fraction once known, or falls back to the window-position guess
     * before the first slide event arrives.
     */
    static float effectiveExpand(boolean expandKnown, float lastExpand, float guessedExpand) {
        return expandKnown ? lastExpand : guessedExpand;
    }

    /** Whether an animated cover slot is allowed to decode and animate right now. */
    static boolean mayPlay(boolean hasMedia, boolean broken, boolean hasMediaView, boolean current,
                           boolean appResumed, boolean windowVisible, boolean attached,
                           float expand, boolean powerSaveMode) {
        return hasMedia && !broken && hasMediaView
                && current && appResumed && windowVisible && attached
                && expand > MIN_EXPAND_TO_PLAY && !powerSaveMode;
    }

    /**
     * Scales dimensions so the short side is at most {@code maxShortSide} while keeping aspect ratio and >= 1px.
     * Returns null when no downscaling is needed.
     */
    static int[] scaledSizeByShortSide(int width, int height, int maxShortSide) {
        if (width <= 0 || height <= 0 || maxShortSide <= 0) return null;
        int shortSide = Math.min(width, height);
        if (shortSide <= maxShortSide) return null;
        float scale = maxShortSide / (float) shortSide;
        return new int[]{Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale))};
    }

    /**
     * Scales dimensions so the long side is at most {@code maxLongSide} while keeping aspect ratio and >= 1px.
     * Returns null when no downscaling is needed.
     */
    static int[] scaledSizeByLongSide(int width, int height, int maxLongSide) {
        if (width <= 0 || height <= 0 || maxLongSide <= 0) return null;
        int longSide = Math.max(width, height);
        if (longSide <= maxLongSide) return null;
        float scale = maxLongSide / (float) longSide;
        return new int[]{Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale))};
    }
}
