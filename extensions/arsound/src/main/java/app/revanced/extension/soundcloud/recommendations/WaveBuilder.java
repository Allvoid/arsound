package app.revanced.extension.soundcloud.recommendations;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.download.ClientProfiles;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;
import app.revanced.extension.soundcloud.local.BatchActivity;
import app.revanced.extension.soundcloud.settings.Settings;

/**
 * Makes one batch of "My Wave": reads the taste (the playing track, the likes, the tracks heard to a good length),
 * asks the sources the user ticked about a few of those seeds, puts the offers in order ({@link WaveMixer}) and gives the
 * SoundCloud tracks to play. The seeds and sources are asked together. Blocking: call it off the main thread.
 */
final class WaveBuilder {
    private static final int SEEDS = 4;
    private static final int QUICK_SEEDS = 3;
    /** Names from Last.fm and Deezer are looked up on SoundCloud: this many per source and seed. */
    private static final int LOOKUPS = 8;
    private static final int POOL_THREADS = 4;
    /** How many questions to the sources run at once: every seed and source is asked together, not one after another. */
    private static final int ASK_THREADS = 6;
    /** How long the whole batch waits for the slowest source. */
    private static final long ASK_WAIT_SECONDS = 25;
    /** The likes are read again after this long; a wave started soon after the last one does not ask again. */
    private static final long LIKES_FRESH_MS = 10 * 60 * 1000L;
    /** How many recent tracks from the queue tail contribute to artist cooldown. */
    private static final int RECENT_ARTIST_WINDOW = 8;
    private static List<String> cachedLikes;
    private static long likesReadAt;
    private static final String TRACKS = "soundcloud:tracks:";

    private final Random random = new Random();
    private final List<String> alreadyQueuedOrder;
    private final Set<String> alreadyQueued;
    private final List<String> recentHistory;

    /** @param alreadyQueued The urns this wave has queued: they never come again. */
    WaveBuilder(Collection<String> alreadyQueued) {
        this(alreadyQueued, Collections.emptyList());
    }

    /**
     * @param alreadyQueued The urns this wave has queued: they never come again.
     * @param recentHistory Tracks played in earlier waves, avoided unless candidates run dry.
     */
    WaveBuilder(Collection<String> alreadyQueued, Collection<String> recentHistory) {
        this.alreadyQueuedOrder = new ArrayList<>(alreadyQueued);
        this.alreadyQueued = new HashSet<>(alreadyQueued);
        this.recentHistory = recentHistory == null ? Collections.emptyList() : new ArrayList<>(recentHistory);
    }

    /**
     * @param playing The urn of the playing track, or null when the wave starts.
     * @return The urns of the next tracks ({@code soundcloud:tracks:ID}); empty if nothing was found.
     */
    List<String> build(String playing, int count) throws Exception {
        return build(playing, count, WaveSource.chosen(), SEEDS);
    }

    /**
     * The first tracks of a wave, fast: SoundCloud's related tracks of a few diverse seeds, a request each, asked
     * together. The slower sources (names looked up on SoundCloud one by one) join with the next batch, while these
     * already play. When SoundCloud's own source is off, the full batch is built.
     */
    List<String> buildQuick(int count) throws Exception {
        if (!WaveSource.SOUNDCLOUD.isOn()) return build(null, count);
        return build(null, count, Collections.singletonList(WaveSource.SOUNDCLOUD), QUICK_SEEDS);
    }

    private List<String> build(String playing, int count, List<WaveSource> sources, int seeds) throws Exception {
        WaveLedger ledger = WaveMemory.ledger();
        Set<String> disliked = TrackDislikes.isEnabled() ? new HashSet<>(TrackDislikes.getAll().keySet()) : Collections.emptySet();
        Map<String, Integer> dislikedArtists = TrackDislikes.artistCounts();
        List<SongRef> dislikedSongs = TrackDislikes.songs();
        WaveFilterSpec filters = WaveFilters.spec();
        Set<String> bannedArtists = WaveArtistRules.bannedKeys();
        Set<String> boostedArtists = WaveArtistRules.boostedKeys();
        // A skipped track rests a few days and then may come again; a disliked one never does.
        Set<String> hardNever = new HashSet<>(ledger.resting(System.currentTimeMillis()));
        hardNever.addAll(disliked);
        hardNever.addAll(alreadyQueued);
        if (playing != null) hardNever.add(playing);
        Set<String> strictNever = new HashSet<>(hardNever);
        strictNever.addAll(recentHistory);

        List<String> likes = liked();

        // The playing track weighs lightly so it does not lock the wave onto one artist; likes and heard tracks provide variety.
        Map<String, Integer> pool = new LinkedHashMap<>();
        if (playing != null && !ledger.isSkipped(playing) && !disliked.contains(playing)) {
            addSeed(pool, playing, 2, bannedArtists, boostedArtists);
        }
        for (String urn : ledger.heardNewestFirst()) {
            if (!hardNever.contains(urn) && !pool.containsKey(urn) && !isDislikedCopy(urn, dislikedSongs)) {
                addSeed(pool, urn, 2, bannedArtists, boostedArtists);
            }
        }
        for (String urn : likes) {
            if (!hardNever.contains(urn) && !isDislikedCopy(urn, dislikedSongs)) {
                addSeed(pool, urn, 3, bannedArtists, boostedArtists);
            }
        }
        if (pool.isEmpty()) return new ArrayList<>();

        int seedCount = seeds;
        Boolean moreSimilar = filters.wantsMoreSimilar();
        if (Boolean.TRUE.equals(moreSimilar)) seedCount = Math.max(2, seeds - 1);
        else if (Boolean.FALSE.equals(moreSimilar)) seedCount = seeds + 2;
        List<String> pickedSeeds = WaveMixer.pickSeeds(pool, seedCount, random, WaveBuilder::artistKeyOf, dislikedArtists);
        List<WaveMixer.Offer> offers = askSeeds(pickedSeeds, sources);
        List<String> recentArtists = recentArtists(playing);
        int maxPerArtist = count <= 8 ? 1 : WaveMixer.DEFAULT_MAX_PER_ARTIST;
        WaveTaste taste = tasteOf(pool.keySet(), pickedSeeds);

        List<String> result = finish(
                new WaveMixer(strictNever, likes, random, WaveBuilder::artistKeyOf, dislikedArtists, recentArtists, maxPerArtist,
                        WaveBuilder::traitsOf, taste, filters.similarity, bannedArtists, boostedArtists)
                        .mix(offers, count * 3),
                playing, count, true, filters);
        // If excluding cross-wave recent history left too few tracks, fall back to only excluding hardNever (current wave + dislikes + resting).
        if (result.size() < Math.min(3, count) && !recentHistory.isEmpty()) {
            result = finish(
                    new WaveMixer(hardNever, likes, random, WaveBuilder::artistKeyOf, dislikedArtists, recentArtists, maxPerArtist,
                            WaveBuilder::traitsOf, taste, filters.similarity, bannedArtists, boostedArtists)
                            .mix(offers, count * 3),
                    playing, count, false, filters);
        }
        int built = result.size();
        Logger.printInfo(() -> "My Wave: " + built + " tracks from " + sources + ", seeds " + pickedSeeds.size() + "/" + pool.size());
        return result;
    }

    /** Adds a seed to the pool unless its artist is banned by hand; a boosted artist weighs a little more. */
    private static void addSeed(Map<String, Integer> pool, String urn, int weight,
                                Set<String> bannedArtists, Set<String> boostedArtists) {
        String artist = artistKeyOf(urn);
        if (!artist.isEmpty() && bannedArtists.contains(artist)) return;
        int value = weight + (!artist.isEmpty() && boostedArtists.contains(artist) ? 1 : 0);
        pool.merge(urn, value, Math::max);
    }

    private static WaveTraits traitsOf(String urn) {
        SongRef song = KnownTracks.get(urn);
        return song == null ? null : song.traits();
    }

    /** The traits of the seeds and the taste pool, for the "more/less similar" weighting. */
    private static WaveTaste tasteOf(Collection<String> pool, List<String> pickedSeeds) {
        List<WaveTraits> traits = new ArrayList<>();
        for (String urn : pickedSeeds) {
            WaveTraits value = traitsOf(urn);
            if (value != null) traits.add(value);
        }
        for (String urn : pool) {
            if (traits.size() >= 48) break;
            WaveTraits value = traitsOf(urn);
            if (value != null) traits.add(value);
        }
        return WaveTaste.of(traits);
    }

    private static boolean isDislikedCopy(String urn, List<SongRef> dislikedSongs) {
        if (dislikedSongs.isEmpty()) return false;
        SongRef song = KnownTracks.get(urn);
        return song != null && song.isCopyOfAny(dislikedSongs, true);
    }

    private static String artistKeyOf(String urn) {
        SongRef song = KnownTracks.get(urn);
        return song == null ? "" : song.artistKey();
    }

    private List<String> recentArtists(String playing) {
        List<String> artists = new ArrayList<>();
        int from = Math.max(0, alreadyQueuedOrder.size() - RECENT_ARTIST_WINDOW);
        for (int i = from; i < alreadyQueuedOrder.size(); i++) {
            String key = artistKeyOf(alreadyQueuedOrder.get(i));
            if (!key.isEmpty()) artists.add(key);
        }
        if (playing != null) {
            String key = artistKeyOf(playing);
            if (!key.isEmpty()) artists.add(key);
        }
        return artists;
    }

    /** How many neighbours of the seed are asked about their related tracks in their turn (a station wanders a little). */
    private static final int SECOND_SEEDS = 3;
    /** The first neighbours of the seed the second seeds are picked from. */
    private static final int SECOND_SEED_POOL = 10;
    /** Related tracks of a second seed count less than those of the seed itself. */
    private static final double SECOND_SEED_SCORE = 0.4;

    /**
     * A station by one track, like the desktop one: the sources the person ticked are asked about this track alone, all
     * together (SoundCloud's related tracks of it and of a few of those, the artist radio of Deezer, the similar songs of
     * Last.fm; names are looked up on SoundCloud). A track several sources point to comes first. The seed itself is not
     * in the answer, nor are its re-uploads. Blocking: call it off the main thread.
     *
     * @param seed  {@code soundcloud:tracks:ID}.
     * @param count How many tracks at most.
     */
    List<String> buildStation(String seed, int count) throws Exception {
        List<WaveSource> sources = WaveSource.chosen();
        Set<String> never = new HashSet<>(WaveMemory.ledger().resting(System.currentTimeMillis()));
        if (TrackDislikes.isEnabled()) never.addAll(TrackDislikes.getAll().keySet());
        never.addAll(alreadyQueued);
        never.add(seed);

        List<WaveSource> named = new ArrayList<>(sources);
        named.remove(WaveSource.SOUNDCLOUD);
        List<WaveMixer.Offer> offers = new ArrayList<>();
        // Filled by the SoundCloud part as its answers come: what arrived is kept even when the wait ends first.
        List<WaveMixer.Offer> related = new CopyOnWriteArrayList<>();
        ExecutorService stage = Executors.newFixedThreadPool(2);
        try {
            Future<List<WaveMixer.Offer>> byName = null;
            if (!named.isEmpty()) byName = stage.submit(() -> askSeeds(Collections.singletonList(seed), named));
            Future<?> relatedTask = stage.submit(() -> relatedWithNeighbours(seed, sources.contains(WaveSource.SOUNDCLOUD), related));
            long until = System.currentTimeMillis() + ASK_WAIT_SECONDS * 1000;
            if (byName != null) {
                try {
                    offers.addAll(byName.get(Math.max(0, until - System.currentTimeMillis()), TimeUnit.MILLISECONDS));
                } catch (Exception ex) {
                    Logger.printInfo(() -> "My Wave: a station source was too slow or failed: " + ex);
                }
            }
            try {
                relatedTask.get(Math.max(0, until - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            } catch (Exception ex) {
                Logger.printInfo(() -> "My Wave: SoundCloud's part of the station was too slow or failed: " + ex);
            }
            offers.addAll(related);
        } finally {
            stage.shutdownNow();
        }
        // No liked tracks are held back: a station is for the track the person chose, but artist diversity & dislikes still apply.
        Map<String, Integer> dislikedArtists = TrackDislikes.isEnabled() ? TrackDislikes.artistCounts() : Collections.emptyMap();
        WaveFilterSpec filters = WaveFilters.spec();
        Set<String> bannedArtists = WaveArtistRules.bannedKeys();
        Set<String> boostedArtists = WaveArtistRules.boostedKeys();
        List<WaveTraits> seedTraits = new ArrayList<>();
        WaveTraits seedValue = traitsOf(seed);
        if (seedValue != null) seedTraits.add(seedValue);
        WaveTaste taste = WaveTaste.of(seedTraits);
        List<String> result = finish(
                new WaveMixer(never, Collections.emptyList(), random, WaveBuilder::artistKeyOf, dislikedArtists,
                        recentArtists(seed), WaveMixer.DEFAULT_MAX_PER_ARTIST,
                        WaveBuilder::traitsOf, taste, filters.similarity, bannedArtists, boostedArtists).mix(offers, count * 3),
                seed, count, false, filters);
        Logger.printInfo(() -> "My Wave: station of " + seed + ": " + result.size() + " tracks from " + sources);
        return result;
    }

    /**
     * SoundCloud's related tracks of the seed and, when {@code ask} is on, of a few of the first ones. Learns the
     * seed's own title and length too, so its re-uploads are known and left out.
     */
    private void relatedWithNeighbours(String seed, boolean ask, List<WaveMixer.Offer> offers) {
        try {
            if (KnownTracks.get(seed) == null) nameOf(WaveBatch.trackId(seed));
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: the seed's own title was not read: " + ex);
        }
        if (!ask) return;
        List<String> first;
        try {
            first = relatedOnSoundCloud(WaveBatch.trackId(seed));
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: SoundCloud gave no related tracks for " + seed + ": " + ex);
            return;
        }
        for (String urn : first) offers.add(new WaveMixer.Offer(urn, 1.0));
        List<String> neighbours = new ArrayList<>(first.subList(0, Math.min(first.size(), SECOND_SEED_POOL)));
        Collections.shuffle(neighbours, random);
        List<String> picked = neighbours.subList(0, Math.min(neighbours.size(), SECOND_SEEDS));
        // The neighbours are asked together, as the sources are: one slow answer does not hold back the others.
        ExecutorService asks = Executors.newFixedThreadPool(Math.max(1, picked.size()));
        try {
            List<Future<?>> answers = new ArrayList<>();
            for (String other : picked) {
                answers.add(asks.submit(() -> {
                    try {
                        for (String urn : relatedOnSoundCloud(WaveBatch.trackId(other))) {
                            offers.add(new WaveMixer.Offer(urn, SECOND_SEED_SCORE));
                        }
                    } catch (Exception ex) {
                        Logger.printInfo(() -> "My Wave: no related tracks for the neighbour " + other + ": " + ex);
                    }
                }));
            }
            for (Future<?> answer : answers) answer.get();
        } catch (InterruptedException ex) {
            // The station stopped waiting: the neighbours still asked are stopped below.
            Thread.currentThread().interrupt();
        } catch (ExecutionException ignored) {
            // Each neighbour logged its own failure.
        } finally {
            asks.shutdownNow();
        }
    }

    /** Asks every source about every seed, all together, and gives the offers in the order of the questions. */
    private List<WaveMixer.Offer> askSeeds(List<String> seeds, List<WaveSource> sources) {
        List<WaveMixer.Offer> offers = new ArrayList<>();
        ExecutorService askers = Executors.newFixedThreadPool(ASK_THREADS);
        try {
            List<Future<List<WaveMixer.Offer>>> answers = new ArrayList<>();
            for (String seed : seeds) {
                for (WaveSource source : sources) {
                    answers.add(askers.submit(() -> {
                        try {
                            return ask(source, seed);
                        } catch (Exception ex) {
                            Logger.printInfo(() -> "My Wave: " + source.key + " gave nothing for " + seed + ": " + ex);
                            return new ArrayList<>();
                        }
                    }));
                }
            }
            long until = System.currentTimeMillis() + ASK_WAIT_SECONDS * 1000;
            for (Future<List<WaveMixer.Offer>> answer : answers) {
                try {
                    // The order of the answers is kept, so the same answers always mix the same way.
                    offers.addAll(answer.get(Math.max(0, until - System.currentTimeMillis()), TimeUnit.MILLISECONDS));
                } catch (Exception ex) {
                    Logger.printInfo(() -> "My Wave: a source was too slow: " + ex);
                }
            }
        } finally {
            askers.shutdownNow();
        }
        return offers;
    }

    /**
     * The last look at a mixed batch. A track whose song (including slowed/sped-up/remixed copies) is a re-upload of a
     * disliked one is left out; so is a track whose song is in the queue already (the tracks of this wave, recent waves,
     * the playing one) or came earlier in this batch, respecting the user's "merge edited versions" setting ({@link WaveDedupe}).
     */
    private List<String> finish(List<String> mixed, String playing, int count, boolean includeRecent, WaveFilterSpec filters) {
        List<SongRef> dislikedSongs = TrackDislikes.isEnabled() ? TrackDislikes.songs() : Collections.emptyList();
        List<SongRef> present = WaveDedupe.songsOf(alreadyQueued, KnownTracks::get);
        if (includeRecent && !recentHistory.isEmpty()) {
            present.addAll(WaveDedupe.songsOf(recentHistory, KnownTracks::get));
        }
        if (playing != null) {
            SongRef playingSong = KnownTracks.get(playing);
            if (playingSong != null) present.add(playingSong);
        }
        boolean mergeEdited = Settings.isMergeEditedVersions();
        WaveDedupe dedupe = new WaveDedupe(present, mergeEdited);
        List<String> result = new ArrayList<>();
        for (String urn : mixed) {
            if (result.size() >= count) break;
            SongRef song = KnownTracks.get(urn);
            // A track whose metadata is unknown passes only when no trait filter is on; a known one must match them.
            if (filters != null && filters.hasTraitFilter() && (song == null || !filters.matches(song.traits()))) continue;
            // Disliked songs always block edited versions (slowed/sped up/remix) too.
            if (song != null && song.isCopyOfAny(dislikedSongs, true)) continue;
            if (dedupe.admit(song)) result.add(urn);
        }
        int copies = dedupe.dropped();
        if (copies > 0) Logger.printInfo(() -> "My Wave: " + copies + " copies of a song left out of the batch");
        return result;
    }

    /** What one source offers for one seed track. */
    private List<WaveMixer.Offer> ask(WaveSource source, String seed) throws Exception {
        List<WaveMixer.Offer> offers = new ArrayList<>();
        String id = seed.substring(seed.lastIndexOf(':') + 1);
        switch (source) {
            case SOUNDCLOUD:
                for (String urn : relatedOnSoundCloud(id)) offers.add(new WaveMixer.Offer(urn, 1.0));
                return offers;
            case LASTFM: {
                if (!LastFm.hasKey()) return offers;
                String[] name = nameOf(id);
                List<String[]> names = new ArrayList<>();
                for (LastFm.Song song : LastFm.similarTracks(name[0], name[1], LOOKUPS * 2)) {
                    names.add(new String[]{song.artist, song.title});
                }
                return lookUp(names, 1.0);
            }
            default: {
                String[] name = nameOf(id);
                List<String[]> names = new ArrayList<>();
                for (DeezerApi.Song song : DeezerApi.artistRadio(name[0], LOOKUPS * 2)) {
                    names.add(new String[]{song.artist, song.title});
                }
                return lookUp(names, 0.9);
            }
        }
    }

    /** The tracks SoundCloud calls related to the seed. */
    private static List<String> relatedOnSoundCloud(String id) throws Exception {
        String[] response = DownloadTrackPatch.apiGet("https://api-v2.soundcloud.com/tracks/" + id + "/related?limit=30");
        List<String> urns = new ArrayList<>();
        if (response[1] == null) return urns;
        JSONArray tracks = new JSONObject(response[1]).optJSONArray("collection");
        for (int i = 0; tracks != null && i < tracks.length(); i++) {
            JSONObject track = tracks.getJSONObject(i);
            long related = track.optLong("id", 0);
            if (related == 0) continue;
            urns.add(TRACKS + related);
            // The title and length are kept, so a re-upload of a song already offered is known when the batch is finished.
            rememberSong(TRACKS + related, track);
        }
        return urns;
    }

    /** Keeps the title, full length, and uploader of a track from SoundCloud's answer, for {@link WaveDedupe} and artist diversity. */
    private static void rememberSong(String urn, JSONObject track) {
        long duration = track.optLong("full_duration", 0);
        if (duration <= 0) duration = track.optLong("duration", 0);
        String title = track.optString("title", "");
        JSONObject user = track.optJSONObject("user");
        String uploader = user == null ? "" : user.optString("username", "");
        if (title.isEmpty() || duration <= 0) return;
        Object rawTags = track.opt("tag_list");
        String tags;
        if (rawTags instanceof JSONArray) {
            StringBuilder joined = new StringBuilder();
            JSONArray array = (JSONArray) rawTags;
            for (int i = 0; i < array.length(); i++) {
                if (joined.length() > 0) joined.append(' ');
                joined.append(array.optString(i, ""));
            }
            tags = joined.toString();
        } else {
            tags = track.optString("tag_list", "");
        }
        String description = track.optString("description", "");
        if (description.length() > 400) description = description.substring(0, 400);
        KnownTracks.remember(urn, new SongRef(title, duration, uploader,
                track.optString("genre", ""), tags, track.optString("language", ""),
                track.optDouble("bpm", 0), description));
    }

    /** The names looked up in this build, by id: a track that two parts of a station need is asked for once. */
    private final Map<String, FutureTask<String[]>> names = new ConcurrentHashMap<>();

    /** The artist and the title of a track, for the sources that go by names. Asked once per build; a second caller waits for it. */
    private String[] nameOf(String id) throws Exception {
        FutureTask<String[]> task = new FutureTask<>(() -> fetchName(id));
        FutureTask<String[]> earlier = names.putIfAbsent(id, task);
        if (earlier == null) task.run();
        else task = earlier;
        try {
            return task.get();
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof Exception) throw (Exception) ex.getCause();
            throw ex;
        }
    }

    private static String[] fetchName(String id) throws Exception {
        String[] response = DownloadTrackPatch.apiGet("https://api-v2.soundcloud.com/tracks/" + id);
        if (response[1] == null) throw new java.io.IOException("SoundCloud did not answer: HTTP " + response[0]);
        JSONObject track = new JSONObject(response[1]);
        rememberSong(TRACKS + id, track);
        JSONObject user = track.optJSONObject("user");
        return SongNames.artistAndTitle(track.optString("title"), user == null ? "" : user.optString("username"));
    }

    /** Looks names up on SoundCloud, a few at a time. */
    private static List<WaveMixer.Offer> lookUp(List<String[]> names, double score) {
        List<WaveMixer.Offer> offers = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(POOL_THREADS);
        try {
            List<Future<ClientProfiles.FoundTrack>> found = new ArrayList<>();
            for (String[] name : names.subList(0, Math.min(names.size(), LOOKUPS))) {
                found.add(pool.submit(() -> BatchActivity.findOnSoundCloud(name[0], name[1])));
            }
            for (Future<ClientProfiles.FoundTrack> future : found) {
                try {
                    ClientProfiles.FoundTrack track = future.get(30, TimeUnit.SECONDS);
                    if (track != null && !"BLOCK".equals(track.policy) && !"SNIP".equals(track.policy)) {
                        offers.add(new WaveMixer.Offer(TRACKS + track.id, score));
                        if (track.title != null && track.duration > 0) {
                            KnownTracks.remember(TRACKS + track.id, new SongRef(track.title, track.duration, track.user));
                        }
                    }
                } catch (InterruptedException ex) {
                    // The batch went out without this source: stop waiting, the look-ups are ended below.
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception ex) {
                    Logger.printInfo(() -> "My Wave: a name was not found on SoundCloud: " + ex);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return offers;
    }

    /** The urns of the likes of the account, the newest first; empty if SoundCloud does not answer. */
    private static List<String> liked() {
        List<String> kept = freshLikes();
        if (kept != null) return kept;
        // Asked outside the lock: a request that hangs must not hold up the other builds.
        List<String> liked = new ArrayList<>();
        try {
            String[] me = DownloadTrackPatch.apiGet("https://api-v2.soundcloud.com/me");
            if (me[1] == null) return keep(liked);
            long userId = new JSONObject(me[1]).getLong("id");
            String[] response = DownloadTrackPatch.apiGet(
                    "https://api-v2.soundcloud.com/users/" + userId + "/track_likes?limit=40");
            if (response[1] == null) return keep(liked);
            JSONArray items = new JSONObject(response[1]).optJSONArray("collection");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject track = items.getJSONObject(i).optJSONObject("track");
                if (track != null && track.optLong("id", 0) != 0) {
                    String urn = TRACKS + track.getLong("id");
                    liked.add(urn);
                    rememberSong(urn, track);
                }
            }
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: could not read the likes: " + ex);
        }
        return keep(liked);
    }

    private static synchronized List<String> freshLikes() {
        return cachedLikes != null && System.currentTimeMillis() - likesReadAt < LIKES_FRESH_MS ? cachedLikes : null;
    }

    /** Keeps the likes read; an empty answer (no network) is not kept, so the next wave asks again. */
    private static synchronized List<String> keep(List<String> liked) {
        if (!liked.isEmpty()) {
            cachedLikes = liked;
            likesReadAt = System.currentTimeMillis();
        }
        return liked;
    }
}
