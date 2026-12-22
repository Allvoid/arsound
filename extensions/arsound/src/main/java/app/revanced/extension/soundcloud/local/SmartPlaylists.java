package app.revanced.extension.soundcloud.local;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.player.ListeningStats;

/**
 * Smart playlists on this phone. Each one is a local playlist row whose tracks are worked out when the playlist is
 * read: the imported files are matched by a {@link SmartPlaylistRule} against their tags and the listening history.
 * Four built-in rules are always available; the user can add rules of their own (genre, years, bit rate, lossless,
 * recently added, most played, not played for N days).
 */
public final class SmartPlaylists {
    private static final String PREFERENCES = "arsound_smart_playlists";
    private static final String RULES = "rules";
    private static final String HIDDEN = "hidden";
    private static final long BASE = 900_000_000_000_001L;
    private static final long BUILTIN_OFFSET = 10;
    private static final long CUSTOM_OFFSET = 20;
    private static final long LAST_OFFSET = 998;

    /** One smart playlist that exists or existed: its urn, whether it is built in, and its rule. */
    public static final class Definition {
        public final String urn;
        public final boolean builtin;
        public final SmartPlaylistRule rule;

        Definition(String urn, boolean builtin, SmartPlaylistRule rule) {
            this.urn = urn;
            this.builtin = builtin;
            this.rule = rule;
        }
    }

    private SmartPlaylists() {
    }

    public static String urnOf(long offset) {
        return "soundcloud:playlists:" + (BASE + offset);
    }

    /** All numbers from the first built-in to the end of the range are local and never reach the server. */
    public static boolean isReserved(Object urn) {
        long offset = offsetOf(String.valueOf(urn));
        return offset >= BUILTIN_OFFSET && offset <= LAST_OFFSET;
    }

    private static long offsetOf(String urn) {
        if (urn == null || !urn.startsWith("soundcloud:playlists:")) return -1;
        try {
            return Long.parseLong(urn.substring(urn.lastIndexOf(':') + 1)) - BASE;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static Map<Long, SmartPlaylistRule> builtins() {
        Map<Long, SmartPlaylistRule> map = new LinkedHashMap<>();
        map.put(10L, new SmartPlaylistRule(text("Недавно добавленные", "Recently added"),
                "", 0, 0, 0, false, 30, false, 0, 100, SmartPlaylistRule.Sort.ADDED));
        map.put(11L, new SmartPlaylistRule(text("Часто прослушиваемые", "Most played"),
                "", 0, 0, 0, false, 0, true, 0, 100, SmartPlaylistRule.Sort.PLAYS));
        map.put(12L, new SmartPlaylistRule(text("Без потерь", "Lossless"),
                "", 0, 0, 0, true, 0, false, 0, 500, SmartPlaylistRule.Sort.TITLE));
        map.put(13L, new SmartPlaylistRule(text("Давно не слушали", "Not played recently"),
                "", 0, 0, 0, false, 0, false, 30, 100, SmartPlaylistRule.Sort.LAST_PLAYED));
        return map;
    }

    private static SharedPreferences preferences() {
        return LocalPrefs.open(PREFERENCES);
    }

    private static synchronized Map<Long, SmartPlaylistRule> customRules() {
        Map<Long, SmartPlaylistRule> result = new LinkedHashMap<>();
        SharedPreferences preferences = preferences();
        if (preferences == null) return result;
        try {
            JSONArray array = new JSONArray(preferences.getString(RULES, "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                long offset = item.getLong("offset");
                if (offset < CUSTOM_OFFSET || offset > LAST_OFFSET) continue;
                result.put(offset, SmartPlaylistRule.fromJson(item.getJSONObject("rule")));
            }
        } catch (Exception ex) {
            Logger.printException(() -> "Could not read smart playlists", ex);
        }
        return result;
    }

    private static synchronized void saveCustom(Map<Long, SmartPlaylistRule> rules) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return;
        try {
            JSONArray array = new JSONArray();
            for (Map.Entry<Long, SmartPlaylistRule> entry : rules.entrySet()) {
                array.put(new JSONObject().put("offset", entry.getKey()).put("rule", entry.getValue().toJson()));
            }
            preferences.edit().putString(RULES, array.toString()).apply();
        } catch (Exception ex) {
            Logger.printException(() -> "Could not save smart playlists", ex);
        }
    }

    private static synchronized Set<String> hidden() {
        Set<String> result = new HashSet<>();
        SharedPreferences preferences = preferences();
        if (preferences != null) result.addAll(preferences.getStringSet(HIDDEN, Collections.emptySet()));
        return result;
    }

    private static synchronized void hide(String urn) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return;
        Set<String> hidden = hidden();
        hidden.add(urn);
        preferences.edit().putStringSet(HIDDEN, hidden).apply();
    }

    private static synchronized void unhide(String urn) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return;
        Set<String> hidden = hidden();
        if (hidden.remove(urn)) preferences.edit().putStringSet(HIDDEN, hidden).apply();
    }

    /** A custom playlist removed by the user stays out of the library. */
    public static boolean isHidden(Object urn) {
        return hidden().contains(String.valueOf(urn));
    }

    public static Definition definitionFor(String urn) {
        long offset = offsetOf(urn);
        if (offset < BUILTIN_OFFSET || offset > LAST_OFFSET) return null;
        SmartPlaylistRule builtin = builtins().get(offset);
        if (builtin != null) return new Definition(urn, true, builtin);
        SmartPlaylistRule custom = customRules().get(offset);
        if (custom == null) return null;
        return new Definition(urn, false, custom);
    }

    /** Every defined playlist that is not hidden, built-ins first and then custom rules. */
    public static List<Definition> definitions() {
        Set<String> hidden = hidden();
        List<Definition> result = new ArrayList<>();
        for (Map.Entry<Long, SmartPlaylistRule> entry : builtins().entrySet()) {
            String urn = urnOf(entry.getKey());
            if (!hidden.contains(urn)) result.add(new Definition(urn, true, entry.getValue()));
        }
        for (Map.Entry<Long, SmartPlaylistRule> entry : customRules().entrySet()) {
            String urn = urnOf(entry.getKey());
            if (!hidden.contains(urn)) result.add(new Definition(urn, false, entry.getValue()));
        }
        return result;
    }

    /** Adds a custom rule and makes its playlist row. */
    public static String addCustom(SmartPlaylistRule rule) {
        long offset = -1;
        synchronized (SmartPlaylists.class) {
            Map<Long, SmartPlaylistRule> rules = customRules();
            Set<Long> used = new HashSet<>(rules.keySet());
            for (String hiddenUrn : hidden()) used.add(offsetOf(hiddenUrn));
            for (long candidate = CUSTOM_OFFSET; candidate <= LAST_OFFSET; candidate++) {
                if (!used.contains(candidate)) {
                    offset = candidate;
                    break;
                }
            }
            if (offset < 0) return null;
            rules.put(offset, rule);
            saveCustom(rules);
        }
        String urn = urnOf(offset);
        unhide(urn);
        ensureAsync(urn);
        return urn;
    }

    /** Removes a custom rule from the library; its row stays local and is never sent to the server. */
    public static void removeCustom(String urn) {
        long offset = offsetOf(urn);
        if (offset < CUSTOM_OFFSET || offset > LAST_OFFSET) return;
        synchronized (SmartPlaylists.class) {
            Map<Long, SmartPlaylistRule> rules = customRules();
            if (rules.remove(offset) != null) saveCustom(rules);
            hide(urn);
        }
        PlaylistChanges.playlistChanged(urn);
    }

    private static void ensureAsync(String urn) {
        Utils.runOnBackgroundThread(() -> {
            try {
                ensure(urn);
            } catch (Exception ex) {
                Logger.printInfo(() -> "Smart playlist " + urn + " will be made on the next start: " + ex);
            }
        });
    }

    /** Makes sure every smart playlist has its row on this phone. Runs on a background thread. */
    static void ensureAll() {
        for (Definition definition : definitions()) {
            try {
                ensure(definition.urn);
            } catch (Exception ex) {
                Logger.printInfo(() -> "Smart playlist " + definition.urn + " deferred: " + ex);
            }
        }
    }

    private static void ensure(String urn) throws Exception {
        Definition definition = definitionFor(urn);
        if (definition == null) return;
        String title = definition.rule.title.isEmpty()
                ? text("Умный плейлист", "Smart playlist") : definition.rule.title;
        LocalPlaylists.ensure(urn, title);
    }

    /** Tells open screens that smart playlists may have changed (new tags, an edited history). */
    static void refresh() {
        Utils.runOnMainThread(() -> {
            for (Definition definition : definitions()) PlaylistChanges.playlistChanged(definition.urn);
        });
    }

    /** The entries shown in a smart playlist, worked out fresh from the files and the listening statistics. */
    static List<String> entries(String urn) {
        Definition definition = definitionFor(urn);
        if (definition == null) return new ArrayList<>();
        Context context = Utils.getContext();
        if (context == null) return new ArrayList<>();
        List<File> files = LocalMusic.getFiles(context);
        List<ImportedQuery.Item> items = new ArrayList<>(files.size());
        Map<String, Integer> plays = new HashMap<>();
        Map<String, Long> lastPlay = new HashMap<>();
        Map<String, Integer> allPlays = ListeningStats.playCounts();
        Map<String, Long> allLast = ListeningStats.lastListens();
        for (File file : files) {
            String entry = "file:" + file.getPath();
            items.add(item(file, entry));
            String localUrn = localUrn(file);
            Integer count = allPlays.get(localUrn);
            if (count != null) plays.put(entry, count);
            Long last = allLast.get(localUrn);
            if (last != null) lastPlay.put(entry, last);
        }
        List<String> result = new ArrayList<>();
        for (ImportedQuery.Item item : definition.rule.select(items, plays, lastPlay, System.currentTimeMillis())) {
            result.add(String.valueOf(item.urn));
        }
        return result;
    }

    private static ImportedQuery.Item item(File file, String entry) {
        FileTags.Tags tags = FileTags.of(file);
        String name = file.getName();
        long addedMs = file.lastModified();
        if (tags == null) {
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            return new ImportedQuery.Item(entry, false, base, "", "", name, 0, 0, 0, FileTags.isLossless(file),
                    0, "", addedMs);
        }
        return new ImportedQuery.Item(entry, true, tags.title.isEmpty() ? name : tags.title, tags.artist, tags.album,
                name, tags.year, tags.track, tags.bitRate, FileTags.isLossless(file), tags.durationMs, tags.genre,
                addedMs);
    }

    private static String localUrn(File file) {
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(file.getPath().getBytes(StandardCharsets.UTF_8));
        return "sc-local:tracks:local_" + encoded;
    }
}
