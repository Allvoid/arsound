package app.revanced.extension.soundcloud.scrobble;

/** One listen: what was played and when it started. Immutable. */
final class ScrobbleListen {
    final String artist;
    final String title;
    /** Unix seconds of the start; 0 for "playing now". */
    final long listenedAt;
    final long durationMs;

    ScrobbleListen(String artist, String title, long listenedAt, long durationMs) {
        this.artist = artist;
        this.title = title;
        this.listenedAt = listenedAt;
        this.durationMs = durationMs;
    }
}
