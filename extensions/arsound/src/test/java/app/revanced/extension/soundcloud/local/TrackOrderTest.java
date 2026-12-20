package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class TrackOrderTest {
    @Test
    public void mergeFilteredOrderKeepsHiddenTracksInPlace() {
        assertEquals(
                Arrays.asList("a", "d", "c", "b", "e"),
                TrackOrder.mergeFilteredOrder(
                        Arrays.asList("a", "b", "c", "d", "e"),
                        Arrays.asList("d", "b")));
    }

    @Test
    public void mergeFilteredOrderAppendsUnknownVisibleTracks() {
        assertEquals(
                Arrays.asList("a", "c", "b", "x"),
                TrackOrder.mergeFilteredOrder(
                        Arrays.asList("a", "b", "c"),
                        Arrays.asList("c", "b", "x")));
    }

    @Test
    public void mergeFilteredOrderHandlesEmptyInputs() {
        assertEquals(Arrays.asList("a", "b"), TrackOrder.mergeFilteredOrder(Arrays.asList("a", "b"), Collections.emptyList()));
        assertEquals(Arrays.asList("x", "y"), TrackOrder.mergeFilteredOrder(Collections.emptyList(), Arrays.asList("x", "y")));
    }
}
