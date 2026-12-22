package app.revanced.extension.soundcloud.recommendations;

import java.util.List;

/** The title and length of a song, as SoundCloud or the user's dislikes name it, with the metadata My Wave filters use. */
final class SongRef {
    final String title;
    final long durationMs;
    /** Uploader / artist name when known, empty string otherwise. */
    final String artist;
    final String genre;
    final String tagList;
    final String language;
    final double bpm;
    final String description;

    SongRef(String title, long durationMs) {
        this(title, durationMs, "");
    }

    SongRef(String title, long durationMs, String artist) {
        this(title, durationMs, artist, "", "", "", 0, "");
    }

    SongRef(String title, long durationMs, String artist, String genre, String tagList, String language, double bpm,
            String description) {
        this.title = title;
        this.durationMs = durationMs;
        this.artist = artist == null ? "" : artist;
        this.genre = genre == null ? "" : genre;
        this.tagList = tagList == null ? "" : tagList;
        this.language = language == null ? "" : language;
        this.bpm = bpm;
        this.description = description == null ? "" : description;
    }

    /** Traits for the wave filters, made once when first asked. */
    private volatile WaveTraits traits;

    WaveTraits traits() {
        WaveTraits value = traits;
        if (value == null) {
            value = WaveTraits.from(genre, tagList, title, description, language, bpm);
            traits = value;
        }
        return value;
    }

    /** The fingerprint without merging edited versions, made once: a song is compared with many. */
    private SongFingerprint plain;
    /** The fingerprint with edited versions merged, made once when needed. */
    private SongFingerprint merged;

    /** Normalized key of the song's primary artist (from "Artist - Title" or the uploader), or empty if unknown. */
    String artistKey() {
        String[] parts = SongNames.artistAndTitle(title, artist);
        if (parts != null && parts[0] != null && !parts[0].isEmpty()) {
            return SongNames.artistKey(parts[0]);
        }
        return artist.isEmpty() ? "" : SongNames.artistKey(artist);
    }

    /** How this song is compared with others. */
    SongFingerprint fingerprint(boolean mergeEdited) {
        if (!mergeEdited && plain != null) return plain;
        if (mergeEdited && merged != null) return merged;
        SongFingerprint made = new SongFingerprint(SongKeys.key(title, mergeEdited), durationMs, SongKeys.isEdited(title), mergeEdited);
        if (!mergeEdited) plain = made;
        else merged = made;
        return made;
    }

    /** The same song under two titles and lengths; edited versions stay separate. */
    boolean isSameSongAs(SongRef other) {
        return isSameSongAs(other, false);
    }

    /** The same song under two titles and lengths, optionally merging remixes and other speeds. */
    boolean isSameSongAs(SongRef other, boolean mergeEdited) {
        return fingerprint(mergeEdited).sameAs(other.fingerprint(mergeEdited));
    }

    /** True if a copy of this song is among these songs; a song without a title or a length has no copies. */
    boolean isCopyOfAny(List<SongRef> songs) {
        return isCopyOfAny(songs, false);
    }

    /** True if a copy of this song is among these songs, optionally merging edited versions. */
    boolean isCopyOfAny(List<SongRef> songs, boolean mergeEdited) {
        if (title == null || title.isEmpty() || durationMs <= 0) return false;
        for (SongRef song : songs) {
            if (song.isSameSongAs(this, mergeEdited)) return true;
        }
        return false;
    }
}
