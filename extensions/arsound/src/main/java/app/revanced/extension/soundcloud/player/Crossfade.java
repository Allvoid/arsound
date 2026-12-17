package app.revanced.extension.soundcloud.player;

import android.os.Handler;
import android.os.SystemClock;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.settings.BoolSettings;
import app.revanced.extension.soundcloud.settings.Settings;

/**
 * Smooth transition between tracks: the end of a track fades out, and the next track, when the first one ended by
 * itself, fades in. When the next track is on the phone the two overlap: its beginning plays in a second player during
 * the fade-out ({@link CrossfadeOverlap}) and SoundCloud goes on from there. Otherwise one after the other: SoundCloud
 * has one player. A track the user picks or skips to starts at full volume.
 * <p>
 * The player reports its position about twice a second ({@link #onProgress}); in between it is counted from the
 * clock, and while a fade runs the volume is set every {@link #TICK_MS} on the player's own thread. The volume is
 * SoundCloud's player volume ({@link PlayerVolume}), shared with the sleep timer's fade.
 */
public final class Crossfade {
    private static final long TICK_MS = 40;
    /** A track shorter than three fades fades for a third of its length. */
    private static final int FADES_PER_TRACK = 3;
    /** How long after its last report the position is still counted on: longer means paused or stuck. */
    private static final long REPORT_GAP_MS = 1500;
    /** How close to its end the last track must have been for the next one to fade in: it ended by itself. */
    private static final long ENDED_SLACK_MS = 1500;
    /**
     * Maximum gap between the previous track's last progress report and the next track's start. Kept short on purpose:
     * after a pause the last report is still recent, and a track the person picks then must start at full volume
     * rather than fade in as if it had followed on by itself.
     */
    private static final long TRACK_SWITCH_WAIT_MS = REPORT_GAP_MS + ENDED_SLACK_MS;
    /** How long a track that fades in is kept silent while it has not started yet. */
    private static final long START_WAIT_MS = 15_000;

    private static final Object lock = new Object();
    private static final Runnable TICK = Crossfade::tick;
    private static Handler handler;
    private static boolean fadingIn;
    /** Whether the playing track has reported a position yet: until then it is not heard, so no time is counted. */
    private static boolean reported;
    private static long position, duration, reportedAt;
    private Crossfade() {
    }

    public static boolean isEnabled() {
        return BoolSettings.CROSSFADE.get();
    }

    /** The length of one fade in milliseconds. */
    static long fadeMs() {
        return Math.max(1, Settings.getLong(Settings.CROSSFADE_SECONDS, 6)) * 1000;
    }

    /**
     * An item starts or resumes ({@link PlaybackEvents#onPlay}). Runs on the player's thread.
     *
     * @param newTrack   False when the same track resumes: it keeps its fade.
     * @param overlapped The track goes on from {@link CrossfadeOverlap}: it faded in there already.
     */
    static void onPlay(Object exoPlayer, boolean newTrack, boolean overlapped) {
        try {
            boolean muteNow;
            synchronized (lock) {
                PlayerVolume.bind(exoPlayer);
                handler = PlayerVolume.handler();
                if (!newTrack) {
                    muteNow = false;
                } else {
                    boolean ended = duration > 0
                            && SystemClock.uptimeMillis() - reportedAt < TRACK_SWITCH_WAIT_MS
                            && duration - position <= fadeLength(duration) + ENDED_SLACK_MS;
                    fadingIn = isEnabled() && ended && !overlapped;
                    muteNow = fadingIn;
                    position = 0;
                    duration = 0;
                    reported = false;
                    reportedAt = SystemClock.uptimeMillis();
                }
            }
            if (!newTrack) {
                // A pause stops the reports but not the tick: it may have left the crossfade level near 0, and the
                // next tick comes only with the next report. The level goes back to full first; a fade that is still
                // due is applied again by that tick.
                PlayerVolume.set(PlayerVolume.Source.CROSSFADE, 1f);
                PlayerVolume.restoreIfSilent();
                return;
            }
            // Silence immediately on the player thread so there is no loud blip before TICK runs, then reassert via TICK
            // in case SoundCloud sets full volume right after onPlay. Otherwise restore immediately if this player
            // instance was left at 0.00 by an earlier fade-out.
            PlayerVolume.set(PlayerVolume.Source.CROSSFADE, muteNow ? 0f : 1f);
            handler.post(TICK);
        } catch (Throwable ex) {
            Logger.printException(() -> "Crossfade: could not follow the new track", ex);
        }
    }

    /** A position report of the player ({@link PlaybackEvents#onProgress}), about twice a second while it plays. */
    static void onProgress(long position, long duration) {
        Handler current;
        synchronized (lock) {
            Crossfade.position = position;
            Crossfade.duration = duration;
            reported = true;
            reportedAt = SystemClock.uptimeMillis();
            current = handler;
        }
        // The smooth transition overlaps with a fade; without it the gapless change overlaps without one (fade 0).
        if (isEnabled()) CrossfadeOverlap.onProgress(position, duration, fadeLength(duration));
        else if (BoolSettings.GAPLESS.get()) CrossfadeOverlap.onProgress(position, duration, 0);
        if (current != null) current.post(TICK);
    }

    /** Sets the volume for the counted position and comes back while a fade runs. Runs on the player's thread. */
    private static void tick() {
        float target;
        boolean again;
        synchronized (lock) {
            handler.removeCallbacks(TICK);
            long now = SystemClock.uptimeMillis();
            boolean reporting = now - reportedAt < REPORT_GAP_MS;
            // Between two reports the position runs on at the track's speed: wall milliseconds times the factor (review r16: at 140 %
            // the fade-out lagged up to 200 ms behind the overlap's fade-in, which runs on the wall clock, and jumped at each report).
            long at = position + (reporting && reported ? mediaElapsed(now - reportedAt, CrossfadeOverlap.playingFactor()) : 0);
            long fade = fadeLength(duration);
            if (fadeInTimedOut(reported, now - reportedAt)) fadingIn = false;
            target = isEnabled() ? volumeAt(at, duration, fadingIn, fade) : 1f;
            if (target >= 1f && at >= fade) fadingIn = false;
            // A track that fades in may buffer for a while before its first report: its silence is kept until then.
            boolean starting = fadingIn && !reported && now - reportedAt < START_WAIT_MS;
            // Keep ticking within 1 s of the fade-out boundary so the fade starts on the exact frame instead of up to 500 ms late.
            boolean nearFadeOut = isEnabled() && duration > 0 && duration - at <= fade + 1_000;
            again = (reporting || starting) && (target < 1f || nearFadeOut);
        }
        PlayerVolume.set(PlayerVolume.Source.CROSSFADE, target);
        if (again) handler.postDelayed(TICK, TICK_MS);
    }

    static boolean fadeInTimedOut(boolean reported, long ageMs) {
        return ageMs >= (reported ? REPORT_GAP_MS : START_WAIT_MS);
    }

    /** Track time that passes in {@code wallMs} of real time at the speed factor (1 when unknown). */
    static long mediaElapsed(long wallMs, float factor) {
        return factor <= 0f ? wallMs : Math.round(wallMs * (double) factor);
    }

    private static long fadeLength(long duration) {
        long fade = fadeMs();
        return duration > 0 ? Math.min(fade, duration / FADES_PER_TRACK) : fade;
    }

    /**
     * The volume at a place of a track: fading in from its start (when it fades in), fading out towards its end, full
     * in between. Uses an equal-power sine curve ({@code sin(level * pi/2)}) matching {@link CrossfadeOverlap}, so the
     * combined loudness of two overlapping tracks stays level ({@code sin^2 + cos^2 = 1}) with no midpoint dip.
     *
     * @param duration 0 while the length is not known yet: then only the fade in applies.
     */
    static float volumeAt(long position, long duration, boolean fadeIn, long fade) {
        float level = 1f;
        if (fadeIn && position < fade) level = Math.min(level, position / (float) fade);
        if (duration > 0 && duration - position < fade) level = Math.min(level, (duration - position) / (float) fade);
        level = Math.max(0f, Math.min(1f, level));
        return (float) Math.sin(level * (Math.PI * 0.5));
    }
}
