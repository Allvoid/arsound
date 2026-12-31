package app.revanced.extension.soundcloud.player;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import app.revanced.extension.shared.Logger;

/**
 * Ensures {@code HeaderPlayQueueUIItem} stable IDs produced by {@code PlayQueueUIItemMapper} are unique within a
 * single play queue list.
 * <p>
 * Stock SoundCloud sets a header's stable ID to {@code System.identityHashCode(playbackContext)}. When a track from
 * another context (for example "Play Next" / {@code PlaybackContext.Explicit}) splits a run of tracks sharing the same
 * {@code PlaybackContext} object, the mapper emits two headers with the exact same stable ID, causing
 * {@code RecyclerView} to throw {@code IllegalStateException: Two different ViewHolders have the same stable ID}.
 */
@SuppressWarnings("unused")
public final class PlayQueueStableIds {
    private static volatile Method itemIdMethod;

    private PlayQueueStableIds() {
    }

    /**
     * Pure helper for tests: returns {@code baseId} if unused, otherwise derives a deterministic collision-free ID
     * by varying the upper 32 bits (which {@code (long) System.identityHashCode(...)} leaves as sign extension).
     */
    static long resolveUniqueId(Set<Long> usedIds, long baseId) {
        if (usedIds == null || !usedIds.contains(baseId)) return baseId;
        for (long salt = 1; salt <= Integer.MAX_VALUE; salt++) {
            long candidate = baseId ^ (salt << 32);
            if (!usedIds.contains(candidate)) return candidate;
        }
        return baseId;
    }

    /**
     * Injection point in {@code PlayQueueUIItemMapper.a(...)} right after computing {@code baseId} for a
     * {@code HeaderPlayQueueUIItem} and before constructing it.
     */
    public static long uniqueHeaderId(List<?> existingItems, long baseId) {
        if (existingItems == null || existingItems.isEmpty()) return baseId;
        try {
            Set<Long> used = new HashSet<>(existingItems.size());
            for (Object item : existingItems) {
                if (item == null) continue;
                Long id = readItemId(item);
                if (id != null) used.add(id);
            }
            return resolveUniqueId(used, baseId);
        } catch (Throwable ex) {
            Logger.printDebug(() -> "PlayQueueStableIds.uniqueHeaderId failed: " + ex);
            return baseId;
        }
    }

    private static Long readItemId(Object item) throws Exception {
        Method method = itemIdMethod;
        if (method == null || !method.getDeclaringClass().isInstance(item)) {
            method = item.getClass().getMethod("b");
            itemIdMethod = method;
        }
        Object result = method.invoke(item);
        return result instanceof Long ? (Long) result : null;
    }
}
