package app.revanced.extension.soundcloud.lyrics;

import android.content.Context;
import android.content.Intent;

import java.lang.ref.WeakReference;

import app.revanced.extension.shared.Logger;

/**
 * The way from the lyrics page to a Lyricsfile on the phone: opens the system file picker
 * ({@code lyrics/LyricsImportActivity}), and takes its answer back to the page that asked. The page can be shown again
 * on another song while the picker is open, so the answer is matched by the track's urn, and an answer for a song the
 * page no longer shows is kept on the phone but not shown.
 * <p>
 * Only one import runs at a time: the picker is a screen of its own, and a second one would replace the first.
 */
final class LyricsFileImport {
    /** What the page does with the answer; called on the main thread. */
    interface Done {
        /** The file was read and kept: the words are the song's own text now. */
        void imported(Lyrics lyrics);

        /** The file was not taken; the reason is said in the page's words. */
        void refused(LyricsFile.Failure reason);

        /** The user closed the picker without picking a file: nothing to say. */
        void cancelled();
    }

    private static final String EXTRA_URN = "arsound_lyrics_urn";
    private static final String EXTRA_DURATION = "arsound_lyrics_duration";
    private static final String EXTRA_TITLE = "arsound_lyrics_title";
    private static final String EXTRA_UPLOADER = "arsound_lyrics_uploader";

    /** The page waiting for the answer; null when none is. */
    private static WeakReference<Done> waiting = new WeakReference<>(null);
    /** The song the wait is for. */
    private static TrackInfo waitingFor;

    private LyricsFileImport() {
    }

    /** Opens the picker for a file of this song. */
    static void start(Context context, TrackInfo track, Done done) {
        waiting = new WeakReference<>(done);
        waitingFor = track;
        try {
            Intent intent = new Intent(context, LyricsImportActivity.class)
                    .putExtra(EXTRA_URN, track.urn)
                    .putExtra(EXTRA_DURATION, track.durationMs)
                    .putExtra(EXTRA_TITLE, track.title)
                    .putExtra(EXTRA_UPLOADER, track.uploader);
            context.startActivity(intent);
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Lyrics: could not open the file picker", ex);
            forget();
            done.refused(LyricsFile.Failure.NOT_LYRICSFILE);
        }
    }

    /**
     * The file was read and kept: the page shows the words when it still shows the song they were imported for.
     * Called by the activity on the main thread.
     */
    static void delivered(String urn, Lyrics lyrics) {
        Done done = doneFor(urn);
        forget();
        if (done != null) done.imported(lyrics);
    }

    /** The file was not taken. Called by the activity on the main thread. */
    static void refused(String urn, LyricsFile.Failure reason) {
        Done done = doneFor(urn);
        forget();
        if (done != null) done.refused(reason);
    }

    /** The picker was closed without a file. Called by the activity on the main thread. */
    static void cancelled(String urn) {
        Done done = doneFor(urn);
        forget();
        if (done != null) done.cancelled();
    }

    /** The page waiting for this song's answer, taken once; null when the wait was for another song or is over. */
    private static Done doneFor(String urn) {
        Done done = waiting.get();
        if (done == null) return null;
        if (waitingFor != null && !waitingFor.urn.equals(urn)) {
            // Another song's file: the words are kept on the phone, and shown when that song opens again.
            Logger.printInfo(() -> "Lyrics: a file was imported for a song the page no longer shows");
            return null;
        }
        return done;
    }

    private static void forget() {
        waiting = new WeakReference<>(null);
        waitingFor = null;
    }

    // region The extras, for the activity

    static String urnOf(Intent intent) {
        return intent.getStringExtra(EXTRA_URN);
    }

    static TrackInfo trackOf(Intent intent) {
        String urn = urnOf(intent);
        if (urn == null) return null;
        return new TrackInfo(urn, intent.getStringExtra(EXTRA_TITLE),
                intent.getStringExtra(EXTRA_UPLOADER), intent.getLongExtra(EXTRA_DURATION, 0));
    }

    // endregion
}
