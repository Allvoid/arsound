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

    private static volatile Field presenterScrollListenerField;
    private static volatile Field presenterHandlerField;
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
    }

    /** Pure helper for tests: whether a pager with this scroll state and pending handler should not be snapped back. */
    static boolean isUserSwipeActive(int scrollState, boolean hasPendingChange) {
        return scrollState != 0 || hasPendingChange;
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
     */
    public static boolean shouldSkipPagerSync(Object presenter) {
        try {
            return isSwipeActive(presenter);
        } catch (Throwable ex) {
            Logger.printDebug(() -> "TrackSwipeGuard.shouldSkipPagerSync failed: " + ex);
            return false;
        }
    }

    /**
     * Injection point in {@code TrackPlayerPresenter.b()} ({@code SetFullQueue}), just before updating
     * {@code TrackPlayerPagerPresenter.t} and {@code .p}: preserves the user's swiped track if it is still in the
     * updated queue instead of snapping back to the previously playing track.
     */
    public static int targetIndexForQueueUpdate(Object presenter, Object pagerPresenter, List<?> newItems,
                                                int defaultIndex) {
        try {
            if (!isSwipeActive(presenter)) return defaultIndex;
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
            if (scrollStateOf(listener) != 0) {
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

    private static boolean isSwipeActive(Object presenter) throws Exception {
        if (presenter == null) return false;
        int state = scrollStateOf(scrollListener(presenter));
        Handler handler = presenterHandler(presenter);
        return isUserSwipeActive(state, handler != null && handler.hasMessages(0));
    }

    private static int scrollStateOf(Object scrollListener) {
        if (scrollListener == null) return 0;
        Integer state = scrollStates.get(scrollListener);
        return state == null ? 0 : state;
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
