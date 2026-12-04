package app.revanced.extension.soundcloud.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

public class WifiWaitTest {
    private static final long NOW = 1_000_000;

    @Test
    public void unmeteredNetworkNeverWaitsForWifi() {
        assertFalse(WifiWait.waits(false, false, NOW, 0, 0));
        assertFalse(WifiWait.waits(false, false, NOW, NOW - 60_000, NOW - 60_000));
    }

    @Test
    public void workingDownloaderDoesNotWait() {
        // A queue downloading over mobile data on purpose: the tracks behind the running one wait for their turn.
        assertFalse(WifiWait.waits(true, true, NOW, 0, 0));
    }

    @Test
    public void idleDownloaderOnMobileDataWaits() {
        assertTrue(WifiWait.waits(true, false, NOW, 0, 0));
        assertTrue(WifiWait.waits(true, false, NOW, NOW - WifiWait.IDLE_MS - 1, NOW - 60_000));
    }

    @Test
    public void shortGapBetweenTwoTracksIsNotAWait() {
        // The last track finished a second ago and the next has not started yet.
        assertFalse(WifiWait.waits(true, false, NOW, NOW - 1_000, NOW - 120_000));
    }

    @Test
    public void freshRequestIsGivenTimeToStart() {
        assertFalse(WifiWait.waits(true, false, NOW, NOW - 120_000, NOW - 2_000));
    }

    @Test
    public void waitBeginsAfterTheIdleTime() {
        assertFalse(WifiWait.waits(true, false, NOW, NOW - WifiWait.IDLE_MS + 1, 0));
        assertTrue(WifiWait.waits(true, false, NOW, NOW - WifiWait.IDLE_MS, 0));
    }

    @Test
    public void laterOfWorkAndRequestCounts() {
        assertFalse(WifiWait.waits(true, false, NOW, NOW - 30_000, NOW - 5_000));
        assertFalse(WifiWait.waits(true, false, NOW, NOW - 5_000, NOW - 30_000));
        assertTrue(WifiWait.waits(true, false, NOW, NOW - 30_000, NOW - 20_000));
    }

    @Test
    public void carriedOverRequestsFromPreviousRunNeverNotify() {
        Set<String> requestedThisRun = Collections.emptySet();
        Set<String> alreadyTold = Collections.emptySet();
        assertTrue(WifiWait.tracksToNotify(Arrays.asList("1", "2"), requestedThisRun, alreadyTold, true, true).isEmpty());
    }

    @Test
    public void notifyRequiresWaitingForWifiAndForeground() {
        Set<String> requestedThisRun = new HashSet<>(Arrays.asList("1", "2"));
        Set<String> alreadyTold = Collections.emptySet();
        assertTrue(WifiWait.tracksToNotify(Arrays.asList("1", "2"), requestedThisRun, alreadyTold, false, true).isEmpty());
        assertTrue(WifiWait.tracksToNotify(Arrays.asList("1", "2"), requestedThisRun, alreadyTold, true, false).isEmpty());
    }

    @Test
    public void batchRequestedThisRunNotifiesOncePerTrack() {
        Set<String> requestedThisRun = new HashSet<>(Arrays.asList("1", "2"));
        Set<String> alreadyTold = new HashSet<>();
        assertEquals(Arrays.asList("1", "2"),
                WifiWait.tracksToNotify(Arrays.asList("1", "2", "1", "3"), requestedThisRun, alreadyTold, true, true));
        alreadyTold.addAll(Arrays.asList("1", "2"));
        assertTrue(WifiWait.tracksToNotify(Arrays.asList("1", "2"), requestedThisRun, alreadyTold, true, true).isEmpty());
    }
}
