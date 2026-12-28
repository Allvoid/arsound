package app.revanced.extension.soundcloud.player;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.recommendations.DislikeAction;
import app.revanced.extension.soundcloud.shared.Reflect;

/**
 * The play mode button of the media notification: in order, repeat the queue, repeat the track, shuffled, shuffled on
 * repeat. Each tap moves to the next mode. SoundCloud keeps repeat and shuffle on its play queue, and its own buttons
 * for them are deep in the player's queue screen.
 * <p>
 * Android 13 and later draw the media notification from the media session, so the button is a custom action
 * of the playback state there. Older versions draw the actions of the notification itself, so the button is
 * also added to the notification, with a broadcast to {@link PlayModeReceiver}.
 */
@SuppressWarnings("unused")
public final class PlayModeButton {
    /** The custom action of the media session, and the broadcast of the notification action. */
    public static final String ACTION = "app.arsound.action.PLAY_MODE";
    /** The custom action of the media session and the broadcast of the "not for me" button. */
    public static final String DISLIKE_ACTION = "app.arsound.action.DISLIKE";

    private static final String STATE_BUILDER = "android.support.v4.media.session.PlaybackStateCompat$Builder";
    private static final String STATE = "android.support.v4.media.session.PlaybackStateCompat";
    private static final String CUSTOM_ACTION = STATE + "$CustomAction";
    private static final String NOTIFICATION_ACTION = "androidx.core.app.NotificationCompat$Action";

    // States of PlaybackStateCompat.
    private static final int STATE_PAUSED = 2;
    private static final int STATE_PLAYING = 3;
    private static final int STATE_BUFFERING = 6;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<Object> queueManager = new WeakReference<>(null);
    private static volatile WeakReference<Object> mediaService = new WeakReference<>(null);
    private static volatile WeakReference<Object> notificationManager = new WeakReference<>(null);
    /** The custom actions of the last state handed to the session: the like and the play mode. */
    private static volatile String lastActions;
    /** The last playback state SoundCloud gave the session, before the button was added: sent again after a tap. */
    private static volatile Object lastState;

    private PlayModeButton() {
    }

    /** Injection point. The end of the media notification manager's constructor. */
    public static void setNotificationManager(Object manager) {
        notificationManager = new WeakReference<>(manager);
    }

    /** Injection point. The end of the play queue manager's constructor; the app has one. */
    public static void setQueueManager(Object manager) {
        queueManager = new WeakReference<>(manager);
    }

    /**
     * Injection point at the start of {@code PlayQueueManager.F()} (unshuffle). A rapid double-tap on the unshuffle
     * button calls it a second time after the queue is already unshuffled, which throws {@code IllegalStateException}.
     *
     * @return {@code true} when the queue is already unshuffled and the call should be skipped.
     */
    public static boolean skipUnshuffleIfNotShuffled(Object manager) {
        if (manager == null) return false;
        try {
            Object queue = PlayQueueApi.queue(manager);
            return queue != null && !PlayQueueApi.isShuffled(queue);
        } catch (Throwable ex) {
            Logger.printDebug(() -> "Play mode: could not check shuffle state before unshuffle: " + ex);
            return false;
        }
    }

    /** SoundCloud's queue manager, or null before it is made. */
    static Object queueManager() {
        return queueManager.get();
    }

    // region Android 13 and later: the media session

    /** Injection point. The start of the media service's method that hands a playback state to the session. */
    public static void remember(Object service, Object state) {
        mediaService = new WeakReference<>(service);
        lastState = state;
    }

    private static Method sessionSetState;

    /**
     * Injection point. Replaces the media service's call that hands the playback state to the session. It runs for
     * every position update, so the method is looked up once; a failure to find it is a failure of the patch.
     */
    public static void setPlaybackState(Object session, Object state) throws Exception {
        Method method = sessionSetState;
        if (method == null) {
            Class<?> stateClass = Class.forName(STATE);
            for (Method candidate : session.getClass().getMethods()) {
                Class<?>[] params = candidate.getParameterTypes();
                if (params.length == 1 && params[0] == stateClass && candidate.getReturnType() == void.class) {
                    method = candidate;
                    break;
                }
            }
            if (method == null) throw new NoSuchMethodException("MediaSessionCompat.setPlaybackState(PlaybackStateCompat)");
            sessionSetState = method;
        }
        Object shown = withAction(state);
        method.invoke(session, shown);
        updateNotificationOnChange(shown);
    }

    /**
     * Android 12L and older show the actions of the notification, and SoundCloud rebuilds it only when playback
     * starts or stops. A like from the notification went through, but its heart stayed as it was, and a second tap
     * liked the track again instead of taking the like back. The notification is rebuilt whenever the like or the
     * play mode changes.
     */
    private static void updateNotificationOnChange(Object state) {
        if (android.os.Build.VERSION.SDK_INT >= 33 || state == null) return;
        try {
            StateApi api = stateApi();
            String actions = String.valueOf(api.customActions(state));
            String previous = lastActions;
            lastActions = actions;
            if (previous == null || previous.equals(actions)) return;
            int playback = api.playbackState(state);
            // Paused, playing or buffering: the notification is on screen. A stopped one must not come back.
            if (playback != STATE_PAUSED && playback != STATE_PLAYING && playback != STATE_BUFFERING) return;
            Object manager = notificationManager.get();
            if (manager == null) return;
            handler.post(() -> {
                try {
                    manager.getClass().getMethod("d").invoke(manager);
                } catch (Throwable ex) {
                    Logger.printException(() -> "Play mode: could not update the notification", ex);
                }
            });
        } catch (Throwable ex) {
            Logger.printException(() -> "Play mode: could not compare the notification actions", ex);
        }
    }

    /** The playback state classes looked up once: {@link #withAction} runs for every position update. */
    private static final class StateApi {
        /** {@code PlaybackStateCompat.Builder(PlaybackStateCompat)}: copies the state with its custom actions. */
        final Constructor<?> copy;
        final Method build;
        final Constructor<?> newCustomAction;
        final java.lang.reflect.Field builderActionsField;
        final java.lang.reflect.Field stateActionsField;
        final java.lang.reflect.Field stateIntField;
        final java.lang.reflect.Field customActionIdField;

        StateApi() throws Exception {
            Class<?> stateClass = Class.forName(STATE);
            Class<?> builderClass = Class.forName(STATE_BUILDER);
            Class<?> actionClass = Class.forName(CUSTOM_ACTION);
            copy = builderClass.getConstructor(stateClass);
            Method foundBuild = null;
            for (Method candidate : builderClass.getMethods()) {
                if (candidate.getParameterTypes().length == 0 && candidate.getReturnType() == stateClass) {
                    foundBuild = candidate;
                    break;
                }
            }
            if (foundBuild == null) throw new NoSuchMethodException("PlaybackStateCompat.Builder.build()");
            build = foundBuild;
            newCustomAction = actionClass.getConstructor(String.class, CharSequence.class, int.class, android.os.Bundle.class);
            builderActionsField = Reflect.field(builderClass, f -> List.class.isAssignableFrom(f.getType()));
            stateActionsField = Reflect.field(stateClass, f -> List.class.isAssignableFrom(f.getType()));
            stateIntField = Reflect.field(stateClass, f -> f.getType() == int.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers()));
            customActionIdField = Reflect.field(actionClass, f -> f.getType() == String.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers()));
            if (builderActionsField == null || stateActionsField == null || stateIntField == null || customActionIdField == null) {
                throw new NoSuchFieldException("PlaybackStateCompat fields missing");
            }
        }

        @SuppressWarnings("unchecked")
        List<Object> customActions(Object state) throws Exception {
            return (List<Object>) stateActionsField.get(state);
        }

        int playbackState(Object state) throws Exception {
            return stateIntField.getInt(state);
        }

        String actionId(Object customAction) throws Exception {
            return (String) customActionIdField.get(customAction);
        }

        @SuppressWarnings("unchecked")
        void addCustomAction(Object builder, String action, String name, int icon) throws Exception {
            List<Object> list = (List<Object>) builderActionsField.get(builder);
            if (list != null) list.add(newCustomAction.newInstance(action, name, icon, null));
        }
    }

    private static volatile StateApi stateApi;

    private static StateApi stateApi() throws Exception {
        StateApi known = stateApi;
        if (known == null) {
            known = new StateApi();
            stateApi = known;
        }
        return known;
    }

    /**
     * The state with the button as the last of its custom actions, whatever the state held before: the other actions
     * keep their order and each stays once. SoundCloud's method that gets the state also gets it again whenever the
     * metadata of a new track arrives (it hands the session's current state through once more), and after a tap on
     * the button. Only adding the button each time put a second one in front of the like: Android lays the custom
     * actions out in the order they were added, so the button took the like's place and the like the button's, until
     * the next position update (seconds on a slow start, as long as playback is paused).
     *
     * @return The state with the button among its custom actions, or the state as it was.
     */
    @SuppressWarnings("unchecked")
    private static Object withAction(Object state) {
        if (state == null) return null;
        try {
            StateApi api = stateApi();
            // A copy, never the state itself: SoundCloud edits the list of the state it is given in place, and the
            // session keeps that object. The list of a freshly built state is its own.
            Object clean = api.build.invoke(api.copy.newInstance(state));
            List<Object> actions = api.customActions(clean);
            Set<String> seen = new HashSet<>();
            int dropped = 0;
            for (Iterator<Object> it = actions.iterator(); it.hasNext(); ) {
                String id = api.actionId(it.next());
                // Ours is added again below; a repeat of any other action (the like, the end of casting) is stale.
                if (ACTION.equals(id) || DISLIKE_ACTION.equals(id) || !seen.add(id)) {
                    it.remove();
                    dropped++;
                }
            }
            if (dropped > 0) {
                int count = dropped;
                Logger.printDebug(() -> "Play mode: dropped " + count + " stale actions");
            }
            PlayMode mode = currentMode();
            int icon = mode == null ? 0 : icon(mode);
            // No queue: no button, and no stale one either.
            if (icon == 0) return clean;
            Object builder = api.copy.newInstance(clean);
            api.addCustomAction(builder, ACTION, mode.title(), icon);
            int dislike = DislikeAction.isAvailable() ? Utils.getResourceIdentifier(ResourceType.DRAWABLE, "arsound_dislike") : 0;
            if (dislike != 0) api.addCustomAction(builder, DISLIKE_ACTION, text("Не нравится", "Not for me"), dislike);
            return api.build.invoke(builder);
        } catch (Throwable ex) {
            Logger.printException(() -> "Play mode: could not add the button to the session", ex);
            return state;
        }
    }

    /**
     * Injection point. The start of SoundCloud's handler of the session's custom actions.
     *
     * @return True if the action was the button's and is handled.
     */
    public static boolean onCustomAction(String action) {
        if (DISLIKE_ACTION.equals(action)) {
            Context context = Utils.getContext();
            if (context != null) handler.post(() -> DislikeAction.run(context));
            return true;
        }
        if (!ACTION.equals(action)) return false;
        handler.post(PlayModeButton::cycle);
        return true;
    }

    // endregion

    // region Android 12L and older: the notification

    /** Injection point. Replaces the build of the media notification: adds the button as its last action first. */
    public static android.app.Notification build(Object builder) throws Exception {
        addNotificationAction(builder, Utils.getContext());
        // The builder's build() is obfuscated: it is the method without parameters that returns a notification.
        for (Method method : builder.getClass().getMethods()) {
            if (method.getParameterTypes().length == 0 && method.getReturnType() == android.app.Notification.class) {
                return (android.app.Notification) method.invoke(builder);
            }
        }
        throw new IllegalStateException("The notification builder has no build method");
    }

    private static void addNotificationAction(Object builder, Context context) {
        if (builder == null || context == null) return;
        try {
            PlayMode mode = currentMode();
            if (mode == null) return;
            int icon = icon(mode);
            if (icon == 0) return;
            Intent intent = new Intent(ACTION).setClass(context, PlayModeReceiver.class).setPackage(context.getPackageName());
            PendingIntent pending = PendingIntent.getBroadcast(context, 0x5079, intent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Class<?> actionClass = Class.forName(NOTIFICATION_ACTION);
            Constructor<?> constructor = actionClass.getConstructor(int.class, CharSequence.class, PendingIntent.class);
            Object action = constructor.newInstance(icon, mode.title(), pending);
            // The builder's addAction is obfuscated (and returns nothing after shrinking): the method that takes an action.
            Method addAction = null;
            for (Method method : builder.getClass().getMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length == 1 && parameters[0] == actionClass) {
                    addAction = method;
                    break;
                }
            }
            if (addAction != null) {
                addAction.invoke(builder, action);
                int dislike = DislikeAction.isAvailable() ? icon("arsound_dislike") : 0;
                if (dislike != 0) {
                    Intent dislikeIntent = new Intent(DISLIKE_ACTION).setClass(context, PlayModeReceiver.class)
                            .setPackage(context.getPackageName());
                    PendingIntent dislikePending = PendingIntent.getBroadcast(context, 0x507A, dislikeIntent,
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    addAction.invoke(builder, constructor.newInstance(dislike, text("Не нравится", "Not for me"), dislikePending));
                }
                return;
            }
            Logger.printInfo(() -> "Play mode: the notification builder has no method to add an action");
        } catch (Throwable ex) {
            Logger.printException(() -> "Play mode: could not add the button to the notification", ex);
        }
    }

    // endregion

    /** Moves to the next mode. Runs on the main thread: SoundCloud sets play queues only there. */
    static void cycle() {
        Object manager = queueManager.get();
        if (manager == null) return;
        try {
            PlayMode current = PlayMode.of(manager);
            if (current == null) return;
            PlayMode next = current.next();
            next.applyTo(manager);
            Logger.printDebug(() -> "Play mode: " + current + " -> " + next);
            refresh();
        } catch (Throwable ex) {
            Logger.printException(() -> "Play mode: could not change the mode", ex);
        }
    }

    /** Sends the last playback state again, so the session and the notification show the new mode. */
    private static void refresh() {
        Object service = mediaService.get();
        Object state = lastState;
        if (service == null || state == null) return;
        try {
            service.getClass().getMethod("p", Class.forName(STATE)).invoke(service, state);
        } catch (Throwable ex) {
            Logger.printException(() -> "Play mode: could not refresh the notification", ex);
        }
    }

    /** The mode of the current play queue, or null if there is no queue yet. */
    private static PlayMode currentMode() throws Exception {
        Object manager = queueManager.get();
        return manager == null ? null : PlayMode.of(manager);
    }

    private static int icon(PlayMode mode) {
        return icon(mode.icon);
    }

    private static int icon(String name) {
        return Utils.getResourceIdentifier(ResourceType.DRAWABLE, name);
    }
}
