package app.revanced.extension.soundcloud.transfer;

import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

import app.revanced.extension.soundcloud.download.ClientProfiles;

/**
 * A track that was not matched strictly during a transfer, paired with the top candidate returned by SoundCloud
 * search for its artist and title. Immutable and backward-compatible with older history records that store only
 * plain {@code missing} labels.
 */
public final class MissingCandidate {
    /** Suffixes appended by {@link TrackSearch} when a track could not be checked due to an error. */
    private static final String[] NOT_CHECKED_MARKERS = {
            " (не проверен:",
            " (not checked:"
    };

    /** Optional source track id (for saving a confirmed match into {@code matches.json}). */
    public final String sourceId;
    /** Exact label as stored in {@link TransferRecord#missing}, e.g. {@code "Artist — Title"}. */
    public final String sourceLabel;
    /** Clean query used to search SoundCloud. */
    public final String query;
    /** Optional title-only fallback query when {@link #query} returns no hits. */
    public final String titleFallback;
    /** SoundCloud track URN ({@code "soundcloud:tracks:<id>"}), or empty if none found / not searched yet. */
    public final String urn;
    /** Numeric SoundCloud track id, or empty if none found / not searched yet. */
    public final String trackId;
    /** Candidate track title on SoundCloud. */
    public final String title;
    /** Candidate uploader / artist name on SoundCloud. */
    public final String artist;
    /** Candidate track duration in milliseconds, or 0 if unknown. */
    public final long durationMs;
    /** True when the candidate is preview-only (e.g. Go+ {@code SNIP}). */
    public final boolean previewOnly;
    /** True once SoundCloud has been queried for this item (even when 0 results were returned). */
    public final boolean searched;

    public MissingCandidate(String sourceId, String sourceLabel, String query, String titleFallback,
                            String urn, String trackId, String title, String artist,
                            long durationMs, boolean previewOnly, boolean searched) {
        this.sourceId = nonNull(sourceId);
        this.sourceLabel = nonNull(sourceLabel);
        this.query = nonNull(query);
        this.titleFallback = nonNull(titleFallback);
        this.urn = nonNull(urn);
        this.trackId = nonNull(trackId);
        this.title = nonNull(title);
        this.artist = nonNull(artist);
        this.durationMs = Math.max(0L, durationMs);
        this.previewOnly = previewOnly;
        this.searched = searched;
    }

    /** Whether SoundCloud returned a concrete track candidate to preview and confirm. */
    public boolean hasCandidate() {
        return !urn.isEmpty() && !trackId.isEmpty();
    }

    /** Builds a candidate object from a {@link SourceTrack} and an optional top search hit. */
    static MissingCandidate fromSource(SourceTrack track, String missingLabel, ClientProfiles.FoundTrack hit,
                                       boolean searched) {
        String query = track.query();
        if (query.isEmpty()) query = queryOfLabel(missingLabel);
        String fallback = track.title == null ? "" : track.title.trim();
        if (fallback.equalsIgnoreCase(query)) fallback = "";
        return withHit(track.id, missingLabel, query, fallback, hit, searched);
    }

    /** Builds a placeholder (not yet searched) from a plain {@code missing} label in an older history record. */
    public static MissingCandidate fromLabel(String missingLabel) {
        String query = queryOfLabel(missingLabel);
        String fallback = titleFallbackOfLabel(missingLabel);
        if (fallback.equalsIgnoreCase(query)) fallback = "";
        return new MissingCandidate("", missingLabel, query, fallback, "", "", "", "", 0L, false, false);
    }

    /** Copies this entry with a resolved search hit (or null when SoundCloud returned 0 tracks). */
    public MissingCandidate resolved(ClientProfiles.FoundTrack hit) {
        return withHit(sourceId, sourceLabel, query, titleFallback, hit, true);
    }

    private static MissingCandidate withHit(String sourceId, String sourceLabel, String query, String titleFallback,
                                            ClientProfiles.FoundTrack hit, boolean searched) {
        if (hit == null || hit.id == null || hit.id.isEmpty() || "0".equals(hit.id)) {
            return new MissingCandidate(sourceId, sourceLabel, query, titleFallback, "", "", "", "", 0L, false, searched);
        }
        String urn = "soundcloud:tracks:" + hit.id;
        return new MissingCandidate(sourceId, sourceLabel, query, titleFallback, urn, hit.id,
                nonNull(hit.title), nonNull(hit.user), hit.duration, !hit.isFull(), true);
    }

    /**
     * Picks the first full, non-Go+, non-blocked track returned by SoundCloud search.
     * Skips {@code BLOCK} and {@code SNIP} (Go+ preview-only) tracks so users are not offered unplayable hits.
     */
    static ClientProfiles.FoundTrack pickFirstCandidate(List<ClientProfiles.FoundTrack> results) {
        if (results == null || results.isEmpty()) return null;
        for (ClientProfiles.FoundTrack track : results) {
            if (track == null || track.id == null || track.id.isEmpty() || "0".equals(track.id)) continue;
            if (track.isFull()) return track;
        }
        return null;
    }

    /** Returns all full, non-Go+, non-blocked tracks from {@code results} in search order (deduped by track id). */
    static List<ClientProfiles.FoundTrack> fullCandidates(List<ClientProfiles.FoundTrack> results) {
        List<ClientProfiles.FoundTrack> out = new java.util.ArrayList<>();
        if (results == null || results.isEmpty()) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ClientProfiles.FoundTrack track : results) {
            if (track == null || track.id == null || track.id.isEmpty() || "0".equals(track.id)) continue;
            if (!track.isFull()) continue;
            if (seen.add(track.id)) out.add(track);
        }
        return out;
    }

    /** Removes trailing "(не проверен: ...)" / "(not checked: ...)" notes from a missing-track label. */
    public static String cleanLabel(String label) {
        if (label == null) return "";
        String trimmed = label.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String marker : NOT_CHECKED_MARKERS) {
            int idx = lower.indexOf(marker);
            if (idx > 0) {
                return trimmed.substring(0, idx).trim();
            }
        }
        return trimmed;
    }

    /** Converts a missing-track label such as {@code "Artist — Title"} into a SoundCloud search query. */
    public static String queryOfLabel(String label) {
        String cleaned = cleanLabel(label);
        if (cleaned.isEmpty()) return "";
        // Replace em-dash / en-dash separators with spaces so SoundCloud search matches both artist and title.
        return cleaned.replace(" — ", " ")
                .replace(" – ", " ")
                .replace(" - ", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** Extracts the track title portion after {@code " — "} or {@code " - "} as a fallback query, or empty string. */
    public static String titleFallbackOfLabel(String label) {
        String cleaned = cleanLabel(label);
        String[] separators = {" — ", " – ", " - "};
        for (String sep : separators) {
            int idx = cleaned.indexOf(sep);
            if (idx > 0 && idx + sep.length() < cleaned.length()) {
                String title = cleaned.substring(idx + sep.length()).trim();
                if (title.length() >= 3) return title;
            }
        }
        return "";
    }

    /** Formats milliseconds as {@code "m:ss"} or {@code "h:mm:ss"}, or empty string if unknown. */
    public static String formatDuration(long durationMs) {
        if (durationMs <= 0L) return "";
        long totalSeconds = durationMs / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    /** Builds a safe {@code .txt} file name for exporting unmatched tracks. */
    public static String exportFileName(String playlistTitle, String suffix) {
        String base = playlistTitle == null ? "" : playlistTitle.trim();
        base = base.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", "_").trim();
        if (base.isEmpty()) base = "transfer";
        if (base.length() > 60) base = base.substring(0, 60).trim();
        return base + " - " + suffix + ".txt";
    }

    JSONObject toJson() throws Exception {
        JSONObject json = new JSONObject();
        if (!sourceId.isEmpty()) json.put("sourceId", sourceId);
        json.put("sourceLabel", sourceLabel);
        if (!query.isEmpty()) json.put("query", query);
        if (!titleFallback.isEmpty()) json.put("titleFallback", titleFallback);
        if (!urn.isEmpty()) json.put("urn", urn);
        if (!trackId.isEmpty()) json.put("trackId", trackId);
        if (!title.isEmpty()) json.put("title", title);
        if (!artist.isEmpty()) json.put("artist", artist);
        if (durationMs > 0L) json.put("durationMs", durationMs);
        if (previewOnly) json.put("previewOnly", true);
        if (searched) json.put("searched", true);
        return json;
    }

    static MissingCandidate fromJson(JSONObject json) {
        if (json == null) return null;
        String label = json.optString("sourceLabel", "");
        if (label.isEmpty()) return null;
        String query = json.optString("query", "");
        if (query.isEmpty()) query = queryOfLabel(label);
        String fallback = json.optString("titleFallback", "");
        if (fallback.isEmpty()) fallback = titleFallbackOfLabel(label);
        String urn = json.optString("urn", "");
        String trackId = json.optString("trackId", "");
        if (trackId.isEmpty() && urn.startsWith("soundcloud:tracks:")) {
            trackId = urn.substring("soundcloud:tracks:".length());
        }
        return new MissingCandidate(
                json.optString("sourceId", ""),
                label,
                query,
                fallback,
                urn,
                trackId,
                json.optString("title", ""),
                json.optString("artist", ""),
                json.optLong("durationMs", 0L),
                json.optBoolean("previewOnly", false),
                json.optBoolean("searched", !urn.isEmpty())
        );
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
