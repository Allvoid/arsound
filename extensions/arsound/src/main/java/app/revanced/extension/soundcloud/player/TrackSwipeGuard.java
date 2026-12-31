package app.revanced.extension.soundcloud.player;

import android.os.Handler;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.shared.Reflect;

/**
 * Keeps rapid swipes in the full-screen track pager from snapping back to the previous track (#217).
 * <p>
 * SoundCloud's {@code TrackPlayerPresenter} has two races during fast swiping:
 * <ol>
 *     <li>{@code PlayQueueEvent} (for example autoplay refill after {@code DuplicateFilter}) calls
 *     {@code TrackPlayerPresenter.b()} ({@code SetFullQueue}), which snaps the {@code ViewPager} back to
 *     {@code PlayQueueManager.g()} even while the user is actively dragging/settling or while
 *     {@code ChangeTracksHandler} still has the new swipe queued.</li>
 *     <li>Late {@code CurrentPlayQueueItemEvent}s from an earlier swipe call {@code TrackPlayerPresenter.d()},
 *     which likewise snaps the {@code ViewPager} back to the older track while the user is already swiping further.</li>
 *     <li>{@code ChangeTracksHandler.handleMessage()} fires even if the user has started dragging again,
 *     committing the intermediate track mid-drag.</li>
 * </ol>
 */
@SuppressWarnings("unused")
public final class TrackSwipeGuard {
    /** Re-check delay when {@code ChangeTracksHandler} wakes up while the user is still dragging/settling. */
    static final long SCROLL_DEFER_MS = 50L;

    /** Scroll state per {@code PlayerPagerScrollListener}: 0 = IDLE, 1 = DRAGGING, 2 = SETTLING. */
    private static final Map<Object, Integer> scrollStates = Collections.synchronizedMap(new WeakHashMap<>());
    /** Whether the current {@code SETTLING (2)} state for a listener came from {@code TrackPlayerPresenter.d()}. */
    private static final Map<Object, Boolean> programmaticSettles = Collections.synchronizedMap(new WeakHashMap<>());

    /** Main-thread state carried across {@code TrackPlayerPresenter.d()} into {@code ViewPager.y()}. */
    private static boolean syncResumed = true;
    private static boolean inProgrammaticSync;

    private static volatile Field presenterScrollListenerField;
    private static volatile Field presenterHandlerField;
    private static volatile Field presenterResumedField;
    private static volatile Field handlerPresenterField;
    private static volatile Field pagerListField;
    private static volatile Field pagerViewField;
    private static volatile Method getCurrentItemMethod;

    private TrackSwipeGuard() {
    }

    /** Injection point in {@code PlayerPagerScrollListener.b(int)} ({@code onPageScrollStateChanged}). */
    public static void onScrollStateChanged(Object scrollListener, int state) {
        if (scrollListener == null) return;
        scrollStates.put(scrollListener, state);
        if (state == 2) {
            programmaticSettles.put(scrollListener, inProgrammaticSync);
        } else {
            programmaticSettles.remove(scrollListener);
        }
    }

    /**
     * Pure helper for tests: whether a pager scroll state represents an active user swipe/skip rather than
     * a programmatic background/auto-advance sync.
     */
    static boolean isBlockingScrollState(int scrollState, boolean programmaticSettle) {
        return scrollState == 1 || (scrollState == 2 && !programmaticSettle);
    }

    /** Pure helper for tests: whether a pager should not be snapped back to an older track. */
    static boolean isUserSwipeActive(boolean resumed, int scrollState, boolean programmaticSettle,
                                     boolean hasPendingChange) {
        if (!resumed) return false;
        return isBlockingScrollState(scrollState, programmaticSettle) || hasPendingChange;
    }

    /** Pure helper for tests: programmatic sync only smooth-scrolls while the player screen is resumed. */
    static boolean shouldSmoothScrollSync(boolean resumed, boolean requestedSmoothScroll) {
        return resumed && requestedSmoothScroll;
    }

    /**
     * Pure helper for tests: resolves the target pager index during {@code SetFullQueue}.
     * When a user swipe is active, keeps the user's currently viewed queue item (by reference identity, matching
     * {@code PlayQueueItemKt.indexOfUnique}) if it is still present in the updated queue; otherwise falls back to
     * {@code defaultIndex} (e.g. when a brand-new playlist replaced the queue).
     */
    static int resolveQueueUpdateIndex(boolean swipeActive, List<?> oldItems, int currentPagerIndex,
                                       List<?> newItems, int defaultIndex) {
        if (!swipeActive || oldItems == null || newItems == null) return defaultIndex;
        if (currentPagerIndex < 0 || currentPagerIndex >= oldItems.size()) return defaultIndex;
        Object viewed = oldItems.get(currentPagerIndex);
        if (viewed == null) return defaultIndex;
        for (int i = 0; i < newItems.size(); i++) {
            if (newItems.get(i) == viewed) return i;
        }
        return defaultIndex;
    }

    /**
     * Injection point at the start of {@code TrackPlayerPresenter.d()}: skips syncing the pager to an older
     * {@code CurrentPlayQueueItemEvent} while the user is actively swiping or a swipe is waiting to commit.
     * While the player screen is paused (minimized), never blocks sync so the pager tracks background advances
     * instead of staying frozen on an earlier track and rewinding playback on resume.
     */
    public static boolean shouldSkipPagerSync(Object presenter, boolean resumed) {
        inProgrammaticSync = false;
        syncResumed = resumed;
        try {
            if (!resumed) {
                Handler handler = presenter == null ? null : presenterHandler(presenter);
                if (handler != null) handler.removeMessages(0);
                return false;
            }
            return isSwipeActive(presenter, true);
        } catch (Throwable ex) {
            Logger.printDebug(() -> "TrackSwipeGuard.shouldSkipPagerSync failed: " + ex);
            return false;
        }
    }

    /**
     * Injection point immediately before {@code ViewPager.y(target, 0, smoothScroll, false)} inside
     * {@code TrackPlayerPresenter.d()}: disables smooth scrolling while paused (preventing a frozen
     * {@code SCROLL_STATE_SETTLING} scroller that would fire on resume and rewind playback) and marks any
     * foreground sync smooth scroll as programmatic.
     */
    public static boolean prepareProgrammaticSync(boolean requestedSmoothScroll) {
        inProgrammaticSync = true;
        return shouldSmoothScrollSync(syncResumed, requestedSmoothScroll);
    }

    /** Injection point immediately after {@code ViewPager.y(...)} inside {@code TrackPlayerPresenter.d()}. */
    public static void finishProgrammaticSync() {
        inProgrammaticSync = false;
    }

    /**
     * Injection point in {@code TrackPlayerPresenter.b()} ({@code SetFullQueue}), just before updating
     * {@code TrackPlayerPagerPresenter.t} and {@code .p}: preserves the user's swiped track if it is still in the
     * updated queue instead of snapping back to the previously playing track.
     */
    public static int targetIndexForQueueUpdate(Object presenter, Object pagerPresenter, List<?> newItems,
                                                int defaultIndex) {
        try {
            if (!isSwipeActive(presenter, isResumed(presenter))) return defaultIndex;
            List<?> oldItems = pagerItems(pagerPresenter);
            int currentPagerIndex = currentPagerItem(pagerPresenter);
            int resolved = resolveQueueUpdateIndex(true, oldItems, currentPagerIndex, newItems, defaultIndex);
            if (resolved == defaultIndex && oldItems != null && currentPagerIndex >= 0
                    && currentPagerIndex < oldItems.size() && newItems != null) {
                // Queue was replaced (viewed item is gone): cancel any stale pending swipe commit.
                Handler handler = presenterHandler(presenter);
                if (handler != null) handler.removeMessages(0);
            }
            return resolved;
        } catch (Throwable ex) {
            Logger.printDebug(() -> "TrackSwipeGuard.targetIndexForQueueUpdate failed: " + ex);
            return defaultIndex;
        }
    }

    /**
     * Injection point at the start of {@code TrackPlayerPresenter$ChangeTracksHandler.handleMessage(Message)}:
     * if the user has already started dragging again when the debounce timer expires, postpone committing until the
     * pager settles instead of committing an intermediate track mid-drag.
     */
    public static boolean deferIfScrolling(Handler changeTracksHandler) {
        if (changeTracksHandler == null) return false;
        try {
            Object presenter = handlerPresenter(changeTracksHandler);
            if (presenter == null) return false;
            Object listener = scrollListener(presenter);
            if (isBlockingScrollState(scrollStateOf(listener), isProgrammaticSettle(listener))) {
                changeTracksHandler.removeMessages(0);
                changeTracksHandler.sendEmptyMessageDelayed(0, SCROLL_DEFER_MS);
                return true;
            }
            return false;
        } catch (Throwable ex) {
            Logger.printDebug(() -> "TrackSwipeGuard.deferIfScrolling failed: " + ex);
            return false;
        }
    }

    private static boolean isSwipeActive(Object presenter, boolean resumed) throws Exception {
        if (presenter == null || !resumed) return false;
        Object listener = scrollListener(presenter);
        int state = scrollStateOf(listener);
        Handler handler = presenterHandler(presenter);
        return isUserSwipeActive(true, state, isProgrammaticSettle(listener),
                handler != null && handler.hasMessages(0));
    }

    private static int scrollStateOf(Object scrollListener) {
        if (scrollListener == null) return 0;
        Integer state = scrollStates.get(scrollListener);
        return state == null ? 0 : state;
    }

    private static boolean isProgrammaticSettle(Object scrollListener) {
        if (scrollListener == null) return false;
        return Boolean.TRUE.equals(programmaticSettles.get(scrollListener));
    }

    private static boolean isResumed(Object presenter) throws Exception {
        if (presenter == null) return true;
        Field field = presenterResumedField;
        if (field == null || field.getDeclaringClass() != presenter.getClass()) {
            field = Reflect.field(presenter.getClass(),
                    candidate -> candidate.getType() == boolean.class && "r".equals(candidate.getName()));
            presenterResumedField = field;
        }
        return field == null || field.getBoolean(presenter);
    }

    private static Object scrollListener(Object presenter) throws Exception {
        Field field = presenterScrollListenerField;
        if (field == null || field.getDeclaringClass() != presenter.getClass()) {
            field = Reflect.field(presenter.getClass(),
                    candidate -> candidate.getType().getName().endsWith(".PlayerPagerScrollListener"));
            presenterScrollListenerField = field;
        }
        return field == null ? null : field.get(presenter);
    }

    private static Handler presenterHandler(Object presenter) throws Exception {
        Field field = presenterHandlerField;
        if (field == null || field.getDeclaringClass() != presenter.getClass()) {
            field = Reflect.field(presenter.getClass(),
                    candidate -> Handler.class.isAssignableFrom(candidate.getType()));
            presenterHandlerField = field;
        }
        return field == null ? null : (Handler) field.get(presenter);
    }

    private static Object handlerPresenter(Handler handler) throws Exception {
        Field field = handlerPresenterField;
        if (field == null || field.getDeclaringClass() != handler.getClass()) {
            field = Reflect.field(handler.getClass(),
                    candidate -> candidate.getType().getName().endsWith(".TrackPlayerPresenter"));
            handlerPresenterField = field;
        }
        return field == null ? null : field.get(handler);
    }

    private static List<?> pagerItems(Object pagerPresenter) throws Exception {
        if (pagerPresenter == null) return null;
        Field field = pagerListField;
        if (field == null || field.getDeclaringClass() != pagerPresenter.getClass()) {
            field = Reflect.field(pagerPresenter.getClass(),
                    candidate -> candidate.getType() == List.class);
            pagerListField = field;
        }
        return field == null ? null : (List<?>) field.get(pagerPresenter);
    }

    private static int currentPagerItem(Object pagerPresenter) throws Exception {
        if (pagerPresenter == null) return -1;
        Field field = pagerViewField;
        if (field == null || field.getDeclaringClass() != pagerPresenter.getClass()) {
            field = Reflect.field(pagerPresenter.getClass(),
                    candidate -> candidate.getType().getName().endsWith(".PlayerTrackPager"));
            pagerViewField = field;
        }
        Object pager = field == null ? null : field.get(pagerPresenter);
        if (pager == null) return -1;
        Method method = getCurrentItemMethod;
        if (method == null || !method.getDeclaringClass().isInstance(pager)) {
            method = pager.getClass().getMethod("getCurrentItem");
            getCurrentItemMethod = method;
        }
        Object value = method.invoke(pager);
        return value instanceof Integer ? (Integer) value : -1;
    }
}
