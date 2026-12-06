package app.revanced.extension.soundcloud.player;

import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Method;

import app.revanced.extension.shared.Logger;

/**
 * SoundCloud's player volume ({@code BaseExoPlayer.setVolume}), not the phone's: the volume buttons are untouched.
 * More than one feature lowers it: the smooth transition between tracks ({@link Crossfade}) and the fade at the end of
 * the sleep timer ({@link SleepFade}). Each sets a level of its own from 0 to 1, and the player gets their product, so
 * a transition during the sleep fade does not jump back to full volume.
 * <p>
 * The player is bound when an item starts ({@link PlaybackEvents#onPlay}); its volume is set on the player's own
 * thread, which {@link #handler} runs on.
 */
final class PlayerVolume {
    /** The features that set a level. */
    enum Source {
        CROSSFADE,
        SLEEP
    }

    private static final Object lock = new Object();
    private static final float[] levels = new float[Source.values().length];
    private static Handler handler;
    private static Object player;
    private static Method setVolume;
    private static Method getVolume;
    /** The last volume set on the player; 1 when nothing is touched. */
    private static float applied = 1f;
    /** True after binding a different BaseExoPlayer instance until its volume has been written at least once. */
    private static boolean syncNeeded;

    static {
        java.util.Arrays.fill(levels, 1f);
    }

    private PlayerVolume() {
    }

    /** An item starts on this player. Runs on the player's thread. */
    static void bind(Object exoPlayer) throws NoSuchMethodException {
        synchronized (lock) {
            if (handler != null && player == exoPlayer) return;
            Looper looper = Looper.myLooper();
            handler = new Handler(looper != null ? looper : Looper.getMainLooper());
            setVolume = exoPlayer.getClass().getMethod("setVolume", float.class);
            try {
                getVolume = exoPlayer.getClass().getMethod("getVolume");
            } catch (NoSuchMethodException ignored) {
                getVolume = null;
            }
            player = exoPlayer;
            // SoundCloud keeps separate BaseExoPlayer instances (file/progressive vs HLS). A fade-out can leave
            // the previous player at 0.00, so a newly bound instance must always get the target volume written.
            syncNeeded = true;
        }
    }

    /** The handler of the player's thread, or null before any item started. */
    static Handler handler() {
        synchronized (lock) {
            return handler;
        }
    }

    /** The volume the levels ask for together. */
    static float product(float... parts) {
        float result = 1f;
        for (float part : parts) result *= Math.max(0f, Math.min(1f, part));
        return result;
    }

    /**
     * Whether {@code setVolume(target)} must be called on the player. Full volume is normally skipped once applied,
     * unless a different player instance was just bound ({@code needsSync}) or the player itself reports silence
     * ({@link AudioDiagnostics#isSilent}) while we want audible sound — SoundCloud's own ducking uses 0.10, which
     * stays above {@link AudioDiagnostics#SILENT_BELOW}, so legitimate ducking is never overwritten.
     */
    static boolean shouldApply(float target, float applied, boolean needsSync, float actual) {
        if (needsSync) return true;
        if (target < 1f || applied < 1f) return true;
        return !Float.isNaN(actual) && AudioDiagnostics.isSilent(actual) && !AudioDiagnostics.isSilent(target);
    }

    /**
     * Sets the level of one feature and puts the product of all levels on the player. Call it on the player's thread.
     * Full volume is set once per bound player instance, unless the player itself fell silent; a lower volume is set on
     * every call because SoundCloud sets full volume itself when an item starts, and the lower level must win over it.
     */
    static void set(Source source, float level) {
        float target;
        float prevApplied;
        boolean needsSync;
        Object current;
        Method setter;
        Method getter;
        float crossfade, sleep;
        synchronized (lock) {
            levels[source.ordinal()] = level;
            target = product(levels);
            prevApplied = applied;
            needsSync = syncNeeded;
            current = player;
            setter = setVolume;
            getter = getVolume;
            crossfade = levels[Source.CROSSFADE.ordinal()];
            sleep = levels[Source.SLEEP.ordinal()];
        }
        float actual = (!needsSync && target >= 1f && prevApplied >= 1f) ? readActual(current, getter) : Float.NaN;
        if (!shouldApply(target, prevApplied, needsSync, actual)) return;
        boolean restoredFromSilence = !needsSync && !Float.isNaN(actual)
                && AudioDiagnostics.isSilent(actual) && !AudioDiagnostics.isSilent(target);
        AudioDiagnostics.onVolume(target, crossfade, sleep);
        if (current == null || setter == null) return;
        if (restoredFromSilence) {
            Logger.printInfo(() -> "Player volume: player reported " + actual + " while target is " + target + ", restoring");
        }
        try {
            setter.invoke(current, target);
            synchronized (lock) {
                if (player == current) {
                    applied = target;
                    syncNeeded = false;
                }
            }
        } catch (Throwable ex) {
            Logger.printException(() -> "Player volume: could not set it", ex);
        }
    }

    /**
     * Restores the player's volume when a newly bound player instance has not been synced yet or the player reports
     * silence while the requested target is audible (e.g. on resume of the same track). Call on the player's thread.
     */
    static void restoreIfSilent() {
        float target;
        boolean needsSync;
        Object current;
        Method setter;
        Method getter;
        synchronized (lock) {
            target = product(levels);
            needsSync = syncNeeded;
            current = player;
            setter = setVolume;
            getter = getVolume;
        }
        if (current == null || setter == null) return;
        float actual = needsSync ? Float.NaN : readActual(current, getter);
        boolean silentMismatch = !Float.isNaN(actual)
                && AudioDiagnostics.isSilent(actual) && !AudioDiagnostics.isSilent(target);
        if (!needsSync && !silentMismatch) return;
        if (silentMismatch) {
            Logger.printInfo(() -> "Player volume: player reported " + actual + " on resume while target is " + target + ", restoring");
        }
        try {
            setter.invoke(current, target);
            synchronized (lock) {
                if (player == current) {
                    applied = target;
                    syncNeeded = false;
                }
            }
        } catch (Throwable ex) {
            Logger.printException(() -> "Player volume: could not restore it", ex);
        }
    }

    /** {@link #set} from any thread: it runs on the player's thread. Before any item started only the level is kept. */
    static void post(Source source, float level) {
        Handler current;
        synchronized (lock) {
            current = handler;
            if (current == null) {
                levels[source.ordinal()] = level;
                return;
            }
        }
        current.post(() -> set(source, level));
    }

    /** The last volume this class put on the player: 1 when nothing was touched. */
    static float applied() {
        synchronized (lock) {
            return applied;
        }
    }

    /**
     * The volume the player itself reports, to compare with {@link #applied}: SoundCloud sets its own too. NaN when the
     * player has no such method or is not bound.
     */
    static float actual() {
        Object current;
        Method getter;
        synchronized (lock) {
            current = player;
            getter = getVolume;
        }
        return readActual(current, getter);
    }

    private static float readActual(Object current, Method getter) {
        if (current == null || getter == null) return Float.NaN;
        try {
            Object value = getter.invoke(current);
            return value instanceof Number ? ((Number) value).floatValue() : Float.NaN;
        } catch (Throwable ex) {
            return Float.NaN;
        }
    }

    /** The level one feature asks for now. */
    static float level(Source source) {
        synchronized (lock) {
            return levels[source.ordinal()];
        }
    }
}
