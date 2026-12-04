package app.revanced.extension.soundcloud.local;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which tracks a merge adds to the target playlist, in the order chosen. Pure rules, no SoundCloud and no Android:
 * a track the target has already (or an earlier playlist brought) is skipped, a track that cannot go to SoundCloud
 * is added on this phone only, and a playlist holds {@link #maxTracks} tracks on SoundCloud at most.
 * <p>
 * The plan is made in two steps: {@link #offer} for every track of every playlist taken from, and {@link #recheck}
 * once the track list of the target is read again right before it is saved.
 */
final class MergePlan {
    /** A track to add. */
    static final class Incoming {
        /** What the caller needs to add the track: SoundCloud's urn object. */
        final Object urn;
        /** The urn text of a SoundCloud track, the file entry of an imported file. */
        final String entry;
        /** True if it is an imported file (never goes to SoundCloud). */
        final boolean file;
        /** It goes to the track list of the playlist on SoundCloud; otherwise it is added on this phone only. */
        boolean server;
        /** True when a SoundCloud track on an editable target is kept on this phone due to the limit. */
        boolean overflow;
        /** Left out at the last moment: the playlist has it by now. */
        boolean skipped;

        Incoming(Object urn, String entry, boolean server, boolean file, boolean overflow) {
            this.urn = urn;
            this.entry = entry;
            this.server = server;
            this.file = file;
            this.overflow = overflow;
        }
    }

    private final boolean editable;
    private final int maxTracks;
    private final Set<String> present = new HashSet<>();
    private final List<Incoming> incoming = new ArrayList<>();
    private int serverTracks;
    private int duplicates;

    /**
     * @param alreadyThere The entries the target holds: its tracks on SoundCloud and the ones added on this phone.
     * @param serverTracks How many tracks the target has on SoundCloud.
     * @param editable     Whether the target is the user's own playlist, which SoundCloud accepts new tracks for.
     */
    MergePlan(Collection<String> alreadyThere, int serverTracks, boolean editable, int maxTracks) {
        this.present.addAll(alreadyThere);
        this.serverTracks = serverTracks;
        this.editable = editable;
        this.maxTracks = maxTracks;
    }

    /**
     * Considers one track of a playlist taken from.
     *
     * @param file True for an imported file, which cannot be on SoundCloud.
     */
    void offer(Object urn, String entry, boolean file) {
        if (present.contains(entry)) {
            duplicates++;
        } else if (file || !editable) {
            // A file cannot be on SoundCloud, nor can anything on a playlist that is not the user's.
            present.add(entry);
            incoming.add(new Incoming(urn, entry, false, file, false));
        } else if (serverTracks >= maxTracks) {
            // Past SoundCloud's limit on an editable playlist: add on this phone only.
            present.add(entry);
            incoming.add(new Incoming(urn, entry, false, false, true));
        } else {
            present.add(entry);
            incoming.add(new Incoming(urn, entry, true, false, false));
            serverTracks++;
        }
    }

    /**
     * Looks at the track list of the target as it is now, right before it is saved: a track that came to it while the
     * playlists were read must not be added twice, and any tracks that no longer fit on SoundCloud stay on this phone.
     *
     * @param latestEntries The entries of the target's tracks on SoundCloud.
     */
    void recheck(Collection<String> latestEntries) {
        Set<String> inList = new HashSet<>(latestEntries);
        int size = latestEntries.size();
        for (Incoming item : incoming) {
            if (item.file) continue;
            if (inList.contains(item.entry)) {
                item.skipped = true;
                duplicates++;
                continue;
            }
            if (!item.server) continue;
            if (size >= maxTracks) {
                item.server = false;
                item.overflow = true;
            } else {
                size++;
            }
        }
    }

    boolean isEmpty() {
        return incoming.isEmpty();
    }

    List<Incoming> incoming() {
        return incoming;
    }

    /** Tracks skipped because they were in the target already. */
    int duplicates() {
        return duplicates;
    }

    /** Tracks that did not fit on SoundCloud and are added on this phone instead. */
    int overLimit() {
        int count = 0;
        for (Incoming item : incoming) if (!item.skipped && item.overflow) count++;
        return count;
    }

    /** Imported files that stay on this phone. */
    int filesOnPhone() {
        int count = 0;
        for (Incoming item : incoming) if (!item.skipped && !item.server && item.file) count++;
        return count;
    }

    boolean hasServerTracks() {
        for (Incoming item : incoming) if (!item.skipped && item.server) return true;
        return false;
    }

    /** How many tracks are sent to SoundCloud. */
    int sentCount() {
        int sent = 0;
        for (Incoming item : incoming) if (item.server && !item.skipped) sent++;
        return sent;
    }

    /** The entries that are added on this phone only (files, non-editable targets, and >limit overflow). */
    List<String> phoneEntries() {
        List<String> entries = new ArrayList<>();
        for (Incoming item : incoming) if (!item.skipped && !item.server) entries.add(item.entry);
        return entries;
    }

    /** Whether a track added only on this phone comes before a track of SoundCloud in the order chosen. */
    boolean filesBeforeTracks() {
        boolean local = false;
        for (Incoming item : incoming) {
            if (item.skipped) continue;
            if (!item.server) local = true;
            else if (local) return true;
        }
        return false;
    }
}
