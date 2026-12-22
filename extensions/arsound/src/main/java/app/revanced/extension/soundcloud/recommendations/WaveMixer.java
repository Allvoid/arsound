package app.revanced.extension.soundcloud.recommendations;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

/**
 * Puts the offers of the sources of the wave in order. A track that several seeds or several sources point to comes
 * first; a track the person switched off in the first seconds, disliked, or already had in this wave never comes; a
 * track the person liked comes rarely (a wave is for finding, not for repeating). Enforces artist diversity (caps
 * tracks per artist, avoids back-to-back same artist, cools down recently played artists, and penalizes or excludes
 * disliked artists). Equal scores come in a shuffled order, so two waves from the same taste differ. No Android here,
 * so it can be tested on the JVM.
 */
final class WaveMixer {
    /** Maximum tracks by the same artist in one batch before falling back. */
    static final int DEFAULT_MAX_PER_ARTIST = 2;
    /** Minimum number of tracks by other artists between two tracks of the same artist when available. */
    static final int MIN_ARTIST_GAP = 2;
    /** Number of dislikes on an artist's tracks that excludes that artist from My Wave. */
    static final int ARTIST_BAN_DISLIKES = 2;
    /** Score penalty for an artist with a single disliked track. */
    static final double ARTIST_DISLIKE_PENALTY = 2.0;
    /** Score penalty per occurrence of an artist in the recent queue tail. */
    static final double RECENT_ARTIST_PENALTY = 0.75;
    /** Maximum seeds per artist allowed in the seed pool so one heavily-liked artist cannot dominate. */
    static final int MAX_SEEDS_PER_ARTIST_IN_POOL = 3;
    /** Score bonus for an artist the person boosted in the artist rules. */
    static final double ARTIST_BOOST_BONUS = 1.5;
    /** Score bonus (or penalty, with the opposite sign) for a track matching the taste when "more/less similar" is on. */
    static final double SIMILARITY_WEIGHT = 1.2;

    /** One offer: a track (by its urn) a source pointed to, and how strongly. */
    static final class Offer {
        final String urn;
        final double score;

        Offer(String urn, double score) {
            this.urn = urn;
            this.score = score;
        }
    }

    private final Set<String> never;
    private final Set<String> liked;
    private final Random random;
    private final Function<String, String> artistOf;
    private final Map<String, Integer> dislikedArtists;
    private final List<String> recentArtists;
    private final int maxPerArtist;
    private final Function<String, WaveTraits> traitsOf;
    private final WaveTaste taste;
    private final String similarity;
    private final Set<String> bannedArtists;
    private final Set<String> boostedArtists;

    /**
     * @param never  Tracks that must not come: skipped, disliked, already in the wave.
     * @param liked  Tracks the person liked: kept one time in four.
     * @param random Gives the choices; a test gives a fixed one.
     */
    WaveMixer(Collection<String> never, Collection<String> liked, Random random) {
        this(never, liked, random, urn -> "", Collections.emptyMap(), Collections.emptyList(), DEFAULT_MAX_PER_ARTIST);
    }

    WaveMixer(Collection<String> never, Collection<String> liked, Random random,
              Function<String, String> artistOf, Map<String, Integer> dislikedArtists,
              List<String> recentArtists, int maxPerArtist) {
        this(never, liked, random, artistOf, dislikedArtists, recentArtists, maxPerArtist,
                null, null, WaveFilterSpec.SIMILAR_NORMAL, Collections.emptySet(), Collections.emptySet());
    }

    /**
     * @param traitsOf      The traits of a track for the "more/less similar" weighting; may be null.
     * @param taste         The traits of the seeds; may be null.
     * @param similarity    {@link WaveFilterSpec#SIMILAR_MORE}, {@link WaveFilterSpec#SIMILAR_LESS} or normal.
     * @param bannedArtists Artists the person banned by hand: never offered.
     * @param boostedArtists Artists the person boosted by hand: scored higher and allowed one more track.
     */
    WaveMixer(Collection<String> never, Collection<String> liked, Random random,
              Function<String, String> artistOf, Map<String, Integer> dislikedArtists,
              List<String> recentArtists, int maxPerArtist,
              Function<String, WaveTraits> traitsOf, WaveTaste taste, String similarity,
              Set<String> bannedArtists, Set<String> boostedArtists) {
        this.never = new HashSet<>(never);
        this.liked = new HashSet<>(liked);
        this.random = random;
        this.artistOf = artistOf == null ? urn -> "" : artistOf;
        this.dislikedArtists = dislikedArtists == null ? Collections.emptyMap() : dislikedArtists;
        this.recentArtists = recentArtists == null ? Collections.emptyList() : recentArtists;
        this.maxPerArtist = Math.max(1, maxPerArtist);
        this.traitsOf = traitsOf;
        this.taste = taste;
        this.similarity = similarity == null ? WaveFilterSpec.SIMILAR_NORMAL : similarity;
        this.bannedArtists = bannedArtists == null ? Collections.emptySet() : bannedArtists;
        this.boostedArtists = boostedArtists == null ? Collections.emptySet() : boostedArtists;
    }

    /** The urns in the order to play, at most {@code limit}. */
    List<String> mix(List<Offer> offers, int limit) {
        Map<String, Double> scores = new LinkedHashMap<>();
        for (Offer offer : offers) {
            if (offer.urn == null || offer.urn.isEmpty() || never.contains(offer.urn)) continue;
            scores.merge(offer.urn, offer.score, Double::sum);
        }
        Map<String, Integer> recentCounts = new HashMap<>();
        for (String artist : recentArtists) {
            if (artist != null && !artist.isEmpty()) recentCounts.merge(artist, 1, Integer::sum);
        }
        Map<String, Double> ranked = new HashMap<>();
        Map<String, String> artists = new HashMap<>();
        for (Map.Entry<String, Double> entry : scores.entrySet()) {
            String urn = entry.getKey();
            if (liked.contains(urn) && random.nextInt(4) != 0) continue;
            String artist = safeArtist(urn);
            if (!artist.isEmpty() && bannedArtists.contains(artist)) continue;
            int artistDislikes = artist.isEmpty() ? 0 : dislikedArtists.getOrDefault(artist, 0);
            if (artistDislikes >= ARTIST_BAN_DISLIKES) continue;
            double score = entry.getValue() + random.nextDouble() * 0.9;
            if (artistDislikes > 0) score -= ARTIST_DISLIKE_PENALTY * artistDislikes;
            if (!artist.isEmpty() && boostedArtists.contains(artist)) score += ARTIST_BOOST_BONUS;
            int recentHits = artist.isEmpty() ? 0 : recentCounts.getOrDefault(artist, 0);
            if (recentHits > 0) score -= RECENT_ARTIST_PENALTY * recentHits;
            Boolean moreSimilar = WaveFilterSpec.SIMILAR_MORE.equals(similarity) ? Boolean.TRUE
                    : WaveFilterSpec.SIMILAR_LESS.equals(similarity) ? Boolean.FALSE : null;
            if (moreSimilar != null && taste != null && !taste.isEmpty() && traitsOf != null) {
                double closeness = taste.similarity(traitsOf.apply(urn));
                score += (moreSimilar ? closeness : 1.0 - closeness) * SIMILARITY_WEIGHT;
            }
            ranked.put(urn, score);
            artists.put(urn, artist);
        }
        List<Map.Entry<String, Double>> order = new ArrayList<>(ranked.entrySet());
        order.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));

        return diversify(order, artists, limit);
    }

    /**
     * Picks up to {@code limit} tracks from {@code order} while keeping artists varied: at most {@link #maxPerArtist}
     * tracks per artist and no same artist within {@link #MIN_ARTIST_GAP} tracks (including the tail of the recent
     * queue). If strict diversity cannot fill {@code limit}, relaxes spacing first, then per-artist cap so the wave
     * never stalls on a narrow taste.
     */
    private List<String> diversify(List<Map.Entry<String, Double>> order, Map<String, String> artists, int limit) {
        List<String> result = new ArrayList<>();
        List<String> resultArtists = new ArrayList<>();
        // Seed the spacing window with the very end of the existing queue so consecutive batches don't repeat the last artist.
        int tailFrom = Math.max(0, recentArtists.size() - MIN_ARTIST_GAP);
        for (int i = tailFrom; i < recentArtists.size(); i++) {
            resultArtists.add(recentArtists.get(i));
        }
        Map<String, Integer> usedByArtist = new HashMap<>();
        Set<String> picked = new HashSet<>();

        // Pass 1: enforce both per-artist cap and spacing.
        selectPass(order, artists, limit, result, resultArtists, usedByArtist, picked, true, true);
        // Pass 2: if not enough tracks, keep per-artist cap but relax spacing.
        if (result.size() < limit) {
            selectPass(order, artists, limit, result, resultArtists, usedByArtist, picked, true, false);
        }
        // Pass 3: if still not enough, allow extra tracks of an artist (still avoiding back-to-back if possible).
        if (result.size() < limit) {
            selectPass(order, artists, limit, result, resultArtists, usedByArtist, picked, false, false);
        }
        return result;
    }

    private void selectPass(List<Map.Entry<String, Double>> order, Map<String, String> artists, int limit,
                            List<String> result, List<String> resultArtists, Map<String, Integer> usedByArtist,
                            Set<String> picked, boolean enforceCap, boolean enforceGap) {
        // Greedy selection in ranked order; whenever a track is deferred for spacing, later tracks may take its slot,
        // and we loop until no more tracks can be placed in this pass.
        boolean progress = true;
        while (progress && result.size() < limit) {
            progress = false;
            for (Map.Entry<String, Double> entry : order) {
                if (result.size() >= limit) break;
                String urn = entry.getKey();
                if (picked.contains(urn)) continue;
                String artist = artists.getOrDefault(urn, "");
                if (!artist.isEmpty()) {
                    int cap = maxPerArtist + (boostedArtists.contains(artist) ? 1 : 0);
                    if (enforceCap && usedByArtist.getOrDefault(artist, 0) >= cap) continue;
                    if (enforceGap && appearedWithin(resultArtists, artist, MIN_ARTIST_GAP)) continue;
                }
                picked.add(urn);
                result.add(urn);
                resultArtists.add(artist);
                if (!artist.isEmpty()) usedByArtist.merge(artist, 1, Integer::sum);
                progress = true;
                // Restart from the highest-ranked remaining candidate after placing a track so deferred top tracks
                // get placed as soon as the spacing gap is satisfied.
                if (enforceGap) break;
            }
        }
    }

    private static boolean appearedWithin(List<String> history, String artist, int gap) {
        int from = Math.max(0, history.size() - gap);
        for (int i = from; i < history.size(); i++) {
            if (artist.equals(history.get(i))) return true;
        }
        return false;
    }

    private String safeArtist(String urn) {
        String artist = artistOf.apply(urn);
        return artist == null ? "" : artist;
    }

    /**
     * Picks seeds by weight without repeating one: the playing track, the liked ones, and the heard.
     *
     * @param pool Seed urns with their weights (all above zero).
     */
    static List<String> pickSeeds(Map<String, Integer> pool, int count, Random random) {
        return pickSeeds(pool, count, random, null, Collections.emptyMap());
    }

    /**
     * Picks seeds by weight while keeping artists diverse: caps how many entries one artist can contribute to the pool,
     * skips artists with disliked tracks, and prefers picking seeds from distinct artists.
     */
    static List<String> pickSeeds(Map<String, Integer> pool, int count, Random random,
                                  Function<String, String> artistOf, Map<String, Integer> dislikedArtists) {
        Map<String, Integer> filtered = new LinkedHashMap<>();
        Map<String, Integer> perArtist = new HashMap<>();
        for (Map.Entry<String, Integer> entry : pool.entrySet()) {
            String urn = entry.getKey();
            String artist = artistOf == null ? "" : artistOf.apply(urn);
            if (artist == null) artist = "";
            if (!artist.isEmpty()) {
                if (dislikedArtists != null && dislikedArtists.getOrDefault(artist, 0) > 0) continue;
                int seen = perArtist.getOrDefault(artist, 0);
                if (seen >= MAX_SEEDS_PER_ARTIST_IN_POOL) continue;
                perArtist.put(artist, seen + 1);
            }
            filtered.put(urn, entry.getValue());
        }
        // Fallback if filtering out disliked artists left the pool empty.
        Map<String, Integer> left = filtered.isEmpty() ? new LinkedHashMap<>(pool) : filtered;
        Set<String> chosenArtists = new HashSet<>();
        List<String> picked = new ArrayList<>();
        while (picked.size() < count && !left.isEmpty()) {
            // Prefer candidates whose artist hasn't been picked yet.
            Map<String, Integer> eligible = new LinkedHashMap<>();
            if (artistOf != null && !chosenArtists.isEmpty()) {
                for (Map.Entry<String, Integer> entry : left.entrySet()) {
                    String artist = artistOf.apply(entry.getKey());
                    if (artist == null || artist.isEmpty() || !chosenArtists.contains(artist)) {
                        eligible.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            Map<String, Integer> source = eligible.isEmpty() ? left : eligible;
            int total = 0;
            for (int weight : source.values()) total += weight;
            int point = random.nextInt(total);
            String chosen = null;
            for (Map.Entry<String, Integer> entry : source.entrySet()) {
                point -= entry.getValue();
                chosen = entry.getKey();
                if (point < 0) break;
            }
            picked.add(chosen);
            left.remove(chosen);
            if (artistOf != null) {
                String artist = artistOf.apply(chosen);
                if (artist != null && !artist.isEmpty()) chosenArtists.add(artist);
            }
        }
        return picked;
    }
}
