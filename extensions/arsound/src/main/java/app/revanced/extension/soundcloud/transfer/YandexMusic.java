package app.revanced.extension.soundcloud.transfer;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.requests.HttpCall;
import app.revanced.extension.soundcloud.transfer.TransferSource.NotAvailableException;
import app.revanced.extension.soundcloud.transfer.TransferSource.SignInExpiredException;

/**
 * Yandex Music's own API (the one its apps use): playlists, albums and likes as lists of tracks. Public collections
 * are read without an account; a private one needs the token of its owner ({@link YandexAccount}). Blocks: call it
 * off the main thread.
 */
final class YandexMusic {
    private static final String API = "https://api.music.yandex.net";
    /** Tracks asked for at once by their numbers. */
    private static final int TRACKS_PER_REQUEST = 200;
    private static final int MAX_PAGES = 100;

    /** The signed-in account. */
    static final class Account {
        final String uid;
        final String login;
        final String name;

        Account(String uid, String login, String name) {
            this.uid = uid;
            this.login = login;
            this.name = name;
        }
    }

    private YandexMusic() {
    }

    /** The title and tracks of what the link points at. @param token Null without an account. */
    static SourceCollection load(YandexLink link, String token) throws Exception {
        switch (link.kind) {
            case LIKES:
                return new SourceCollection(likesTitle(), likes(link.owner, token));
            case ALBUM: {
                JSONObject album = call("/albums/" + link.id + "/with-tracks", token, null);
                List<SourceTrack> tracks = new ArrayList<>();
                JSONArray volumes = album.optJSONArray("volumes");
                for (int v = 0; volumes != null && v < volumes.length(); v++) {
                    JSONArray volume = volumes.optJSONArray(v);
                    for (int i = 0; volume != null && i < volume.length(); i++) addTrack(tracks, volume.optJSONObject(i));
                }
                return new SourceCollection(album.optString("title", text("Альбом", "Album")), tracks);
            }
            default:
                return playlist(link, token);
        }
    }

    static String likesTitle() {
        return text("Мне нравится из Яндекс Музыки", "Liked on Yandex Music");
    }

    /** One decoded playlist page (pure Java so pagination policy is unit-tested without Android's org.json stub). */
    static final class PlaylistPage {
        final List<Object> slots;
        final int itemCount;
        final String pageSignature;

        PlaylistPage(List<Object> slots, int itemCount, String pageSignature) {
            this.slots = slots;
            this.itemCount = itemCount;
            this.pageSignature = pageSignature;
        }
    }

    /** Fetches a subsequent decoded playlist page during pagination. */
    interface PageFetcher {
        PlaylistPage fetch(int page, int perPage) throws Exception;
    }

    private static SourceCollection playlist(YandexLink link, String token) throws Exception {
        String path = link.owner == null ? "/playlist/" + link.id
                : "/users/" + encode(link.owner) + "/playlists/" + link.id;
        JSONObject playlist = call(path, token, null);
        PlaylistPage first = parsePage(playlist);
        JSONObject pager = playlist.optJSONObject("pager");
        int perPage = pager == null ? 0 : pager.optInt("perPage", 0);
        long pageTotal = pager == null ? 0 : pager.optLong("total", 0);
        int total = playlist.optInt("trackCount", 0);
        List<Object> slots = collectPlaylistSlots(first, total, pager != null, perPage, pageTotal,
                (page, size) -> parsePage(call(path + "?page=" + page + "&pageSize=" + size, token, null)),
                msg -> Logger.printInfo(() -> msg));
        List<String> bare = new ArrayList<>();
        for (Object slot : slots) if (slot instanceof String) bare.add((String) slot);
        List<SourceTrack> tracks = inOrder(slots, tracksById(bare, token, slots.size() > bare.size()));
        if (tracks.isEmpty() && total > 0) {
            throw new NotAvailableException("The playlist lists " + total + " tracks but gave none");
        }
        String title = playlist.optString("title", "");
        // The likes as a playlist ("/users/<login>/playlists/3") have the same name as the likes of SoundCloud.
        if ("3".equals(link.id) && link.owner != null) title = likesTitle();
        return new SourceCollection(title.isEmpty() ? text("Плейлист из Яндекс Музыки", "Yandex Music playlist") : title, tracks);
    }

    private static PlaylistPage parsePage(JSONObject json) {
        JSONArray items = json == null ? null : json.optJSONArray("tracks");
        List<Object> slots = new ArrayList<>();
        readItems(items, slots);
        int count = items == null ? 0 : items.length();
        String sig = items != null && count > 0 ? pageIds(items) : "";
        return new PlaylistPage(slots, count, sig);
    }

    /**
     * Collects the first page and any paged follow-ups of a Yandex Music playlist.
     * Yandex Music's declared {@code trackCount} / {@code pager.total} often includes removed or unavailable entries,
     * and pagination can stop early or repeat; every entry received is kept so the transfer still runs.
     */
    static List<Object> collectPlaylistSlots(PlaylistPage first, int total, boolean hasPager,
                                             int perPage, long pageTotal, PageFetcher nextPage,
                                             java.util.function.Consumer<String> log) throws Exception {
        List<Object> slots = new ArrayList<>(first.slots);
        long received = first.itemCount;
        if (hasPager) {
            if (pageTotal > received && perPage <= 0) {
                log.accept("Yandex Music playlist has invalid pagination (total=" + pageTotal
                        + ", received=" + received + "); continuing with received entries");
            }
            java.util.Set<String> seen = new java.util.HashSet<>();
            if (first.itemCount > 0 && !first.pageSignature.isEmpty()) seen.add(first.pageSignature);
            for (int page = 1; pageTotal > 0 && perPage > 0 && page <= (pageTotal - 1) / perPage; page++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Reading Yandex Music stopped");
                if (page >= MAX_PAGES) {
                    log.accept("Yandex Music playlist hit page budget (" + MAX_PAGES
                            + "); continuing with " + received + " entries");
                    break;
                }
                PlaylistPage next;
                try {
                    next = nextPage.fetch(page, perPage);
                } catch (java.io.InterruptedIOException | SignInExpiredException ex) {
                    throw ex;
                } catch (Exception ex) {
                    if (received == 0) throw ex;
                    log.accept("Yandex Music playlist page " + page + " failed (" + ex.getMessage()
                            + "); continuing with " + received + " entries");
                    break;
                }
                if (next == null || next.itemCount == 0) {
                    log.accept("Yandex Music playlist returned an empty page at page " + page
                            + "; continuing with " + received + " entries");
                    break;
                }
                if (!seen.add(next.pageSignature)) {
                    log.accept("Yandex Music playlist repeated a page at page " + page
                            + "; continuing with " + received + " entries");
                    break;
                }
                slots.addAll(next.slots);
                received += next.itemCount;
            }
            if (received > 0 && received < pageTotal) {
                log.accept("Yandex Music playlist returned " + received + " of " + pageTotal
                        + " paged entries; continuing with received tracks");
            }
        }
        if (received > 0 && received < total) {
            log.accept("Yandex Music playlist returned " + received + " of " + total
                    + " declared entries; continuing with received tracks");
        }
        return slots;
    }

    private static String pageIds(JSONArray items) {
        StringBuilder ids = new StringBuilder();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            JSONObject track = item == null ? null : item.optJSONObject("track");
            String id = item == null ? "" : item.optString("id", "");
            ids.append(id.isEmpty() && track != null ? track.optString("id", "") : id).append('\n');
        }
        return ids.toString();
    }

    /**
     * Items of a playlist in their order: the track itself ({@link SourceTrack}), or only its key (a String, see
     * {@link #trackKey}), which is asked for separately and takes this place then ({@link #inOrder}).
     */
    private static void readItems(JSONArray items, List<Object> slots) {
        List<SourceTrack> one = new ArrayList<>(1);
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            JSONObject track = item.optJSONObject("track");
            if (track != null) {
                one.clear();
                addTrack(one, track);
                slots.addAll(one);
            } else {
                slots.add(trackKey(item));
            }
        }
    }

    /**
     * The tracks in the order of the playlist: every key gives way to the track asked for by it. A key the service
     * gave no track for is left out. The tracks asked for by key were put after all the others before, so a playlist
     * that mixes both kinds of items came out in another order.
     *
     * @param slots Tracks and keys, as {@link #readItems} leaves them.
     * @param asked The tracks asked for by the keys.
     */
    static List<SourceTrack> inOrder(List<Object> slots, List<SourceTrack> asked) {
        java.util.Map<String, SourceTrack> byId = new java.util.HashMap<>();
        for (SourceTrack track : asked) byId.put(track.id, track);
        List<SourceTrack> tracks = new ArrayList<>();
        for (Object slot : slots) {
            if (slot instanceof SourceTrack) {
                tracks.add((SourceTrack) slot);
                continue;
            }
            // "id:albumId" or the id alone; a track is known by its id.
            String key = (String) slot;
            int colon = key.indexOf(':');
            SourceTrack track = byId.get(colon < 0 ? key : key.substring(0, colon));
            if (track != null) tracks.add(track);
        }
        return tracks;
    }

    /** The likes of a person: only numbers in the list, the tracks are asked for by them. */
    private static List<SourceTrack> likes(String owner, String token) throws Exception {
        JSONObject result = call("/users/" + encode(owner) + "/likes/tracks", token, null);
        JSONObject library = result.optJSONObject("library");
        JSONArray items = library == null ? null : library.optJSONArray("tracks");
        List<String> keys = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null) keys.add(trackKey(item));
        }
        if (keys.isEmpty()) {
            // A closed profile shows an empty list to everyone else.
            throw new NotAvailableException(token == null ? "No public likes" : "No likes");
        }
        return tracksById(keys, token, false);
    }

    /** "id:albumId", or the id alone, as {@code /tracks} takes them. */
    private static String trackKey(JSONObject item) {
        String id = item.optString("id");
        String album = item.optString("albumId", "");
        return album.isEmpty() ? id : id + ":" + album;
    }

    /** The tracks for their numbers, in the same order. Keeps received batches if a later batch fails. */
    private static List<SourceTrack> tracksById(List<String> keys, String token, boolean hasInlineTracks) throws Exception {
        List<SourceTrack> tracks = new ArrayList<>();
        Exception batchFailure = null;
        for (int start = 0; start < keys.size(); start += TRACKS_PER_REQUEST) {
            List<String> part = keys.subList(start, Math.min(keys.size(), start + TRACKS_PER_REQUEST));
            String body = "track-ids=" + encode(String.join(",", part)) + "&with-positions=false";
            try {
                JSONArray found = callArray("/tracks", token, body);
                for (int i = 0; i < found.length(); i++) addTrack(tracks, found.optJSONObject(i));
            } catch (java.io.InterruptedIOException | SignInExpiredException ex) {
                throw ex;
            } catch (Exception ex) {
                batchFailure = ex;
                final int batchStart = start;
                Logger.printInfo(() -> "Yandex Music /tracks batch at " + batchStart + " failed (" + ex.getMessage()
                        + "); keeping remaining tracks");
            }
        }
        if (tracks.isEmpty() && !hasInlineTracks && batchFailure != null) {
            throw batchFailure;
        }
        return tracks;
    }

    private static void addTrack(List<SourceTrack> tracks, JSONObject track) {
        if (track == null) return;
        String title = track.optString("title", "").trim();
        if (title.isEmpty()) return;
        List<String> artists = new ArrayList<>();
        JSONArray names = track.optJSONArray("artists");
        for (int i = 0; names != null && i < names.length(); i++) {
            JSONObject artist = names.optJSONObject(i);
            String name = artist == null ? "" : artist.optString("name", "").trim();
            if (!name.isEmpty()) artists.add(name);
        }
        String version = track.isNull("version") ? null : track.optString("version", null);
        tracks.add(new SourceTrack(track.optString("id"), artists, title, version, track.optLong("durationMs", 0)));
    }

    /** Who the token belongs to. */
    static Account account(String token) throws Exception {
        JSONObject status = call("/account/status", token, null);
        JSONObject account = status.optJSONObject("account");
        if (account == null || !account.has("uid")) throw new SignInExpiredException("Yandex token expired");
        String login = account.optString("login", "");
        String name = account.optString("displayName", account.optString("fullName", login));
        return new Account(account.optString("uid"), login, name.isEmpty() ? login : name);
    }

    /** The likes and the playlists of the account, likes first. */
    static List<SourceList> library(String token, Account account) throws Exception {
        List<SourceList> entries = new ArrayList<>();
        JSONObject likes = call("/users/" + account.uid + "/likes/tracks", token, null);
        JSONObject library = likes.optJSONObject("library");
        JSONArray liked = library == null ? null : library.optJSONArray("tracks");
        entries.add(new SourceList(new YandexLink(YandexLink.Kind.LIKES, account.uid, null),
                text("Мне нравится", "Liked tracks"), liked == null ? 0 : liked.length(), true));
        JSONArray playlists = callArray("/users/" + account.uid + "/playlists/list", token, null);
        for (int i = 0; i < playlists.length(); i++) {
            JSONObject playlist = playlists.optJSONObject(i);
            if (playlist == null) continue;
            entries.add(new SourceList(new YandexLink(YandexLink.Kind.PLAYLIST, account.uid,
                    String.valueOf(playlist.optLong("kind"))), playlist.optString("title"), playlist.optInt("trackCount"),
                    false));
        }
        return entries;
    }

    private static JSONObject call(String path, String token, String form) throws Exception {
        Object result = new JSONObject(request(path, token, form)).opt("result");
        if (!(result instanceof JSONObject)) throw new NotAvailableException("No result for " + path);
        return (JSONObject) result;
    }

    private static JSONArray callArray(String path, String token, String form) throws Exception {
        Object result = new JSONObject(request(path, token, form)).opt("result");
        if (!(result instanceof JSONArray)) throw new NotAvailableException("No list for " + path);
        return (JSONArray) result;
    }

    /** The body of a 200 answer. @param form A form to post, null for a GET. */
    private static String request(String path, String token, String form) throws IOException {
        IOException failure = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            // "Stop" works between the requests: a long list is read in dozens of them, and a request ignores it.
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Transfer stopped");
            if (attempt > 0) pause(attempt * 1_500L);
            try {
                Map<String, String> headers = new HashMap<>();
                headers.put("Accept", "application/json");
                headers.put("Accept-Language", text("ru", "en"));
                if (token != null) headers.put("Authorization", "OAuth " + token);
                if (form != null) headers.put("Content-Type", "application/x-www-form-urlencoded");
                // The shared request: timeouts, headers, the bounded body and the connection closed on every path.
                HttpCall.Answer answer = HttpCall.send(API + path, form == null ? "GET" : "POST", headers,
                        form == null ? null : form.getBytes(StandardCharsets.UTF_8), 10_000, 20_000, true);
                if (answer.code == 200) return answer.body;
                if (answer.code == 401 && token != null) throw new SignInExpiredException("Yandex token expired");
                if (answer.code == 400 || answer.code == 403 || answer.code == 404 || answer.code == 401) {
                    throw new NotAvailableException("Yandex Music answered HTTP " + answer.code + " for " + path);
                }
                failure = new IOException("Yandex Music answered HTTP " + answer.code + " for " + path);
            } catch (NotAvailableException | SignInExpiredException ex) {
                throw ex;
            } catch (IOException ex) {
                failure = ex;
            }
        }
        throw failure;
    }

    private static void pause(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("Stopped");
        }
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException ex) {
            return value;
        }
    }
}
