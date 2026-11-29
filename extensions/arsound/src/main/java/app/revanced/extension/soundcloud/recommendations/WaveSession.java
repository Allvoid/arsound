package app.revanced.extension.soundcloud.recommendations;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;

/**
 * The last wave kept on the phone: its tracks in their order, the one that played last, and the titles, uploaders and
 * cover addresses found for them. The "My Wave" tab shows them after the app was closed, without asking anything again.
 * Only the newest {@link #KEEP} tracks are kept. Written in the background ({@code apply}); read once.
 */
final class WaveSession {
    private static final String PREFERENCES_NAME = "arsound_wave_session";
    /** "tracks_v2": the first kept the uploader where the player shows the artist; those are read again. */
    private static final String QUEUE = "queue", CURRENT = "current", TRACKS = "tracks_v2";
    /** The title and length (and optional artist) of the kept tracks: {@code urn: [title, length in ms, artist]}, for the song checks of a restored wave. */
    private static final String SONGS = "songs_v1";
    /** Recently queued wave tracks across sessions, so restarting or refreshing the wave does not repeat the same songs. */
    private static final String RECENT = "recent_v1";
    /** How many tracks of the last wave are kept, the newest ones. */
    static final int KEEP = 60;
    /** How many recent wave tracks are remembered across waves/restarts. */
    static final int RECENT_KEEP = 200;

    private WaveSession() {
    }

    private static SharedPreferences preferences() {
        Context context = Utils.getContext();
        return context == null ? null : context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    /** The tracks of the last wave, the oldest first. */
    static List<String> queue() {
        List<String> queue = new ArrayList<>();
        try {
            SharedPreferences preferences = preferences();
            if (preferences == null) return queue;
            JSONArray array = new JSONArray(preferences.getString(QUEUE, "[]"));
            for (int i = 0; i < array.length(); i++) queue.add(array.getString(i));
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: the last wave was not read: " + ex);
        }
        return queue;
    }

    /** The track of the last wave that played last, or null. */
    static String current() {
        SharedPreferences preferences = preferences();
        return preferences == null ? null : preferences.getString(CURRENT, null);
    }

    /**
     * Keeps the wave's tracks (the newest {@link #KEEP}), the one playing, and the title and length of those tracks as
     * they are known now, so that a song is recognised after a restart as it was before.
     */
    static void save(List<String> queue, String current) {
        save(queue, current, null);
    }

    /**
     * Keeps the wave's tracks (the newest {@link #KEEP}), the one playing, the recent cross-wave history, and the
     * title/length/artist of those tracks as they are known now, so that a song is recognised after a restart.
     */
    static void save(List<String> queue, String current, List<String> recent) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return;
        List<String> kept = queue.subList(Math.max(0, queue.size() - KEEP), queue.size());
        List<String> keptRecent = recent == null ? null
                : recent.subList(Math.max(0, recent.size() - RECENT_KEEP), recent.size());
        JSONObject songs = new JSONObject();
        try {
            for (String urn : kept) putSong(songs, urn);
            if (keptRecent != null) {
                for (String urn : keptRecent) putSong(songs, urn);
            }
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: the song lengths were not kept: " + ex);
        }
        SharedPreferences.Editor editor = preferences.edit()
                .putString(QUEUE, new JSONArray(kept).toString())
                .putString(CURRENT, current)
                .putString(SONGS, songs.toString());
        if (keptRecent != null) {
            editor.putString(RECENT, new JSONArray(keptRecent).toString());
        }
        editor.apply();
    }

    private static void putSong(JSONObject songs, String urn) throws Exception {
        if (songs.has(urn)) return;
        SongRef song = KnownTracks.get(urn);
        if (song != null && song.title != null) {
            JSONArray parts = new JSONArray().put(song.title).put(song.durationMs);
            if (song.artist != null && !song.artist.isEmpty()) parts.put(song.artist);
            songs.put(urn, parts);
        }
    }

    /** Recently queued wave tracks across sessions, oldest first. */
    static List<String> recent() {
        List<String> recent = new ArrayList<>();
        try {
            SharedPreferences preferences = preferences();
            if (preferences == null) return recent;
            JSONArray array = new JSONArray(preferences.getString(RECENT, "[]"));
            for (int i = 0; i < array.length(); i++) recent.add(array.getString(i));
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: the recent wave history was not read: " + ex);
        }
        return recent;
    }

    /** The title, length and optional artist of the tracks of the last wave, by urn, as they were when it was kept. */
    static Map<String, SongRef> songs() {
        Map<String, SongRef> songs = new HashMap<>();
        try {
            SharedPreferences preferences = preferences();
            if (preferences == null) return songs;
            JSONObject object = new JSONObject(preferences.getString(SONGS, "{}"));
            for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
                String urn = keys.next();
                JSONArray parts = object.getJSONArray(urn);
                String artist = parts.length() >= 3 ? parts.optString(2, "") : "";
                songs.put(urn, new SongRef(parts.getString(0), parts.getLong(1), artist));
            }
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: the song lengths were not read: " + ex);
        }
        return songs;
    }

    /** Whether every one of the tracks is kept with its artist (in the current form). */
    static boolean tracksCover(List<String> urns) {
        return tracks().keySet().containsAll(urns);
    }

    /** Title, artist and cover address of the tracks found before, by urn. */
    static Map<String, String[]> tracks() {
        return read(TRACKS);
    }

    /**
     * The tracks the first version of the list kept, with the uploader in place of the artist: shown while the phone
     * cannot ask for the artist, never written again.
     */
    static Map<String, String[]> oldTracks() {
        return read("tracks");
    }

    private static Map<String, String[]> read(String key) {
        Map<String, String[]> tracks = new HashMap<>();
        try {
            SharedPreferences preferences = preferences();
            if (preferences == null) return tracks;
            JSONObject object = new JSONObject(preferences.getString(key, "{}"));
            for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
                String urn = keys.next();
                JSONArray parts = object.getJSONArray(urn);
                tracks.put(urn, new String[]{parts.optString(0), parts.optString(1), parts.isNull(2) ? null : parts.optString(2)});
            }
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: the known tracks were not read: " + ex);
        }
        return tracks;
    }

    /**
     * Adds the tracks found to those known; only the tracks of {@code keepFor} (the wave's) stay, so the file does not
     * grow with every wave.
     */
    static synchronized void putTracks(Map<String, String[]> found, List<String> keepFor) {
        SharedPreferences preferences = preferences();
        if (preferences == null || found.isEmpty()) return;
        Map<String, String[]> all = tracks();
        all.putAll(found);
        try {
            JSONObject object = new JSONObject();
            // The newest ones, as many as the queue keeps (see save): the wave of a long evening is hundreds of
            // tracks, and all of them were written here every time a title was found.
            for (String urn : keepFor.subList(Math.max(0, keepFor.size() - KEEP), keepFor.size())) {
                String[] track = all.get(urn);
                if (track == null) continue;
                JSONArray parts = new JSONArray();
                for (String part : track) parts.put(part == null ? JSONObject.NULL : part);
                object.put(urn, parts);
            }
            preferences.edit().putString(TRACKS, object.toString()).apply();
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: the known tracks were not kept: " + ex);
        }
    }
}
