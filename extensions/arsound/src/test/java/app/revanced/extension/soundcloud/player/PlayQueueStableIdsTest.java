package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public class PlayQueueStableIdsTest {

    @Test
    public void returnsBaseIdWhenNotYetUsed() {
        Set<Long> used = new HashSet<>(Arrays.asList(10L, 20L, 30L));
        assertEquals(42L, PlayQueueStableIds.resolveUniqueId(used, 42L));
        assertEquals(42L, PlayQueueStableIds.resolveUniqueId(Collections.emptySet(), 42L));
    }

    @Test
    public void disambiguatesRepeatedContextHeadersDeterministically() {
        long base = 123456789L;
        Set<Long> used = new HashSet<>();

        long first = PlayQueueStableIds.resolveUniqueId(used, base);
        used.add(first);
        long second = PlayQueueStableIds.resolveUniqueId(used, base);
        used.add(second);
        long third = PlayQueueStableIds.resolveUniqueId(used, base);
        used.add(third);

        assertEquals(base, first);
        assertNotEquals(first, second);
        assertNotEquals(first, third);
        assertNotEquals(second, third);

        // Recomputing the same queue produces the exact same stable IDs for RecyclerView diffing.
        Set<Long> rebuilt = new HashSet<>();
        long rebuiltFirst = PlayQueueStableIds.resolveUniqueId(rebuilt, base);
        rebuilt.add(rebuiltFirst);
        long rebuiltSecond = PlayQueueStableIds.resolveUniqueId(rebuilt, base);
        rebuilt.add(rebuiltSecond);
        long rebuiltThird = PlayQueueStableIds.resolveUniqueId(rebuilt, base);

        assertEquals(first, rebuiltFirst);
        assertEquals(second, rebuiltSecond);
        assertEquals(third, rebuiltThird);
    }

    @Test
    public void handlesNegativeIdentityHashCodesWithoutCollision() {
        long negativeBase = -987654321L;
        Set<Long> used = new HashSet<>(Collections.singletonList(negativeBase));
        long second = PlayQueueStableIds.resolveUniqueId(used, negativeBase);
        assertNotEquals(negativeBase, second);
    }
}
