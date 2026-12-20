package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

public class ImportedTrackPickerTest {
    @Test
    public void formatDurationFormatsMinutesAndHours() {
        assertEquals("", ImportedTrackPicker.formatDuration(0));
        assertEquals("", ImportedTrackPicker.formatDuration(-5000));
        assertEquals("0:05", ImportedTrackPicker.formatDuration(5_000));
        assertEquals("3:42", ImportedTrackPicker.formatDuration(222_000));
        assertEquals("1:05:09", ImportedTrackPicker.formatDuration(3_909_000));
    }

    @Test
    public void trackMetaJoinsArtistAndDuration() {
        File file = new File("song.mp3");
        assertEquals("Artist · 3:05", ImportedTrackPicker.trackMeta(new LocalMusic.Track(file, "Song", "Artist", 185_000)));
        assertEquals("Artist", ImportedTrackPicker.trackMeta(new LocalMusic.Track(file, "Song", "Artist", 0)));
        assertEquals("3:05", ImportedTrackPicker.trackMeta(new LocalMusic.Track(file, "Song", "", 185_000)));
        assertEquals("", ImportedTrackPicker.trackMeta(new LocalMusic.Track(file, "Song", "  ", 0)));
    }

    @Test
    public void matchesQueryChecksTitleArtistAndFileName() {
        LocalMusic.Track track = new LocalMusic.Track(new File("my_demo_file.flac"), "Night Drive", "Synthwave", 120_000);
        assertTrue(ImportedTrackPicker.matchesQuery(track, ""));
        assertTrue(ImportedTrackPicker.matchesQuery(track, "night"));
        assertTrue(ImportedTrackPicker.matchesQuery(track, "synth"));
        assertTrue(ImportedTrackPicker.matchesQuery(track, "demo_file"));
        assertFalse(ImportedTrackPicker.matchesQuery(track, "acoustic"));
    }
}
