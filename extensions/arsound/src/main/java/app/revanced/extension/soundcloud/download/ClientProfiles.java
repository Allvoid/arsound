package app.revanced.extension.soundcloud.download;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.network.RegionGuard;

/**
 * Asks the public SoundCloud API as other clients when the app itself is offered no stream.
 * <p>
 * The same track is often described differently for the web player than for the phone app: the web
 * player gets a progressive file where the app only gets HLS, or the other way round. The client id
 * of the web player is not hard-coded here, because it changes: it is read from the player script on
 * soundcloud.com, the way the site itself loads it, and kept for a day.
 * <p>
 * This only widens the search for tracks the user may already play in full: tracks the web player
 * calls a preview or a subscription track are refused here as well, and DRM streams are left alone.
 */
public final class ClientProfiles {
    private static final long CLIENT_ID_LIFETIME_MS = 24 * 60 * 60 * 1000L;
    private static final Pattern CLIENT_ID = Pattern.compile("client_id\\s*[:=]\\s*\"([A-Za-z0-9]{20,})\"");
    private static final Pattern SCRIPT = Pattern.compile("<script[^>]+src=\"(https://[^\"]+\\.js)\"");

    /** The user agents tried with the web client id, oldest player last. */
    private static final String[] USER_AGENTS = {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/126.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) "
                    + "Version/17.0 Safari/605.1.15",
    };

    /**
     * After a lookup that found no id the scripts are not downloaded again for this long: they are megabytes. Each
     * lookup in a row that finds none waits four times longer (5 minutes, 20, 80), up to
     * {@link #NOT_FOUND_BACKOFF_MAX_MS}: a site that has changed stays changed, and a transfer of hundreds of tracks
     * read all the scripts again every five minutes.
     */
    private static final long NOT_FOUND_BACKOFF_MS = 5 * 60 * 1000L;
    private static final long NOT_FOUND_BACKOFF_MAX_MS = 6 * 60 * 60 * 1000L;
    /** After the region guard stopped a lookup: short, the user may turn a VPN on. */
    private static final long BLOCKED_BACKOFF_MS = 5 * 1000L;
    /** After a lookup that failed on the network: shorter, as the network may be back soon. */
    private static final long ERROR_BACKOFF_MS = 60 * 1000L;
    /** An id that the API refused is only forgotten if it is older than this; a fresh one would be read again. */
    private static final long MIN_REJECTED_AGE_MS = 2 * 60 * 1000L;
    /** How much of a script is searched, so a broken server cannot stream without end. */
    private static final int MAX_SCRIPT_CHARS = 16 * 1024 * 1024;
    /** The end of the text kept between two reads, longer than the whole "client_id" match: it may be cut in half. */
    private static final int SCRIPT_OVERLAP_CHARS = 512;

    private static final Object CLIENT_ID_LOCK = new Object();
    /** The lookup of the client id under way, which the threads that need the id wait for; null when none runs. */
    private static java.util.concurrent.FutureTask<String> clientIdLookup;
    /** How long a thread waits for another one's lookup of the client id. */
    private static final long CLIENT_ID_WAIT_MS = 20_000;
    private static volatile String cachedClientId;
    private static volatile long cachedAt;
    /** No new lookup of the client id before this time. */
    private static volatile long nextLookupAt;
    /** Lookups in a row that read the site and found no id in it. */
    private static volatile int notFoundInRow;

    private ClientProfiles() {
    }

    /**
     * Asks other clients for a stream of the track.
     *
     * @return A source that can be downloaded, or null if no client offers one.
     */
    static TrackSource search(String trackId) throws java.io.IOException {
        String clientId = clientId();
        if (clientId == null) return null;

        TrackSource found = null;
        java.io.IOException transientError = null;
        for (String userAgent : USER_AGENTS) {
            try {
                String body = get("https://api-v2.soundcloud.com/tracks/" + trackId + "?client_id=" + clientId,
                        userAgent, clientId);
                if (body == null) continue;

                JSONObject track = new JSONObject(body);
                // The web player signs its stream requests with this token instead of an OAuth header.
                String authorization = track.optString("track_authorization");
                TrackSource source = DownloadTrackPatch.sourceOfTrack(trackId, track,
                        endpoint -> resolveStream(endpoint, clientId, authorization, userAgent));
                if (source.isDownloadable()) {
                    Logger.printInfo(() -> "Profile search found a stream for " + trackId);
                    return source.withTrack(track);
                }
                found = source;
            } catch (RegionGuard.BlockedException ex) {
                throw ex;
            } catch (java.io.IOException ex) {
                transientError = ex;
                Logger.printInfo(() -> "Profile search failed for " + trackId + ": " + ex);
                // A rate limit or server error is not specific to the User-Agent: stop hammering with the next one.
                break;
            } catch (Exception ex) {
                Logger.printInfo(() -> "Profile search failed for " + trackId + ": " + ex);
            }
        }
        if (found == null && transientError != null) throw transientError;
        return found;
    }

    /**
     * Resolves an unencrypted 30-second preview stream URL (progressive MP3 first, then HLS) for a snipped
     * Go/Go+ track via the public web API. SoundCloud's mobile stream selector may return a DRM URL that fails
     * with HTTP 404 without a subscription licence.
     */
    public static String resolvePreviewUrl(String trackId) {
        if (trackId == null || trackId.isEmpty()) return null;
        try {
            String clientId = clientId();
            if (clientId == null) return null;
            String userAgent = USER_AGENTS[0];
            String body = get("https://api-v2.soundcloud.com/tracks/" + trackId + "?client_id=" + clientId,
                    userAgent, clientId);
            if (body == null) return null;
            JSONObject track = new JSONObject(body);
            String authorization = track.optString("track_authorization");
            JSONObject media = track.optJSONObject("media");
            org.json.JSONArray transcodings = media == null ? null : media.optJSONArray("transcodings");
            if (transcodings == null) return null;

            String hlsEndpoint = null;
            String progressiveEndpoint = null;
            for (int i = 0; i < transcodings.length(); i++) {
                JSONObject t = transcodings.optJSONObject(i);
                if (t == null || !t.optBoolean("snipped")) continue;
                String endpoint = t.optString("url", "");
                if (endpoint.isEmpty()) continue;
                JSONObject format = t.optJSONObject("format");
                String protocol = format == null ? "" : format.optString("protocol", "");
                String mime = format == null ? "" : format.optString("mime_type", "");
                if ("progressive".equals(protocol) && mime.contains("mpeg")) {
                    progressiveEndpoint = endpoint;
                    break;
                } else if ("hls".equals(protocol) && hlsEndpoint == null) {
                    hlsEndpoint = endpoint;
                }
            }
            String chosen = progressiveEndpoint != null ? progressiveEndpoint : hlsEndpoint;
            if (chosen == null) return null;
            return resolveStream(chosen, clientId, authorization, userAgent);
        } catch (Exception ex) {
            Logger.printInfo(() -> "Preview stream lookup failed for " + trackId + ": " + ex);
            return null;
        }
    }

    /** Short-lived cache of verified playable stream URLs so preview playback starts immediately after verification. */
    private static final long PLAYABLE_CACHE_TTL_MS = 4 * 60 * 1000L;
    private static final int PLAYABLE_CACHE_MAX = 48;
    private static final java.util.LinkedHashMap<String, CachedStream> PLAYABLE_CACHE =
            new java.util.LinkedHashMap<>(16, 0.75f, true);

    private static final class CachedStream {
        final String url;
        final long savedAt;

        CachedStream(String url, long savedAt) {
            this.url = url;
            this.savedAt = savedAt;
        }
    }

    /** User-Agent used when resolving and playing preview streams. */
    public static String previewUserAgent() {
        return USER_AGENTS[0];
    }

    /** Drops a cached stream URL if MediaPlayer failed to play it so a retry can re-resolve cleanly. */
    public static void invalidatePlayableCache(String trackId) {
        if (trackId == null || trackId.isEmpty()) return;
        synchronized (PLAYABLE_CACHE) {
            PLAYABLE_CACHE.remove(trackId);
        }
    }

    /**
     * Verifies that {@code trackId} is a full, non-Go+, non-blocked, unencrypted track playable by Android's
     * MediaPlayer and returns its resolved stream URL. Returns {@code null} for Go+ ({@code SNIP}), blocked
     * ({@code BLOCK}), non-streamable, DRM-only, or Opus-only tracks so callers can skip to the next search result.
     */
    public static String resolveFullPlayableUrl(String trackId) {
        if (trackId == null || trackId.isEmpty()) return null;
        long now = System.currentTimeMillis();
        synchronized (PLAYABLE_CACHE) {
            CachedStream cached = PLAYABLE_CACHE.get(trackId);
            if (cached != null && now - cached.savedAt < PLAYABLE_CACHE_TTL_MS) {
                return cached.url;
            }
        }
        String resolved = resolvePlayableInternal(trackId, false);
        if (resolved != null && !resolved.isEmpty()) {
            synchronized (PLAYABLE_CACHE) {
                PLAYABLE_CACHE.put(trackId, new CachedStream(resolved, System.currentTimeMillis()));
                while (PLAYABLE_CACHE.size() > PLAYABLE_CACHE_MAX) {
                    String oldest = PLAYABLE_CACHE.keySet().iterator().next();
                    PLAYABLE_CACHE.remove(oldest);
                }
            }
        }
        return resolved;
    }

    /**
     * Resolves an unencrypted playable stream URL for a SoundCloud track. Blocks: call off the main thread.
     * Returns null on failure.
     */
    public static String resolvePlayableUrl(String trackId) {
        return resolveFullPlayableUrl(trackId);
    }

    private static String resolvePlayableInternal(String trackId, boolean allowSnip) {
        if (trackId == null || trackId.isEmpty()) return null;
        try {
            String clientId = clientId();
            if (clientId == null) return null;
            String userAgent = USER_AGENTS[0];
            String body = get("https://api-v2.soundcloud.com/tracks/" + trackId + "?client_id=" + clientId,
                    userAgent, clientId);
            if (body == null) return null;
            JSONObject track = new JSONObject(body);
            String policy = track.optString("policy", "");
            if ("BLOCK".equalsIgnoreCase(policy)) return null;
            if (!allowSnip && !"ALLOW".equalsIgnoreCase(policy) && !"MONETIZE".equalsIgnoreCase(policy)) {
                return null;
            }
            if (track.has("streamable") && !track.optBoolean("streamable", true)) return null;

            String authorization = track.optString("track_authorization");
            JSONObject media = track.optJSONObject("media");
            org.json.JSONArray transcodings = media == null ? null : media.optJSONArray("transcodings");
            if (transcodings == null || transcodings.length() == 0) return null;

            // Ordered by preview speed & Android compatibility: progressive MP3 -> HLS MP3 -> progressive other ->
            // HLS AAC (assembled locally into .m4a for MediaPlayer) -> plain AES-CTR/128 HLS (verified non-DRM).
            // Skip Opus/Ogg HLS streams that Android MediaMuxer/MediaPlayer cannot remux or play cleanly.
            String fullProgressiveMp3 = null;
            String fullHlsMp3 = null;
            String fullProgressiveOther = null;
            String fullHlsAac = null;
            String fullHlsEncrypted = null;
            String snipProgressiveMp3 = null;
            String snipHlsMp3 = null;
            for (int i = 0; i < transcodings.length(); i++) {
                JSONObject t = transcodings.optJSONObject(i);
                if (t == null) continue;
                String endpoint = t.optString("url", "");
                if (endpoint.isEmpty()) continue;
                JSONObject format = t.optJSONObject("format");
                String protocol = format == null ? "" : format.optString("protocol", "").toLowerCase(java.util.Locale.ROOT);
                String mime = format == null ? "" : format.optString("mime_type", "").toLowerCase(java.util.Locale.ROOT);
                if (mime.contains("ogg") || mime.contains("opus")) continue;

                boolean encrypted = protocol.contains("encrypted") || mime.contains("encrypted") || endpoint.contains("encrypted");
                boolean snipped = t.optBoolean("snipped");
                if (!snipped) {
                    if (encrypted) {
                        if (protocol.contains("hls") && fullHlsEncrypted == null) {
                            fullHlsEncrypted = endpoint;
                        }
                    } else if ("progressive".equals(protocol) && mime.contains("mpeg") && fullProgressiveMp3 == null) {
                        fullProgressiveMp3 = endpoint;
                    } else if ("hls".equals(protocol) && mime.contains("mpeg") && fullHlsMp3 == null) {
                        fullHlsMp3 = endpoint;
                    } else if ("progressive".equals(protocol) && fullProgressiveOther == null) {
                        fullProgressiveOther = endpoint;
                    } else if ("hls".equals(protocol) && fullHlsAac == null) {
                        fullHlsAac = endpoint;
                    }
                } else if (allowSnip && !encrypted) {
                    if ("progressive".equals(protocol) && mime.contains("mpeg") && snipProgressiveMp3 == null) {
                        snipProgressiveMp3 = endpoint;
                    } else if ("hls".equals(protocol) && mime.contains("mpeg") && snipHlsMp3 == null) {
                        snipHlsMp3 = endpoint;
                    }
                }
            }
            String[] candidates = allowSnip
                    ? new String[]{fullProgressiveMp3, fullHlsMp3, fullProgressiveOther, fullHlsAac, fullHlsEncrypted, snipProgressiveMp3, snipHlsMp3}
                    : new String[]{fullProgressiveMp3, fullHlsMp3, fullProgressiveOther, fullHlsAac, fullHlsEncrypted};
            for (String endpoint : candidates) {
                if (endpoint == null) continue;
                String url = resolveStream(endpoint, clientId, authorization, userAgent);
                if (url == null || !url.startsWith("http")) continue;
                if (isHlsUrl(url) && !HlsDownloader.isPlayableHls(url)) {
                    Logger.printInfo(() -> "Skipping DRM/unreadable HLS stream for " + trackId);
                    continue;
                }
                return url;
            }
            return null;
        } catch (Exception ex) {
            Logger.printInfo(() -> "Playable stream lookup failed for " + trackId + ": " + ex);
            return null;
        }
    }

    /** True if a resolved SoundCloud stream URL points to an HLS playlist (.m3u8). */
    public static boolean isHlsUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        return lower.contains(".m3u8") || lower.contains("/playlist");
    }

    /** A track found by the web search. */
    public static final class FoundTrack {
        public final String id;
        public final String title;
        public final String user;
        /** ALLOW, MONETIZE, SNIP (preview only) or BLOCK. */
        public final String policy;
        /** Full length in milliseconds, 0 if the search did not say. */
        public final long duration;

        public FoundTrack(String id, String title, String user, String policy, long duration) {
            this.id = id;
            this.title = title;
            this.user = user;
            this.policy = policy;
            this.duration = duration;
        }

        /** Playable in full, not just a preview. */
        public boolean isFull() {
            return "ALLOW".equals(policy) || "MONETIZE".equals(policy);
        }
    }

    /** Searches SoundCloud tracks the way the web site does. Blocks: call it off the main thread. */
    public static List<FoundTrack> searchTracks(String query) throws Exception {
        String clientId = clientId();
        if (clientId == null) throw new java.io.IOException("No web client id");
        String body = get("https://api-v2.soundcloud.com/search/tracks?limit=20&q="
                + java.net.URLEncoder.encode(query, "UTF-8") + "&client_id=" + clientId, USER_AGENTS[0], clientId);
        if (body == null) throw new java.io.IOException("SoundCloud search failed");
        org.json.JSONArray collection = new JSONObject(body).optJSONArray("collection");
        List<FoundTrack> tracks = new ArrayList<>();
        for (int i = 0; collection != null && i < collection.length(); i++) {
            JSONObject track = collection.getJSONObject(i);
            JSONObject user = track.optJSONObject("user");
            tracks.add(new FoundTrack(String.valueOf(track.optLong("id")), track.optString("title"),
                    user == null ? "" : user.optString("username"), track.optString("policy"),
                    track.optLong("full_duration", track.optLong("duration"))));
        }
        return tracks;
    }

    /** Asks the web player's endpoint for the file or playlist behind a transcoding. */
    private static String resolveStream(String endpoint, String clientId, String authorization, String userAgent)
            throws Exception {
        if (endpoint == null || endpoint.isEmpty()) return null;
        String url = StreamEndpoint.authorized(endpoint, authorization);
        url += (url.contains("?") ? "&" : "?") + "client_id=" + clientId;

        String body = get(url, userAgent);
        if (body == null) return null;
        String streamUrl = new JSONObject(body).optString("url");
        return streamUrl.isEmpty() ? null : streamUrl;
    }

    private static boolean isFresh(String clientId) {
        return clientId != null && System.currentTimeMillis() - cachedAt < CLIENT_ID_LIFETIME_MS;
    }

    /**
     * The client id of the web player, read from its script and kept for a day.
     * Returns the old id, or null, if a new one cannot be had right now.
     */
    private static String clientId() {
        String cached = cachedClientId;
        if (isFresh(cached) || System.currentTimeMillis() < nextLookupAt) return cached;

        // One thread reads the scripts while the others wait for its answer, instead of each downloading them. The lock
        // is held only to pick that thread: the others wait for the answer with a time limit, not for the network.
        java.util.concurrent.FutureTask<String> task;
        boolean mine = false;
        synchronized (CLIENT_ID_LOCK) {
            cached = cachedClientId;
            if (isFresh(cached) || System.currentTimeMillis() < nextLookupAt) return cached;
            if (clientIdLookup == null) {
                clientIdLookup = new java.util.concurrent.FutureTask<>(ClientProfiles::lookUpClientId);
                mine = true;
            }
            task = clientIdLookup;
        }
        if (mine) {
            try {
                task.run();
            } finally {
                synchronized (CLIENT_ID_LOCK) {
                    if (clientIdLookup == task) clientIdLookup = null;
                }
            }
        }
        try {
            String found = task.get(CLIENT_ID_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            return found != null ? found : cachedClientId;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return cachedClientId;
        } catch (Exception ex) {
            // Still reading after the time limit, or failed: the id there is, if any.
            return cachedClientId;
        }
    }

    /** Reads the client id from the site; run by one thread at a time (see {@link #clientId}). */
    private static String lookUpClientId() {
        String cached = cachedClientId;
        long backoff = ERROR_BACKOFF_MS;
        try {
            String found = readClientId();
            if (found != null) {
                cachedClientId = found;
                cachedAt = System.currentTimeMillis();
                nextLookupAt = 0;
                notFoundInRow = 0;
                Logger.printInfo(() -> "Web client id found");
                return found;
            }
            backoff = Math.min(NOT_FOUND_BACKOFF_MAX_MS, NOT_FOUND_BACKOFF_MS << (2 * Math.min(notFoundInRow, 4)));
            notFoundInRow++;
        } catch (RegionGuard.BlockedException ex) {
            // Nothing was sent, and the user may switch a VPN on at any moment: tried again soon, but the threads
            // waiting for this lookup do not each sit out the guard's pause.
            Logger.printInfo(() -> "Could not read the web client id: " + ex);
            nextLookupAt = System.currentTimeMillis() + BLOCKED_BACKOFF_MS;
            return cached;
        } catch (Exception ex) {
            Logger.printInfo(() -> "Could not read the web client id: " + ex);
        }
        nextLookupAt = System.currentTimeMillis() + backoff;
        return cached;
    }

    /**
     * Reads the home page and the player scripts it names.
     *
     * @return The client id, or null if the site has none to be found.
     */
    private static String readClientId() throws Exception {
        String page = get("https://soundcloud.com/", USER_AGENTS[0]);
        // A refused or failed page says nothing about the id: the shorter pause of a network error applies.
        if (page == null) throw new java.io.IOException("The SoundCloud home page could not be read");

        List<String> scripts = new ArrayList<>();
        Matcher matcher = SCRIPT.matcher(page);
        while (matcher.find()) scripts.add(matcher.group(1));
        // The id sits in one of the last bundles, so they are read from the end.
        for (int i = scripts.size() - 1; i >= 0; i--) {
            String id = findClientId(scripts.get(i));
            if (id != null) return id;
        }
        Logger.printInfo(() -> "No web client id in the player scripts");
        return null;
    }

    /**
     * Searches a script for the client id while it downloads, without holding the script, which is megabytes of
     * text, in memory.
     *
     * @return The client id, or null if the script has none or could not be read.
     */
    private static String findClientId(String url) throws Exception {
        HttpURLConnection connection = connect(url, USER_AGENTS[0]);
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            try (InputStreamReader reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                char[] chunk = new char[64 * 1024];
                // The end of the previous read comes first, as the id may lie across the border of two reads.
                StringBuilder window = new StringBuilder();
                int total = 0;
                int read;
                while ((read = reader.read(chunk)) != -1) {
                    window.append(chunk, 0, read);
                    Matcher id = CLIENT_ID.matcher(window);
                    if (id.find()) return id.group(1);
                    total += read;
                    if (total >= MAX_SCRIPT_CHARS) return null;
                    int excess = window.length() - SCRIPT_OVERLAP_CHARS;
                    if (excess > 0) window.delete(0, excess);
                }
                return null;
            }
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Forgets a client id that the API refused, so the next call reads a new one if the site has rotated it.
     */
    private static void forget(String rejectedId) {
        synchronized (CLIENT_ID_LOCK) {
            // An id that was read from the site a moment ago and is refused all the same would just be read again.
            boolean fresh = System.currentTimeMillis() - cachedAt < MIN_REJECTED_AGE_MS;
            if (!rejectedId.equals(cachedClientId) || fresh) return;
            cachedClientId = null;
            Logger.printInfo(() -> "The web client id was refused, a new one is read next time");
        }
    }

    private static HttpURLConnection connect(String url, String userAgent) throws Exception {
        RegionGuard.throwIfBlocked(new URL(url).getHost());
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestProperty("User-Agent", userAgent);
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(30_000);
        return connection;
    }

    /** @return The response body, or null if the request failed. */
    private static String get(String url, String userAgent) throws Exception {
        return get(url, userAgent, null);
    }

    /**
     * @param clientId The web client id sent with the request, which is forgotten if the API answers 401; or null.
     * @return The response body, or null if the request failed.
     */
    private static String get(String url, String userAgent, String clientId) throws Exception {
        boolean api = url.startsWith("https://api-v2.soundcloud.com/");
        if (api) DownloadTrackPatch.waitForApiSlot();
        HttpURLConnection connection = connect(url, userAgent);
        try {
            int code = connection.getResponseCode();
            if (code == 429) {
                if (api) DownloadTrackPatch.onRateLimited(4_000);
                throw new java.io.IOException("HTTP 429");
            }
            if (code == 403) {
                if (api) DownloadTrackPatch.onForbidden();
                throw new java.io.IOException("HTTP 403");
            }
            if (code >= 500) {
                throw new java.io.IOException("HTTP " + code);
            }
            if (api && code != HttpURLConnection.HTTP_UNAUTHORIZED) DownloadTrackPatch.onApiAnswered();
            if (code != HttpURLConnection.HTTP_OK) {
                if (code == HttpURLConnection.HTTP_UNAUTHORIZED && clientId != null) forget(clientId);
                return null;
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder body = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) body.append(line).append('\n');
                return body.toString();
            }
        } finally {
            connection.disconnect();
        }
    }
}
