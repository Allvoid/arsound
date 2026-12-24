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
    public void swipeActiveWhenScrollingOrPending() {
        assertFalse(TrackSwipeGuard.isUserSwipeActive(0, false));
        assertTrue(TrackSwipeGuard.isUserSwipeActive(1, false));
        assertTrue(TrackSwipeGuard.isUserSwipeActive(2, false));
        assertTrue(TrackSwipeGuard.isUserSwipeActive(0, true));
        assertTrue(TrackSwipeGuard.isUserSwipeActive(1, true));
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
