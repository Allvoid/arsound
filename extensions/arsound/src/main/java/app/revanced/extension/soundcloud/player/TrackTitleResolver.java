package app.revanced.extension.soundcloud.player;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;
import app.revanced.extension.soundcloud.local.LocalAdditions;
import app.revanced.extension.soundcloud.local.LocalMusic;
import app.revanced.extension.soundcloud.recommendations.SongNames;

/**
 * Finds the title and the artist of the tracks in the statistics. Titles of SoundCloud tracks are looked up once and
 * kept: in SoundCloud's own database first, which works without a network, then on the server. Imported files give
 * their tags.
 * <p>
 * Uploads by others are often titled "Artist - Title" under the uploader's name: the artist is taken from the title
 * then, the same way as My Wave does.
 */
public final class TrackTitleResolver {
    private static final String TITLES = "titles";
    /**
     * Tracks the server did not return when their titles were asked for (deleted, private, blocked in
     * the region), by track id, with the time of the answer.
     */
    private static final String NOT_FOUND = "not_found";
    private static final long NOT_FOUND_RETRY_MS = 3L * 24 * 60 * 60 * 1000;
    /** The kept titles are a cache: past this many, the oldest inserted go first. */
    private static final int MAX_TITLES = 20_000;

    private TrackTitleResolver() {
    }

    /**
     * Sets the title and the artist of each entry. Blocks: may ask SoundCloud for the titles.
     *
     * @param preferences Where the titles found are kept; may be null.
     */
    static void resolve(List<ListeningStats.Entry> entries, SharedPreferences preferences) {
        JSONObject titles = storedObject(preferences, TITLES);
        JSONObject notFound = storedObject(preferences, NOT_FOUND);
        long now = System.currentTimeMillis();
        List<String> missing = new ArrayList<>();
        for (ListeningStats.Entry entry : entries) {
            File local = LocalAdditions.importedFileOf(entry.key);
            if (local != null) {
                // Kept per file: the statistics resolve every listen of the period, the same files many times.
                LocalMusic.Track track = local.isFile() ? LocalMusic.track(local) : null;
                if (track != null && !track.artist.isEmpty()) {
                    entry.title = track.title;
                    entry.artist = track.artist;
                } else {
                    name(entry, track != null ? track.title : local.getName(), "");
                }
            } else if (!titles.has(entry.key)) {
                missing.add(entry.key);
            }
        }

        boolean changed = false;
        if (!missing.isEmpty()) {
            // One removeAll at the end: removing from the ArrayList inside the loop shifted the rest each time.
            Set<String> found = new HashSet<>();
            for (Map.Entry<String, String[]> stored : storedTitles(missing).entrySet()) {
                putTitle(titles, stored.getKey(), stored.getValue()[0], stored.getValue()[1]);
                found.add(stored.getKey());
                changed = true;
            }
            if (!found.isEmpty()) missing.removeAll(found);
        }
        List<String> ids = new ArrayList<>();
        for (String urn : missing) {
            String id = DownloadTrackPatch.parseTrackId(urn);
            // A track the server did not return a short while ago is not asked for again at once.
            if (id != null && now - notFound.optLong(id, 0) > NOT_FOUND_RETRY_MS) ids.add(id);
        }
        for (int start = 0; start < ids.size(); start += 50) {
            try {
                List<String> batch = ids.subList(start, Math.min(ids.size(), start + 50));
                String[] response = DownloadTrackPatch.apiGet("https://api-v2.soundcloud.com/tracks?ids="
                        + String.join(",", batch));
                if (response[1] == null) break;
                JSONArray array = new JSONArray(response[1]);
                Set<String> returned = new HashSet<>();
                for (int i = 0; i < array.length(); i++) {
                    JSONObject track = array.getJSONObject(i);
                    JSONObject user = track.optJSONObject("user");
                    putTitle(titles, "soundcloud:tracks:" + track.getLong("id"), track.optString("title"),
                            artistOf(track, user));
                    returned.add(String.valueOf(track.getLong("id")));
                    changed = true;
                }
                // The answer was read to the end, so an id missing from it is not available to this user.
                // Not marked after a failure: a dropped connection must not look like a deleted track.
                for (String id : batch) {
                    if (returned.contains(id)) continue;
                    notFound.put(id, now);
                    changed = true;
                }
            } catch (Exception ex) {
                Logger.printInfo(() -> "Listening stats: no track titles: " + ex);
                break;
            }
        }
        if (changed && preferences != null) {
            // Both kept maps are bounded: a "not found" mark past its retry time changes nothing any more, and
            // the titles are a cache, the oldest ones going first when it is long.
            dropOlderThan(notFound, now - NOT_FOUND_RETRY_MS);
            dropOldest(titles, MAX_TITLES);
            preferences.edit().putString(TITLES, titles.toString()).putString(NOT_FOUND, notFound.toString()).apply();
        }

        for (ListeningStats.Entry entry : entries) {
            if (entry.title != null) continue;
            JSONArray known = titles.optJSONArray(entry.key);
            settle(entry, known);
        }
    }

    /** Names the entry from what is known of it, or with the placeholder (and marks it unresolved) when nothing is. */
    static void settle(ListeningStats.Entry entry, JSONArray known) {
        if (known != null) {
            name(entry, known.optString(0), known.optString(1));
        } else {
            // Not the urn: the statistics show this name on the lists and on the review card. The flag tells the
            // scrobbler the track was not found at all, which the placeholder text no longer does.
            entry.title = text("Неизвестный трек", "Unknown track");
            entry.artist = "";
            entry.unresolved = true;
        }
    }

    private static JSONObject storedObject(SharedPreferences preferences, String key) {
        try {
            return new JSONObject(preferences == null ? "{}" : preferences.getString(key, "{}"));
        } catch (Exception ex) {
            return new JSONObject();
        }
    }

    /** Drops the marked entries older than {@code before}: they no longer change a decision. */
    private static void dropOlderThan(JSONObject marked, long before) {
        List<String> gone = new ArrayList<>();
        for (java.util.Iterator<String> keys = marked.keys(); keys.hasNext(); ) {
            String key = keys.next();
            if (marked.optLong(key, 0) < before) gone.add(key);
        }
        for (String key : gone) marked.remove(key);
    }

    /** Keeps the cache bounded, dropping the entries inserted first (a JSONObject keeps that order). */
    private static void dropOldest(JSONObject titles, int most) {
        int excess = titles.length() - most;
        if (excess <= 0) return;
        List<String> gone = new ArrayList<>();
        for (java.util.Iterator<String> keys = titles.keys(); keys.hasNext() && excess > 0; ) {
            gone.add(keys.next());
            excess--;
        }
        for (String key : gone) titles.remove(key);
    }

    /** Kept as SoundCloud gives them: the title and the uploader. */
    private static void putTitle(JSONObject titles, String urn, String title, String uploader) {
        try {
            titles.put(urn, new JSONArray().put(title).put(uploader == null ? "" : uploader));
        } catch (Exception ignored) {
            // Only a null key throws.
        }
    }

    private static void name(ListeningStats.Entry entry, String title, String uploader) {
        String[] names = SongNames.artistAndTitle(title, uploader);
        entry.artist = names != null ? names[0] : "";
        entry.title = names != null ? names[1] : title;
    }

    /**
     * Titles and artists of tracks from SoundCloud's own database, without the network: per track urn the title, the
     * artist as the player shows it (the uploader when the track names none) and the address template of the cover
     * ({@code {size}} in it stands for the size), each possibly null.
     */
    public static Map<String, String[]> storedTitles(List<String> urns) {
        Map<String, String[]> found = new HashMap<>();
        Context context = Utils.getContext();
        File path = context == null ? null : context.getDatabasePath("core.db");
        if (path == null || !path.isFile()) return found;
        try (SQLiteDatabase core = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            // SQLite takes at most 999 values in one query.
            for (int start = 0; start < urns.size(); start += 400) {
                List<String> part = urns.subList(start, Math.min(urns.size(), start + 400));
                // preferredName is the artist SoundCloud's player shows (the publisher's metadata); the uploader when it has none.
                String query = "SELECT t.urn, t.title, COALESCE(NULLIF(t.preferredName, ''), u.username), t.artworkUrlTemplate FROM Tracks t "
                        + "LEFT JOIN TrackUserJoin j ON j.trackUrn = t.urn LEFT JOIN Users u ON u.urn = j.userUrn "
                        + "WHERE t.urn IN (" + String.join(",", Collections.nCopies(part.size(), "?")) + ")";
                try (Cursor cursor = core.rawQuery(query, part.toArray(new String[0]))) {
                    while (cursor.moveToNext()) {
                        if (cursor.getString(1) == null) continue;
                        found.put(cursor.getString(0), new String[]{cursor.getString(1), cursor.getString(2), cursor.getString(3)});
                    }
                }
            }
        } catch (Exception ex) {
            Logger.printInfo(() -> "Listening stats: could not read stored track titles: " + ex);
        }
        return found;
    }

    /**
     * Titles, artists and covers of tracks SoundCloud has not stored yet, asked from its API: per track urn the title,
     * the artist as the player shows it and the address of the cover (the uploader's picture when the track has none), each possibly null.
     * Blocks; a track the server does not return is left out.
     */
    public static Map<String, String[]> fetchTracks(List<String> urns) {
        Map<String, String[]> found = new HashMap<>();
        List<String> ids = new ArrayList<>();
        for (String urn : urns) {
            String id = DownloadTrackPatch.parseTrackId(urn);
            if (id != null) ids.add(id);
        }
        for (int start = 0; start < ids.size(); start += 50) {
            try {
                List<String> batch = ids.subList(start, Math.min(ids.size(), start + 50));
                String[] response = DownloadTrackPatch.apiGet("https://api-v2.soundcloud.com/tracks?ids="
                        + String.join(",", batch));
                if (response[1] == null) break;
                JSONArray array = new JSONArray(response[1]);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject track = array.getJSONObject(i);
                    JSONObject user = track.optJSONObject("user");
                    String cover = track.isNull("artwork_url") ? null : track.optString("artwork_url", null);
                    if ((cover == null || cover.isEmpty()) && user != null && !user.isNull("avatar_url")) {
                        cover = user.optString("avatar_url", null);
                    }
                    found.put("soundcloud:tracks:" + track.getLong("id"), new String[]{track.optString("title"),
                            artistOf(track, user), cover});
                }
            } catch (Exception ex) {
                Logger.printInfo(() -> "My Wave: no track titles from SoundCloud: " + ex);
                break;
            }
        }
        return found;
    }

    /** The artist the player shows: the publisher's metadata of the track, else the uploader. */
    private static String artistOf(JSONObject track, JSONObject user) {
        JSONObject publisher = track.optJSONObject("publisher_metadata");
        String artist = publisher == null || publisher.isNull("artist") ? "" : publisher.optString("artist").trim();
        if (!artist.isEmpty()) return artist;
        return user == null ? "" : user.optString("username");
    }
}
