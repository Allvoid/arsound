package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class TrackSwipeGuardTest {

    @Test
    public void swipeActiveWhenResumedAndUserScrollingOrPending() {
        assertFalse(TrackSwipeGuard.isUserSwipeActive(true, 0, false, false));
        assertTrue(TrackSwipeGuard.isUserSwipeActive(true, 1, false, false));
        assertTrue(TrackSwipeGuard.isUserSwipeActive(true, 2, false, false));
        assertTrue(TrackSwipeGuard.isUserSwipeActive(true, 0, false, true));
        assertTrue(TrackSwipeGuard.isUserSwipeActive(true, 1, false, true));
    }

    @Test
    public void programmaticSyncSettleAndPausedPlayerNeverBlockPagerSync() {
        // Auto-advance / Bluetooth skip settling while resumed must not block subsequent syncs.
        assertFalse(TrackSwipeGuard.isUserSwipeActive(true, 2, true, false));
        // A user drag always overrides programmatic settling.
        assertTrue(TrackSwipeGuard.isUserSwipeActive(true, 1, true, false));
        // While minimized (paused), the user cannot swipe; pager must track background track advances.
        assertFalse(TrackSwipeGuard.isUserSwipeActive(false, 2, false, false));
        assertFalse(TrackSwipeGuard.isUserSwipeActive(false, 2, true, true));
        assertFalse(TrackSwipeGuard.isUserSwipeActive(false, 1, false, true));
    }

    @Test
    public void programmaticSyncDisablesSmoothScrollWhilePaused() {
        assertTrue(TrackSwipeGuard.shouldSmoothScrollSync(true, true));
        assertFalse(TrackSwipeGuard.shouldSmoothScrollSync(true, false));
        assertFalse(TrackSwipeGuard.shouldSmoothScrollSync(false, true));
        assertFalse(TrackSwipeGuard.shouldSmoothScrollSync(false, false));
    }

    @Test
    public void onScrollStateChangedTracksProgrammaticSettleUntilIdleOrDrag() {
        Object listener = new Object();
        assertTrue(TrackSwipeGuard.prepareProgrammaticSync(true));
        TrackSwipeGuard.onScrollStateChanged(listener, 2);
        TrackSwipeGuard.finishProgrammaticSync();

        assertFalse(TrackSwipeGuard.isBlockingScrollState(2, true));
        // User grabs the pager mid-settle -> drag blocks.
        TrackSwipeGuard.onScrollStateChanged(listener, 1);
        assertTrue(TrackSwipeGuard.isBlockingScrollState(1, false));
        // Non-programmatic settle (user fling or SkipListener button) blocks.
        TrackSwipeGuard.onScrollStateChanged(listener, 2);
        assertTrue(TrackSwipeGuard.isBlockingScrollState(2, false));
        TrackSwipeGuard.onScrollStateChanged(listener, 0);
        assertFalse(TrackSwipeGuard.isBlockingScrollState(0, false));
    }

    @Test
    public void keepsViewedItemDuringAutoplayAppend() {
        Object a = new Object();
        Object b = new Object();
        Object c = new Object();
        Object d = new Object();
        List<Object> oldItems = Arrays.asList(a, b, c);
        List<Object> newItems = Arrays.asList(a, b, c, d);

        // Currently playing is index 0 (a), user swiped to index 2 (c), autoplay appended d.
        assertEquals(2, TrackSwipeGuard.resolveQueueUpdateIndex(true, oldItems, 2, newItems, 0));
    }

    @Test
    public void tracksViewedItemWhenEarlierItemsAreRemoved() {
        Object a = new Object();
        Object b = new Object();
        Object c = new Object();
        List<Object> oldItems = Arrays.asList(a, b, c);
        List<Object> newItems = Arrays.asList(b, c);

        // User swiped to c (index 2 -> now index 1).
        assertEquals(1, TrackSwipeGuard.resolveQueueUpdateIndex(true, oldItems, 2, newItems, 0));
    }

    @Test
    public void fallsBackToDefaultWhenQueueReplacedOrNotSwiping() {
        Object a = new Object();
        Object b = new Object();
        Object x = new Object();
        List<Object> oldItems = Arrays.asList(a, b);
        List<Object> replaced = Collections.singletonList(x);

        assertEquals(0, TrackSwipeGuard.resolveQueueUpdateIndex(true, oldItems, 1, replaced, 0));
        assertEquals(0, TrackSwipeGuard.resolveQueueUpdateIndex(false, oldItems, 1, oldItems, 0));
    }
}
