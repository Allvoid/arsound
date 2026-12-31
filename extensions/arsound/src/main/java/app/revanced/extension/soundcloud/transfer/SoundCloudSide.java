package app.revanced.extension.soundcloud.transfer;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.download.ClientProfiles;
import app.revanced.extension.soundcloud.local.DailyLikeQueue;
import app.revanced.extension.soundcloud.local.SavedPlaylist;
import app.revanced.extension.soundcloud.local.SoundCloudLikes;
import app.revanced.extension.soundcloud.local.SongChoice;
import app.revanced.extension.soundcloud.shared.Rx;

/** What a transfer does on SoundCloud: finding each track and making the playlists. Blocks: off the main thread. */
public final class SoundCloudSide {
    /** SoundCloud keeps at most this many tracks in a playlist. */
    static final int PLAYLIST_LIMIT = 500;
    /** A title-only search is tried for titles at least this long: a short one finds too many other songs. */
    private static final int TITLE_ONLY_MIN = 5;
    private static final long[] RETRY_WAITS_MS = {2_000, 5_000};
    /** Likes go one at a time, and each is a request of its own: a pause, so a long list does not flood the server. */
    private static final long LIKE_PAUSE_MS = 1_000;
    /**
     * A transfer gives at most this many likes. SoundCloud limits the likes of an account per day and blocks the
     * account from liking for a while (longer each time it happens) when it is passed: a transfer of 633 tracks that
     * liked them all in three minutes was taken for 108 by the server, and the likes the user gave by hand afterwards
     * were taken back at the next sync. The accounts seen so far were taken for about 100 in one go, so this is under
     * that. What is not liked stays in the playlist.
     */
    static final int LIKE_LIMIT = 50;
    /** A longer pause after a like that failed, which is mostly the server asking to slow down. */
    private static final long LIKE_FAILURE_PAUSE_MS = 3_000;
    /** This many failed likes in a row stop the likes: the server does not take them now. */
    private static final int LIKE_FAILURES = 8;
    /** The server is asked this many times how many likes it has, this long apart, after the likes. */
    private static final int VERIFY_ATTEMPTS = 4;
    private static final long VERIFY_PAUSE_MS = 15_000;

    private SoundCloudSide() {
    }

    /** SoundCloud's playlists or likes could not be used: the app has not set up that service yet. */
    public static final class NotReadyException extends IOException {
        NotReadyException() {
            super("The SoundCloud service is not set up yet");
        }
    }

    /** Result of a lookup: either an exact match, or the top search candidate when no exact match passed. */
    static final class LookupOutcome {
        final ClientProfiles.FoundTrack exact;
        final ClientProfiles.FoundTrack candidate;

        LookupOutcome(ClientProfiles.FoundTrack exact, ClientProfiles.FoundTrack candidate) {
            this.exact = exact;
            this.candidate = candidate;
        }
    }

    /** The SoundCloud upload of the track, or null if there is none. */
    static ClientProfiles.FoundTrack find(SourceTrack track) throws Exception {
        return findWithCandidate(track).exact;
    }

    /**
     * Looks up the track on SoundCloud and, when no strict match is accepted, also keeps the very first search
     * result as a candidate for manual comparison — without making any extra network requests.
     */
    static LookupOutcome findWithCandidate(SourceTrack track) throws Exception {
        List<ClientProfiles.FoundTrack> firstResults = search(track.query());
        ClientProfiles.FoundTrack pick = SongChoice.pick(firstResults, track.artists, track.wantedTitle(),
                track.durationMs);
        if (pick != null) return new LookupOutcome(pick, null);
        ClientProfiles.FoundTrack firstCandidate = MissingCandidate.pickFirstCandidate(firstResults);
        if (track.durationMs <= 0 || track.artists.isEmpty()
                || track.title.replaceAll("[^\\p{L}\\p{N}]", "").length() < TITLE_ONLY_MIN) {
            return new LookupOutcome(null, firstCandidate);
        }
        // The uploader may write the artist another way ("Земфира" and "Zemfira"): the title alone, held to the length.
        List<ClientProfiles.FoundTrack> secondResults = search(track.title);
        ClientProfiles.FoundTrack secondPick = SongChoice.pick(secondResults, track.artists, track.wantedTitle(),
                track.durationMs);
        if (secondPick != null) return new LookupOutcome(secondPick, null);
        ClientProfiles.FoundTrack candidate = firstCandidate != null
                ? firstCandidate : MissingCandidate.pickFirstCandidate(secondResults);
        return new LookupOutcome(null, candidate);
    }

    /** Maximum number of full search results probed for actual playability per query before giving up. */
    private static final int PLAYABLE_PROBE_LIMIT = 8;

    /**
     * Searches SoundCloud on demand for a single unmatched track and returns the first genuinely playable full track
     * (skipping Go+ {@code SNIP}, {@code BLOCK}, DRM-only, geo-blocked, or otherwise unplayable results).
     * Throws on network/interrupted errors so the caller can distinguish a failed lookup from 0 playable results.
     */
    public static ClientProfiles.FoundTrack searchTopCandidate(String query, String titleFallback) throws Exception {
        Set<String> triedIds = new java.util.HashSet<>();
        if (query != null && !query.trim().isEmpty()) {
            List<ClientProfiles.FoundTrack> results = search(query.trim());
            ClientProfiles.FoundTrack hit = pickFirstVerifiedPlayable(results, triedIds);
            if (hit != null) return hit;
        }
        if (titleFallback != null && !titleFallback.trim().isEmpty()
                && !titleFallback.trim().equalsIgnoreCase(query == null ? "" : query.trim())) {
            List<ClientProfiles.FoundTrack> results = search(titleFallback.trim());
            return pickFirstVerifiedPlayable(results, triedIds);
        }
        return null;
    }

    /**
     * Verifies that an existing candidate is full (not Go+ preview) and actually resolves to a playable stream;
     * if it is Go+, blocked, or fails stream resolution, automatically searches SoundCloud and skips to the first
     * playable full track.
     */
    public static ClientProfiles.FoundTrack verifyOrFindPlayable(MissingCandidate current) throws Exception {
        if (current == null) return null;
        if (current.hasCandidate() && !current.previewOnly) {
            if (ClientProfiles.resolveFullPlayableUrl(current.trackId) != null) {
                return new ClientProfiles.FoundTrack(current.trackId, current.title, current.artist, "ALLOW",
                        current.durationMs);
            }
            Logger.printInfo(() -> "Transfer review: skipping unplayable candidate " + current.trackId
                    + " for " + current.sourceLabel);
        }
        return searchTopCandidate(current.query, current.titleFallback);
    }

    private static ClientProfiles.FoundTrack pickFirstVerifiedPlayable(
            List<ClientProfiles.FoundTrack> results, Set<String> triedIds) throws InterruptedException {
        int probed = 0;
        for (ClientProfiles.FoundTrack track : MissingCandidate.fullCandidates(results)) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (!triedIds.add(track.id)) continue;
            if (probed++ >= PLAYABLE_PROBE_LIMIT) break;
            if (ClientProfiles.resolveFullPlayableUrl(track.id) != null) {
                return track;
            }
            Logger.printInfo(() -> "Transfer review: skipping unplayable/blocked search result " + track.id);
        }
        return null;
    }

    /**
     * Appends user-confirmed tracks to the transfer's SoundCloud playlist (or creates a continuation playlist when
     * full or when no playlist exists yet). Returns the updated list of playlist URNs.
     */
    static List<String> addTracksToPlaylists(String title, List<String> existingPlaylists, List<String> newTrackUrns)
            throws Exception {
        Object operations = SavedPlaylist.playlistOperations();
        if (operations == null) throw new NotReadyException();
        ClassLoader loader = operations.getClass().getClassLoader();
        Class<?> urnClass = Class.forName("com.soundcloud.android.foundation.domain.Urn", false, loader);
        java.lang.reflect.Method forTrack = urnClass.getMethod("forTrack", String.class);
        java.lang.reflect.Method forPlaylist = urnClass.getMethod("forPlaylist", String.class);

        List<String> playlists = new ArrayList<>();
        if (existingPlaylists != null) playlists.addAll(existingPlaylists);
        List<String> remaining = new ArrayList<>(new java.util.LinkedHashSet<>(newTrackUrns));
        if (remaining.isEmpty()) return playlists;

        // First try appending to the last playlist created by this transfer if it has room below the 500-track cap.
        if (!playlists.isEmpty()) {
            String targetUrnText = playlists.get(playlists.size() - 1);
            try {
                String playlistId = targetUrnText.substring(targetUrnText.lastIndexOf(':') + 1);
                Object targetUrn = forPlaylist.invoke(null, playlistId);
                Object trackUrnsSingle = operations.getClass().getMethod("playlistTrackUrns", urnClass)
                        .invoke(operations, targetUrn);
                Object stored = Rx.blockingFirst(trackUrnsSingle, 20, TimeUnit.SECONDS);
                if (stored instanceof List) {
                    List<?> current = (List<?>) stored;
                    Set<String> already = new java.util.HashSet<>();
                    for (Object item : current) already.add(String.valueOf(item));
                    List<String> toAdd = new ArrayList<>();
                    for (String urn : remaining) {
                        if (!already.contains(urn)) toAdd.add(urn);
                    }
                    if (toAdd.isEmpty()) return playlists;
                    int room = PLAYLIST_LIMIT - current.size();
                    if (room > 0) {
                        int take = Math.min(room, toAdd.size());
                        Set<Object> merged = new java.util.LinkedHashSet<>(current);
                        for (int i = 0; i < take; i++) {
                            String urn = toAdd.get(i);
                            merged.add(forTrack.invoke(null, urn.substring(urn.lastIndexOf(':') + 1)));
                        }
                        Object completable = operations.getClass()
                                .getMethod("editPlaylistTracks", urnClass, Set.class)
                                .invoke(operations, targetUrn, merged);
                        Throwable failure = Rx.awaitCompletable(completable, 30, TimeUnit.SECONDS);
                        if (failure != null) throw new IOException("Could not update playlist: " + failure, failure);
                        try {
                            operations.getClass().getMethod("syncPlaylist", urnClass).invoke(operations, targetUrn);
                        } catch (Exception ex) {
                            Logger.printInfo(() -> "Transfer: could not trigger sync for " + targetUrnText + ": " + ex);
                        }
                        try {
                            operations.getClass().getMethod("notifyPlaylistsUpdated", Set.class, Set.class)
                                    .invoke(operations, java.util.Collections.singleton(targetUrn),
                                            java.util.Collections.emptySet());
                        } catch (Exception ignored) {
                        }
                        Logger.printInfo(() -> "Transfer: added " + take + " confirmed tracks to " + targetUrnText);
                        remaining = new ArrayList<>(toAdd.subList(take, toAdd.size()));
                    } else {
                        remaining = toAdd;
                    }
                }
            } catch (InterruptedException ex) {
                throw ex;
            } catch (Exception ex) {
                Logger.printException(() -> "Transfer: could not append to " + targetUrnText + ", creating a new playlist", ex);
            }
        }

        // Any overflow (or if no existing playlist could be updated) goes into a new private playlist part.
        while (!remaining.isEmpty()) {
            int take = Math.min(PLAYLIST_LIMIT, remaining.size());
            List<String> chunk = remaining.subList(0, take);
            int partNumber = playlists.size() + 1;
            String name = partNumber == 1 ? title : title + " (" + partNumber + ")";
            String urn = createPart(operations, urnClass, name, chunk);
            playlists.add(urn);
            remaining = new ArrayList<>(remaining.subList(take, remaining.size()));
        }
        return playlists;
    }

    /** Best-effort liking for confirmed tracks; never throws so playlist updates are never lost. */
    static int likeBestEffort(List<String> trackUrns) {
        if (trackUrns == null || trackUrns.isEmpty()) return 0;
        try {
            if (!SoundCloudLikes.isReady()) return 0;
            Set<String> already = SoundCloudLikes.alreadyLiked(trackUrns);
            if (already == null) return 0;
            List<String> plan = LikePlan.of(trackUrns, already, LIKE_LIMIT);
            int liked = 0;
            int failures = 0;
            for (String urn : plan) {
                if (Thread.currentThread().isInterrupted()) break;
                Throwable failure = DailyLikeQueue.likeCounted(urn);
                if (failure == null) {
                    liked++;
                    failures = 0;
                    Thread.sleep(LIKE_PAUSE_MS);
                } else {
                    Logger.printInfo(() -> "Transfer review: could not like " + urn + ": " + failure);
                    if (++failures >= LIKE_FAILURES) break;
                    Thread.sleep(LIKE_FAILURE_PAUSE_MS);
                }
            }
            return liked;
        } catch (Exception ex) {
            Logger.printInfo(() -> "Transfer review: liking skipped: " + ex);
            return 0;
        }
    }

    /** The search, asked again after a pause when it fails: a busy server must not lose the track. */
    private static List<ClientProfiles.FoundTrack> search(String query) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return ClientProfiles.searchTracks(query);
            } catch (InterruptedIOException ex) {
                throw ex;
            } catch (Exception ex) {
                if (attempt >= RETRY_WAITS_MS.length || Thread.currentThread().isInterrupted()) throw ex;
                Thread.sleep(RETRY_WAITS_MS[attempt]);
            }
        }
    }

    /** The playlists a transfer made before it failed, for the message: the user should know they exist. */
    static final class PartlyMadeException extends IOException {
        final int made;
        final int parts;

        PartlyMadeException(int made, int parts, Exception cause) {
            super("Made " + made + " of " + parts + " playlists", cause);
            this.made = made;
            this.parts = parts;
        }
    }

    /**
     * Private playlists with the tracks, in their order: one per {@link #PLAYLIST_LIMIT} tracks, the second and later
     * ones numbered ("Title (2)"). Each playlist is remembered by {@link TransferStore} the moment it is made: a try
     * that failed half way leaves them in the account, and the next try of the same collection goes on from there
     * instead of making them again.
     *
     * @param key The collection's key, under which the playlists made are remembered.
     * @return The urns of the playlists.
     */
    static List<String> createPlaylists(String key, String title, List<String> trackUrns) throws Exception {
        Object operations = SavedPlaylist.playlistOperations();
        if (operations == null) throw new NotReadyException();
        ClassLoader loader = operations.getClass().getClassLoader();
        Class<?> urnClass = Class.forName("com.soundcloud.android.foundation.domain.Urn", false, loader);
        List<String> made = new ArrayList<>(TransferStore.madePlaylists(key));
        int parts = (trackUrns.size() + PLAYLIST_LIMIT - 1) / PLAYLIST_LIMIT;
        if (made.size() > parts) made = new ArrayList<>(made.subList(0, parts));
        for (int part = made.size(); part < parts; part++) {
            try {
                String urn = createPart(operations, urnClass, part == 0 ? title : title + " (" + (part + 1) + ")",
                        trackUrns.subList(part * PLAYLIST_LIMIT, Math.min(trackUrns.size(), (part + 1) * PLAYLIST_LIMIT)));
                TransferStore.addMadePlaylist(key, urn);
                made.add(urn);
            } catch (Exception ex) {
                if (made.isEmpty()) throw ex;
                throw new PartlyMadeException(made.size(), parts, ex);
            }
        }
        return made;
    }

    /** One private playlist with these tracks; its urn. */
    private static String createPart(Object operations, Class<?> urnClass, String name, List<String> trackUrns) throws Exception {
        List<Object> urns = new ArrayList<>();
        java.lang.reflect.Method forTrack = urnClass.getMethod("forTrack", String.class);
        for (String urn : trackUrns) {
            urns.add(forTrack.invoke(null, urn.substring(urn.lastIndexOf(':') + 1)));
        }
        // false: not public, the playlist is private.
        Object single = operations.getClass().getMethod("createNewPlaylist", String.class, boolean.class, List.class)
                .invoke(operations, name, false, urns);
        Object result = Rx.blockingFirst(single, 60, TimeUnit.SECONDS);
        if (result == null) {
            // No answer in time: the playlist may still be made by SoundCloud. The user is told to look.
            throw new UnknownOutcomeException(name);
        }
        if (!result.getClass().getName().endsWith("PlaylistCreationResult$Success")) {
            throw new IOException("SoundCloud did not make the playlist: " + result);
        }
        Object playlist = result.getClass().getMethod("getPlaylist").invoke(result);
        String urn = String.valueOf(playlist.getClass().getMethod("getUrn").invoke(playlist));
        Logger.printInfo(() -> "Transfer: made the playlist " + urn + " with " + urns.size() + " tracks");
        app.revanced.extension.soundcloud.shared.OwnPlaylists.remember(urn);
        return urn;
    }

    /**
     * Likes the tracks that are not liked yet, see {@link LikePlan}. A like that fails is skipped: the rest of the list
     * still gets theirs.
     *
     * @param progress Told how many of the tracks are liked so far.
     * @return How many of the tracks the server has in the likes now (what the phone says, if the server cannot be asked).
     * @throws LikesStoppedException If SoundCloud stopped taking likes.
     */
    static int like(List<String> trackUrns, IntConsumer progress) throws Exception {
        if (!SoundCloudLikes.isReady()) throw new NotReadyException();
        Set<String> alreadyInLikes = SoundCloudLikes.alreadyLiked(trackUrns);
        // Not liked blindly: a like again moves a track up the likes.
        if (alreadyInLikes == null) throw new NotReadyException();
        List<String> plan = LikePlan.of(trackUrns, alreadyInLikes, LIKE_LIMIT);
        int liked = alreadyInLikes.size();
        int alreadyLiked = liked;
        Logger.printInfo(() -> "Transfer: liking " + plan.size() + " of " + trackUrns.size() + " tracks (at most "
                + LIKE_LIMIT + "), " + alreadyLiked + " are liked already");
        progress.accept(liked);
        int failuresInRow = 0;
        for (String urn : plan) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Throwable failure = DailyLikeQueue.likeCounted(urn);
            if (failure == null) {
                failuresInRow = 0;
                progress.accept(++liked);
                Thread.sleep(LIKE_PAUSE_MS);
                continue;
            }
            Logger.printInfo(() -> "Transfer: could not like " + urn + ": " + failure);
            if (++failuresInRow >= LIKE_FAILURES) throw new LikesStoppedException(liked, trackUrns.size());
            Thread.sleep(LIKE_FAILURE_PAUSE_MS);
        }
        return verified(trackUrns, liked, progress);
    }

    /**
     * The daily way of liking ({@link DailyLikeQueue}): the tracks that are not liked yet join the queue, last to
     * first, and today's fifty are given now; the rest follow on the next days.
     *
     * @return How many of the tracks are liked now: those liked before and those this run gave.
     */
    static int likeDaily(List<String> trackUrns, IntConsumer progress) throws Exception {
        if (!SoundCloudLikes.isReady()) throw new NotReadyException();
        Set<String> alreadyInLikes = SoundCloudLikes.alreadyLiked(trackUrns);
        if (alreadyInLikes == null) throw new NotReadyException();
        DailyLikeQueue.enqueue(trackUrns, alreadyInLikes);
        int before = alreadyInLikes.size();
        progress.accept(before);
        // The queue may hold tracks of an earlier transfer: only the likes of this transfer's tracks count here.
        Set<String> ours = new java.util.HashSet<>(trackUrns);
        int[] given = {0};
        DailyLikeQueue.runBatch(urn -> {
            if (!ours.contains(urn)) return;
            progress.accept(before + ++given[0]);
        });
        return before + given[0];
    }

    /**
     * How many of the tracks the server has in the likes. The phone says a like is done when it wrote it down, but
     * the server may not take it (its own limits): then the like is gone with the next sync of the likes, and the
     * count of "liked" the transfer would show is wrong. The server is asked after the likes, again after a pause
     * while the number still grows, and the last answer is the result.
     *
     * @param given How many the phone says are liked; the answer when the server cannot be asked.
     */
    private static int verified(List<String> trackUrns, int given, IntConsumer progress) throws InterruptedException {
        int best = -1;
        int unchanged = 0;
        for (int attempt = 0; attempt < VERIFY_ATTEMPTS; attempt++) {
            if (attempt > 0) Thread.sleep(VERIFY_PAUSE_MS);
            List<String> ids = app.revanced.extension.soundcloud.download.DownloadPlaylistPatch.serverLikedTrackIds();
            if (ids == null) break;
            Set<String> onServer = new java.util.HashSet<>(ids);
            int count = 0;
            for (String urn : trackUrns) {
                if (onServer.contains(urn.substring(urn.lastIndexOf(':') + 1))) count++;
            }
            unchanged = count == best ? unchanged + 1 : 0;
            best = count;
            progress.accept(count);
            if (count >= trackUrns.size() || unchanged >= 1) break;
        }
        if (best < 0) return given;
        final int serverHas = best;
        Logger.printInfo(() -> "Transfer: the phone says " + given + " of " + trackUrns.size()
                + " are liked, the server has " + serverHas);
        return best;
    }

    /** SoundCloud stopped taking likes; the playlists are made, and the likes given so far stay. */
    static final class LikesStoppedException extends IOException {
        final int liked;
        final int total;

        LikesStoppedException(int liked, int total) {
            super("Liked " + liked + " of " + total);
            this.liked = liked;
            this.total = total;
        }
    }

    /** SoundCloud did not answer in time whether it made the playlist; it may have. */
    static final class UnknownOutcomeException extends IOException {
        final String name;

        UnknownOutcomeException(String name) {
            super("No answer about the playlist " + name);
            this.name = name;
        }
    }
}
