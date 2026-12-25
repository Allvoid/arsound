package app.revanced.extension.soundcloud.local;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LocalTrackLoader's metadata, without embedded artwork. Player lookups are bounded. Lists need
 * all their rows at once: evicting those would make each refresh queue the missing rows again.
 */
final class LocalTrackCache {
    private static final class Entry {
        final String key;
        final Object track;
        final File file;
        final long modified;

        Entry(String key, Object track, File file) {
            this.key = key;
            this.track = track;
            this.file = file;
            this.modified = file.lastModified();
        }

        boolean stale() {
            return !file.isFile() || file.lastModified() != modified;
        }
    }

    private final Map<String, Entry> lists = new HashMap<>();
    private final Map<String, Entry> recent;

    LocalTrackCache(int limit) {
        recent = new LinkedHashMap<String, Entry>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, LocalTrackCache.Entry> eldest) {
                return size() > limit;
            }
        };
    }

    boolean put(String key, Object track, File file, boolean forList) {
        if (file == null || !file.isFile()) return false;
        Entry entry = new Entry(key, track, file);
        synchronized (this) {
            if (forList || lists.containsKey(key)) {
                recent.remove(key);
                lists.put(key, entry);
            } else {
                recent.put(key, entry);
            }
        }
        return true;
    }

    Object get(String key, boolean forList) {
        Entry entry;
        synchronized (this) {
            entry = lists.get(key);
            if (entry == null) {
                entry = recent.get(key);
                if (entry == null) return null;
                if (forList) {
                    recent.remove(key);
                    lists.put(key, entry);
                }
            }
        }
        // Never hold the cache lock while accessing storage.
        if (!entry.stale()) return entry.track;
        remove(entry);
        return null;
    }

    synchronized boolean contains(String key) {
        return lists.containsKey(key) || recent.containsKey(key);
    }

    synchronized void clear() {
        recent.clear();
        lists.clear();
    }

    synchronized void forget(File file) {
        lists.values().removeIf(entry -> entry.file.equals(file));
        recent.values().removeIf(entry -> entry.file.equals(file));
    }

    void forgetStale() {
        List<Entry> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(lists.values());
            snapshot.addAll(recent.values());
        }
        for (Entry entry : snapshot) {
            if (entry.stale()) remove(entry);
        }
    }

    private synchronized void remove(Entry entry) {
        lists.remove(entry.key, entry);
        recent.remove(entry.key, entry);
    }
}
