package app.revanced.extension.soundcloud.transfer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A finished transfer, as the settings list it. */
public final class TransferRecord {
    /** {@link YandexLink#key()} of the collection. */
    public final String key;
    public final String title;
    public final long time;
    public final int total;
    public final int found;
    /** The SoundCloud playlists made, one per 500 tracks. */
    public final List<String> playlists;
    /** "Artist — Title" of the tracks not found. */
    public final List<String> missing;
    /** Top SoundCloud search candidates captured for {@link #missing}, if available. */
    public final List<MissingCandidate> candidates;
    /** How many of the tracks found are liked, or {@link #LIKES_NOT_ASKED}. */
    public final int liked;

    public static final int LIKES_NOT_ASKED = -1;

    TransferRecord(String key, String title, long time, int total, int found, List<String> playlists, List<String> missing,
                   int liked) {
        this(key, title, time, total, found, playlists, missing, liked, Collections.emptyList());
    }

    TransferRecord(String key, String title, long time, int total, int found, List<String> playlists, List<String> missing,
                   int liked, List<MissingCandidate> candidates) {
        this.key = key;
        this.title = title;
        this.time = time;
        this.total = total;
        this.found = found;
        this.playlists = playlists == null ? Collections.emptyList() : playlists;
        this.missing = missing == null ? Collections.emptyList() : missing;
        this.liked = liked;
        this.candidates = candidates == null ? Collections.emptyList() : candidates;
    }

    JSONObject toJson() throws Exception {
        JSONObject json = new JSONObject().put("key", key).put("title", title).put("time", time).put("total", total)
                .put("found", found).put("playlists", new JSONArray(playlists)).put("missing", new JSONArray(missing))
                .put("liked", liked);
        if (!candidates.isEmpty()) {
            JSONArray array = new JSONArray();
            for (MissingCandidate candidate : candidates) {
                if (candidate != null) array.put(candidate.toJson());
            }
            if (array.length() > 0) json.put("candidates", array);
        }
        return json;
    }

    static TransferRecord fromJson(JSONObject json) {
        return new TransferRecord(json.optString("key"), json.optString("title"), json.optLong("time"),
                json.optInt("total"), json.optInt("found"), strings(json.optJSONArray("playlists")),
                strings(json.optJSONArray("missing")), json.optInt("liked", LIKES_NOT_ASKED),
                candidates(json.optJSONArray("candidates")));
    }

    private static List<MissingCandidate> candidates(JSONArray array) {
        if (array == null || array.length() == 0) return Collections.emptyList();
        List<MissingCandidate> values = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            MissingCandidate candidate = MissingCandidate.fromJson(array.optJSONObject(i));
            if (candidate != null) values.add(candidate);
        }
        return values;
    }

    private static List<String> strings(JSONArray array) {
        if (array == null) return Collections.emptyList();
        List<String> values = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) values.add(array.optString(i));
        return values;
    }
}
