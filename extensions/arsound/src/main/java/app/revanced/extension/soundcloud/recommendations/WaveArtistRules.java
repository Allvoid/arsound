package app.revanced.extension.soundcloud.recommendations;

import android.app.Dialog;

import org.json.JSONObject;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.settings.Settings;

/**
 * Manual artist rules of My Wave: an artist the person banned is never offered and never seeds the wave, an artist
 * they boosted comes first and may have one more track in a batch. Kept in the settings of the phone, apart from "Not
 * for me" (which is per track). The menu row is {@link WaveArtistMenuRow}.
 */
public final class WaveArtistRules {
    private static final String KEY_BANNED = "wave_artists_banned";
    private static final String KEY_BOOSTED = "wave_artists_boosted";

    private WaveArtistRules() {
    }

    /** Normalized artist key to the name shown to the person; the newest last. */
    public static synchronized Map<String, String> banned() {
        return load(KEY_BANNED);
    }

    public static synchronized Map<String, String> boosted() {
        return load(KEY_BOOSTED);
    }

    public static int bannedCount() {
        return banned().size();
    }

    public static int boostedCount() {
        return boosted().size();
    }

    public static boolean isBanned(String artistKey) {
        String key = keyOf(artistKey);
        return !key.isEmpty() && banned().containsKey(key);
    }

    public static boolean isBoosted(String artistKey) {
        String key = keyOf(artistKey);
        return !key.isEmpty() && boosted().containsKey(key);
    }

    /** Bans the artist in My Wave; it is taken off the boosted list. */
    public static synchronized void ban(String artistKey, String displayName) {
        String key = normalizeKey(artistKey, displayName);
        if (key.isEmpty()) return;
        Map<String, String> banned = load(KEY_BANNED);
        banned.put(key, display(displayName, key));
        save(KEY_BANNED, banned);
        Map<String, String> boosted = load(KEY_BOOSTED);
        if (boosted.remove(key) != null) save(KEY_BOOSTED, boosted);
        MyWave.onArtistBanned(key);
    }

    /** Boosts the artist in My Wave; it is taken off the banned list. */
    public static synchronized void boost(String artistKey, String displayName) {
        String key = normalizeKey(artistKey, displayName);
        if (key.isEmpty()) return;
        Map<String, String> boosted = load(KEY_BOOSTED);
        boosted.put(key, display(displayName, key));
        save(KEY_BOOSTED, boosted);
        Map<String, String> banned = load(KEY_BANNED);
        if (banned.remove(key) != null) save(KEY_BANNED, banned);
        MyWave.onFiltersChanged();
    }

    public static synchronized void unban(String artistKey) {
        String key = keyOf(artistKey);
        if (key.isEmpty()) return;
        Map<String, String> banned = load(KEY_BANNED);
        if (banned.remove(key) != null) save(KEY_BANNED, banned);
        MyWave.onFiltersChanged();
    }

    public static synchronized void unboost(String artistKey) {
        String key = keyOf(artistKey);
        if (key.isEmpty()) return;
        Map<String, String> boosted = load(KEY_BOOSTED);
        if (boosted.remove(key) != null) save(KEY_BOOSTED, boosted);
        MyWave.onFiltersChanged();
    }

    public static synchronized void unbanDisplay(String displayName) {
        String key = normalizeKey("", displayName);
        if (!key.isEmpty()) unban(key);
    }

    public static synchronized void unboostDisplay(String displayName) {
        String key = normalizeKey("", displayName);
        if (!key.isEmpty()) unboost(key);
    }

    public static synchronized void clear() {
        save(KEY_BANNED, new LinkedHashMap<>());
        save(KEY_BOOSTED, new LinkedHashMap<>());
        MyWave.onFiltersChanged();
    }

    /** Keys of the banned artists for the wave builder. */
    static Set<String> bannedKeys() {
        return Collections.unmodifiableSet(banned().keySet());
    }

    static Set<String> boostedKeys() {
        return Collections.unmodifiableSet(boosted().keySet());
    }

    /** Adds the "artist in My Wave" row to the track menu. */
    public static void addTrackMenuRow(Dialog dialog, Object trackUrn) {
        WaveArtistMenuRow.add(dialog, trackUrn);
    }

    private static String normalizeKey(String artistKey, String displayName) {
        String key = keyOf(artistKey);
        if (key.isEmpty() && displayName != null) key = SongNames.artistKey(displayName);
        return key == null ? "" : key;
    }

    private static String keyOf(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        String key = SongNames.artistKey(value.trim());
        return key == null ? "" : key;
    }

    private static String display(String displayName, String fallback) {
        if (displayName == null) return fallback;
        String clean = displayName.replace('\n', ' ').replace('\r', ' ').trim();
        return clean.isEmpty() ? fallback : clean;
    }

    private static Map<String, String> load(String key) {
        Map<String, String> result = new LinkedHashMap<>();
        try {
            JSONObject object = new JSONObject(Settings.getString(key, "{}"));
            for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
                String artist = keys.next();
                result.put(artist, object.optString(artist, artist));
            }
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: artist rules were not read: " + ex);
        }
        return result;
    }

    private static void save(String key, Map<String, String> values) {
        try {
            JSONObject object = new JSONObject();
            for (Map.Entry<String, String> entry : values.entrySet()) object.put(entry.getKey(), entry.getValue());
            Settings.putString(key, object.toString());
        } catch (Exception ex) {
            Logger.printInfo(() -> "My Wave: artist rules were not kept: " + ex);
        }
    }
}
