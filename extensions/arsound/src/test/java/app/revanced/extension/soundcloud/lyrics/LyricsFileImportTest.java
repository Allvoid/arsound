package app.revanced.extension.soundcloud.lyrics;

import java.lang.ref.WeakReference;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class LyricsFileImportTest {
    private static final TrackInfo TRACK = new TrackInfo("soundcloud:tracks:1", "Song", "Artist", 60000);
    private static final class Completion implements LyricsFileImport.Done {
        int imported, cancelled, refused;
        @Override public void imported(Lyrics lyrics) { imported++; }
        @Override public void refused(LyricsFile.Failure reason) { refused++; }
        @Override public void cancelled() { cancelled++; }
        @Override public void confirmDifferentRecording(LyricsFile.Result preview, Runnable save) {
            assertNotNull(preview);
            assertNotNull(save);
        }
    }

    @After public void clear() { LyricsFileImport.cancelled(TRACK.urn); }

    private WeakReference<Completion> startWithoutAnotherOwner() {
        Completion completion = new Completion();
        assertTrue(LyricsFileImport.begin(TRACK, completion));
        return new WeakReference<>(completion);
    }

    @Test public void completionSurvivesGcUntilThePickerReturnsAndIsDeliveredOnce() {
        WeakReference<Completion> reference = startWithoutAnotherOwner();
        for (int i = 0; i < 3; i++) System.gc();
        Completion completion = reference.get();
        assertNotNull(completion);
        LyricsFileImport.delivered(TRACK.urn, new Lyrics(new String[]{"words"}, new long[]{0}, Lyrics.Source.PASTED));
        LyricsFileImport.delivered(TRACK.urn, null);
        assertEquals(1, completion.imported);
        assertTrue(LyricsFileImport.begin(TRACK, new Completion()));
    }

    @Test public void anUnrelatedResultDoesNotConsumeThePendingImport() {
        Completion completion = new Completion();
        assertTrue(LyricsFileImport.begin(TRACK, completion));
        LyricsFileImport.cancelled("soundcloud:tracks:2");
        assertFalse(LyricsFileImport.begin(TRACK, new Completion()));
        LyricsFileImport.refused(TRACK.urn, LyricsFile.Failure.EMPTY);
        assertEquals(1, completion.refused);
        assertTrue(LyricsFileImport.begin(TRACK, new Completion()));
    }
}
