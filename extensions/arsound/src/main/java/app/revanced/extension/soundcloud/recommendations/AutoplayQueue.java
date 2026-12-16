package app.revanced.extension.soundcloud.recommendations;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.shared.Getters;
import app.revanced.extension.soundcloud.shared.Rx;
import com.soundcloud.android.foundation.domain.Urn;

/**
 * SoundCloud's play queue as autoplay sees it: which tracks stay in it when recommendations are added, and the
 * recommendations that make way for new ones.
 * <p>
 * With {@code Features.AlignRecommendations} SoundCloud asks for recommendations for the last track of the user's own
 * part of the queue, and every refill first removed all recommendations from the queue, the played ones and the
 * playing one too, then added the answer. The queue manager keeps the place of the playing track as a number and does
 * not move it, so the places stayed right only while the answer was the same list each time. Arsound's duplicate
 * filter (and the server now and then) answered with another list, and the number then pointed at another track: the
 * player, the mini player and the notification showed a track that was not playing, and swiping or the end of the
 * track jumped to a wrong one. Here only the recommendations after the playing track go, so the number stays right,
 * and {@code DuplicateFilter.filterAutoplay} leaves out the tracks that are in the queue already.
 * <p>
 * The manager's methods are obfuscated letters: {@code k()} is the queue, {@code i()} the place of the playing track
 * (checked by the patch, see PlayModePatch.kt). The queue's own methods keep their names.
 */
@SuppressWarnings("unused")
public final class AutoplayQueue {
    private static final String AUTO_PLAY = "AUTO_PLAY";
    /** The start page of the tracks the wave adds to the queue; SoundCloud keeps it with the queue on the phone. */
    static final String WAVE_PAGE = "arsound:wave";
    /** How far back and ahead of the playing track the queue is read: a queue of all likes can be long. */
    private static final int WINDOW = 500;
    /** How many played tracks are tried as seeds when the related list of one runs dry. */
    static final int MAX_ALTERNATIVE_SEEDS = 4;

    private static volatile WeakReference<Object> queueManager = new WeakReference<>(null);
    /** Whether SoundCloud replaces the recommendations that wait instead of appending to them. */
    private static volatile boolean replacesRecommendations;
    /** The (queue, seed) whose alternatives all ran dry, and the queue size then: not asked again until it changes. */
    private static volatile WeakReference<Object> exhaustedQueue = new WeakReference<>(null);
    private static volatile String exhaustedSeed;
    private static volatile int exhaustedSize = -1;

    private AutoplayQueue() {
    }

    /** Injection point. End of the {@code PlayQueueManager} constructor: there is one manager in the app. */
    public static void setQueueManager(Object manager) {
        queueManager = new WeakReference<>(manager);
    }

    /**
     * Injection point. Replaces {@code PlayQueue.removeRecommendations()} in the manager's method that adds
     * recommendations: removes the recommendations after the playing track, keeps it and the ones played before it.
     */
    public static void removeUpcomingRecommendations(Object manager) {
        replacesRecommendations = true;
        try {
            Object queue = queueOf(manager);
            int position = positionOf(manager);
            List<?> entries = (List<?>) queue.getClass().getMethod("getEntries").invoke(queue);
            int removed = 0;
            // SoundCloud changes the entries under the same lock.
            synchronized (entries) {
                for (int index = entries.size() - 1; index > position; index--) {
                    Object entry = entries.get(index);
                    // The getters looked up once per class, not per entry while the queue's lock is held.
                    Object item = Getters.get(entry, "getPlayQueueItem");
                    if (isRecommendation(item)) {
                        entries.remove(index);
                        removed++;
                    }
                }
            }
            int count = removed;
            Logger.printDebug(() -> "Autoplay: " + count + " waiting recommendations make way, position " + position + " kept");
        } catch (Exception ex) {
            // Nothing removed: the new recommendations are appended, the playing track keeps its place.
            Logger.printException(() -> "Autoplay: could not remove the waiting recommendations", ex);
        }
    }

    /**
     * The urns of the tracks that stay in the queue when autoplay adds recommendations: the played ones, the playing
     * one, and the ones after it, except recommendations SoundCloud is about to replace. Empty when there is no queue.
     */
    static List<String> stayingUrns() {
        Object manager = queueManager.get();
        if (manager == null) return Collections.emptyList();
        try {
            Object queue = queueOf(manager);
            int position = positionOf(manager);
            // A copy, taken under SoundCloud's lock.
            List<?> items = (List<?>) queue.getClass().getMethod("items").invoke(queue);
            int from = Math.min(items.size(), Math.max(0, position - WINDOW));
            int to = Math.min(items.size(), Math.max(position, 0) + WINDOW);
            List<String> urns = new ArrayList<>(to - from);
            for (int index = from; index < to; index++) {
                Object item = items.get(index);
                if (index > position && replacesRecommendations && isRecommendation(item)) continue;
                Object urn = Getters.get(item, "getUrn");
                if (urn != null) urns.add(TrackUrn.normalize(urn));
            }
            return urns;
        } catch (Exception ex) {
            Logger.printException(() -> "Autoplay: could not read the play queue", ex);
            return Collections.emptyList();
        }
    }

    /** The place of the playing track in the queue, -1 if it cannot be read. */
    static int position() {
        Object manager = queueManager.get();
        if (manager == null) return -1;
        try {
            return positionOf(manager);
        } catch (Exception ex) {
            return -1;
        }
    }

    /** The normalized urn of the currently playing track, or null if it cannot be read. */
    static String playingUrn() {
        Object manager = queueManager.get();
        if (manager == null) return null;
        try {
            Object queue = queueOf(manager);
            int position = positionOf(manager);
            List<?> items = (List<?>) queue.getClass().getMethod("items").invoke(queue);
            if (position < 0 || position >= items.size()) return null;
            Object urn = Getters.get(items.get(position), "getUrn");
            return urn == null ? null : TrackUrn.normalize(urn);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * Injection point for remote tracks. If the original related list ran dry, try the nearest different played
     * SoundCloud tracks (up to {@link #MAX_ALTERNATIVE_SEEDS}) in turn, through the same asynchronous loader and
     * filters, until one answers with tracks.
     */
    public static Object retryEmptyRelated(Object operations, Object seed, String page, Object related) {
        Object manager = queueManager.get();
        if (manager == null || MyWave.isActive()) return related;
        try {
            Object queue = queueOf(manager);
            String original = TrackUrn.normalize(seed);
            // Every track of an exhausted queue asked again would only cost an empty request each.
            if (isExhausted(queue, original)) return related;
            return Rx.singleWithFallback(related, response -> {
                try {
                    if (!((List<?>) Getters.field(response, "a")).isEmpty() || MyWave.isActive()
                            || queueManager.get() != manager || queueOf(manager) != queue) return null;
                    List<Object> seeds = alternativeSeeds(queue, positionOf(manager), original);
                    if (seeds.isEmpty()) return null;
                    return retryChain(operations, page, seeds, 0, queue, original);
                } catch (Exception ex) {
                    Logger.printException(() -> "Autoplay: could not try another seed", ex);
                    return null;
                }
            });
        } catch (Exception ex) {
            Logger.printException(() -> "Autoplay: could not set up a retry", ex);
            return related;
        }
    }

    /** The seeds of the queue, nearest first, read in the same window the queue is read in elsewhere. */
    private static List<Object> alternativeSeeds(Object queue, int position, String original) throws Exception {
        List<?> items = (List<?>) Getters.get(queue, "items");
        int from = Math.max(0, position - WINDOW);
        List<Object> window = new ArrayList<>();
        for (int index = from; index <= Math.min(position, items.size() - 1); index++) {
            window.add(Getters.get(items.get(index), "getUrn"));
        }
        return alternativeSeeds(window, original, urn -> TrackDislikes.isDisliked(urn));
    }

    /**
     * Pure selection of the seeds: the SoundCloud tracks of [urns] nearest the end first, without the original seed,
     * repeats and tracks [disliked] refuses, at most {@link #MAX_ALTERNATIVE_SEEDS}.
     */
    static List<Object> alternativeSeeds(List<?> urns, String original,
                                         java.util.function.Predicate<Object> disliked) {
        List<Object> seeds = new ArrayList<>();
        for (int index = urns.size() - 1; index >= 0 && seeds.size() < MAX_ALTERNATIVE_SEEDS; index--) {
            Object urn = urns.get(index);
            String normalized = TrackUrn.normalize(urn);
            if (!normalized.startsWith(TrackUrn.TRACKS) || normalized.equals(original)
                    || contains(seeds, normalized) || disliked.test(urn)) continue;
            seeds.add(urn);
        }
        return seeds;
    }

    private static boolean contains(List<Object> urns, String normalized) {
        for (Object urn : urns) {
            if (TrackUrn.normalize(urn).equals(normalized)) return true;
        }
        return false;
    }

    /** Tries the seeds in turn: the first non-empty related answer ends the chain, an empty one passes to the next. */
    private static Object retryChain(Object operations, String page, List<Object> seeds, int index,
                                     Object queue, String original) throws Exception {
        Object urn = seeds.get(index);
        Logger.printInfo(() -> "Autoplay: no fresh tracks for " + original + ", trying " + TrackUrn.normalize(urn));
        // a(Urn, String) loads and filters the response. The retry hook is on its caller, b().
        Object loaded = operations.getClass().getMethod("a", Urn.class, String.class).invoke(operations, urn, page);
        return Rx.singleWithFallback(loaded, response -> {
            try {
                if (!((List<?>) Getters.field(response, "a")).isEmpty()) return null;
                if (index + 1 < seeds.size()) return retryChain(operations, page, seeds, index + 1, queue, original);
                rememberExhausted(queue, original);
                return null;
            } catch (Exception ex) {
                Logger.printException(() -> "Autoplay: could not try another seed", ex);
                return null;
            }
        });
    }

    /** Whether this queue (still of this size) had no answer for this seed already. */
    private static boolean isExhausted(Object queue, String original) throws Exception {
        if (exhaustedQueue.get() != queue || !original.equals(exhaustedSeed)) return false;
        return (int) queue.getClass().getMethod("size").invoke(queue) == exhaustedSize;
    }

    private static void rememberExhausted(Object queue, String original) {
        try {
            // The size too: tracks added to the same queue by hand make its old tracks worth a new try.
            exhaustedSize = (int) queue.getClass().getMethod("size").invoke(queue);
            exhaustedSeed = original;
            exhaustedQueue = new WeakReference<>(queue);
            Logger.printDebug(() -> "Autoplay: no alternative seed answered for " + original);
        } catch (Exception ignored) {
            // Only the memory is lost; the next track asks again.
        }
    }

    /** The class loader of SoundCloud's classes, once the queue manager exists; null before. */
    static ClassLoader classLoader() {
        Object manager = queueManager.get();
        return manager == null ? null : manager.getClass().getClassLoader();
    }

    /** How many items wait after the playing one; -1 if the queue cannot be read. */
    static int upcomingCount() {
        Object manager = queueManager.get();
        if (manager == null) return -1;
        try {
            Object queue = queueOf(manager);
            return (int) queue.getClass().getMethod("size").invoke(queue) - positionOf(manager) - 1;
        } catch (Exception ex) {
            Logger.printException(() -> "Autoplay: could not count the waiting items", ex);
            return -1;
        }
    }

    /**
     * Adds tracks at the end of the queue, as the menu item "Play last" does. Main thread only: SoundCloud changes
     * play queues there.
     *
     * @param urns {@code TrackUrn} objects.
     */
    static boolean playLast(String context, List<Object> urns) {
        Object manager = queueManager.get();
        if (manager == null || urns.isEmpty()) return false;
        try {
            Class<?> trackUrn = Class.forName("com.soundcloud.android.foundation.domain.TrackUrn", false,
                    manager.getClass().getClassLoader());
            Object array = java.lang.reflect.Array.newInstance(trackUrn, urns.size());
            for (int i = 0; i < urns.size(); i++) java.lang.reflect.Array.set(array, i, urns.get(i));
            manager.getClass().getMethod("o", String.class, array.getClass()).invoke(manager, context, array);
            return true;
        } catch (Exception ex) {
            Logger.printException(() -> "Autoplay: could not add tracks to the queue", ex);
            return false;
        }
    }

    /**
     * Removes upcoming queue entries (after the playing position) whose normalized URN matches {@code shouldRemove}.
     * Only entries after the playing position are touched so the playing track's index stays intact. Main thread only.
     *
     * @return How many upcoming items were removed.
     */
    static int removeUpcomingMatching(java.util.function.Predicate<String> shouldRemove) {
        Object manager = queueManager.get();
        if (manager == null || shouldRemove == null) return 0;
        try {
            Object queue = queueOf(manager);
            int position = positionOf(manager);
            List<?> entries = (List<?>) queue.getClass().getMethod("getEntries").invoke(queue);
            int removed = 0;
            synchronized (entries) {
                for (int index = entries.size() - 1; index > position; index--) {
                    Object item = Getters.get(entries.get(index), "getPlayQueueItem");
                    if (item == null) continue;
                    Object urn = Getters.get(item, "getUrn");
                    if (urn == null) continue;
                    if (shouldRemove.test(TrackUrn.normalize(urn))) {
                        entries.remove(index);
                        removed++;
                    }
                }
            }
            return removed;
        } catch (Exception ex) {
            Logger.printException(() -> "Autoplay: could not remove matching upcoming tracks", ex);
            return 0;
        }
    }

    /**
     * Takes the tracks put into the queue by hand ("Play next", "Play last", and the batches the wave adds) out of the
     * part that waits. A new queue keeps every such item that waited in the old one and puts it right after the first
     * track (SoundCloud's {@code PlayQueueFactory.reapplyAnyItemsExplicitlyAdded}), ahead of the rest of the new list.
     * Only the places after the playing one are touched, so the playing track keeps its number. Main thread only.
     *
     * @return How many items were taken out.
     */
    static int removeAdded() {
        Object manager = queueManager.get();
        if (manager == null) return 0;
        try {
            Object queue = queueOf(manager);
            int position = positionOf(manager);
            List<?> entries = (List<?>) queue.getClass().getMethod("getEntries").invoke(queue);
            int removed = 0;
            synchronized (entries) {
                for (int index = entries.size() - 1; index > position; index--) {
                    if (!isAddedByUser(Getters.get(entries.get(index), "getPlayQueueItem"))) continue;
                    entries.remove(index);
                    removed++;
                }
            }
            return removed;
        } catch (Exception ex) {
            Logger.printException(() -> "Autoplay: could not take the added tracks out of the queue", ex);
            return 0;
        }
    }

    /**
     * Injection point. Replaces the check of SoundCloud's {@code PlayQueueFactory.reapplyAnyItemsExplicitlyAdded}, which
     * carries what was added by hand into every new queue, right after the track the person tapped. The wave adds its
     * batches the same way, so the tracks left of a wave that was over came after a track of any playlist. What the person
     * added stays; the wave's tracks stay with the wave.
     *
     * @param context The {@code PlaybackContext} of an item of the old queue.
     */
    public static boolean keepsInNewQueue(Object context) {
        if (!isExplicit(context)) return false;
        try {
            return !WAVE_PAGE.equals(Getters.get(context, "getStartPage"));
        } catch (Exception ex) {
            Logger.printException(() -> "Autoplay: could not read where a queue item came from", ex);
            return true;
        }
    }

    /** A {@code PlayQueueItem} that was put into the queue by hand ("Play next", "Play last"): its context is {@code Explicit}. */
    private static boolean isAddedByUser(Object item) throws Exception {
        return isExplicit(Getters.get(item, "getPlaybackContext"));
    }

    private static boolean isExplicit(Object context) {
        return context != null && "Explicit".equals(context.getClass().getSimpleName());
    }

    private static Object queueOf(Object manager) throws Exception {
        return manager.getClass().getMethod("k").invoke(manager);
    }

    private static int positionOf(Object manager) throws Exception {
        return (int) manager.getClass().getMethod("i").invoke(manager);
    }

    /** A {@code PlayQueueItem} that autoplay added, as SoundCloud's {@code PlayQueueItemKt.isRecommendation} decides. */
    private static boolean isRecommendation(Object item) throws Exception {
        Object context = Getters.get(item, "getPlaybackContext");
        if (context == null) return false;
        Object kind = Getters.get(context, "getKind");
        return AUTO_PLAY.equals(String.valueOf(kind));
    }
}
