package app.revanced.extension.soundcloud.lyrics;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * An invisible screen that opens the system file picker for a Lyricsfile and gives the words it holds to the song the
 * lyrics page asked for ({@link LyricsFileImport}). The file is read and kept in the background, off the main thread,
 * and the screen stays alive until the file is read so its temporary URI grant remains valid.
 * <p>
 * Nothing here shows a picture, so the theme is only for the moment the window exists: dark, like the rest.
 */
@SuppressWarnings("unused")
public final class LyricsImportActivity extends Activity {
    private static final int REQUEST_PICK = 1;
    /** A Lyricsfile is a text file of the words: even a byte per letter of the limit is far less than this. */
    private static final int MAX_BYTES = LyricsFile.MAX_CHARS * 4;
    private static final String READING = "arsound_reading_lyrics_file";
    private boolean reading;
    private boolean finishedResult;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        ArsoundTheme.forceDark(this, base);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Turning the phone while the picker is open must not start a second picker.
        if (savedInstanceState != null) {
            // The result was already handed to a worker before recreation. That worker will save the text and update
            // the repository; the replacement must not wait for an activity result that has already been consumed.
            if (savedInstanceState.getBoolean(READING)) {
                reading = true;
                finishedResult = true;
                finish();
            }
            return;
        }
        if (LyricsFileImport.urnOf(getIntent()) == null) {
            finish();
            return;
        }
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    // A Lyricsfile is .yaml, and some file managers give it no type at all: everything is offered, and
                    // a file of another kind is refused with the words of LyricsFile.Failure.NOT_LYRICSFILE.
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                            "text/yaml", "application/yaml", "text/x-yaml", "application/x-yaml",
                            "text/plain", "application/octet-stream"}), REQUEST_PICK);
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Lyrics: could not open the file picker", ex);
            finishWithFailure(LyricsFile.Failure.NOT_LYRICSFILE);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK) return;
        final String urn = LyricsFileImport.urnOf(getIntent());
        final TrackInfo track = LyricsFileImport.trackOf(getIntent());
        if (urn == null) { finish(); return; }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            finishedResult = true;
            LyricsFileImport.cancelled(urn);
            finish();
            return;
        }
        final Uri file = data.getData();
        final ContentResolver resolver = getApplicationContext().getContentResolver();
        reading = true;
        finishedResult = true;
        boolean releaseGrant = false;
        try {
            boolean hadRead = false;
            for (android.content.UriPermission permission : resolver.getPersistedUriPermissions()) {
                if (file.equals(permission.getUri()) && permission.isReadPermission()) hadRead = true;
            }
            if (!hadRead) {
                resolver.takePersistableUriPermission(file, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                releaseGrant = true;
            }
        } catch (RuntimeException ex) {
            // Some third-party providers grant only temporary access; keep the activity alive while reading those.
            Logger.printInfo(() -> "Lyrics file provider did not persist read access");
        }
        final boolean release = releaseGrant;
        // Keep the receiving activity (and the temporary URI grant) until the file has actually been read.
        Utils.runOnBackgroundThread(() -> {
            try { take(urn, track, resolver, file); }
            finally {
                if (release) {
                    try { resolver.releasePersistableUriPermission(file, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                    catch (RuntimeException ignored) { }
                }
                Utils.runOnMainThread(this::finish);
            }
        });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean(READING, reading);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        if (isFinishing() && !reading && !finishedResult) {
            String urn = LyricsFileImport.urnOf(getIntent());
            if (urn != null) LyricsFileImport.cancelled(urn);
        }
        super.onDestroy();
    }

    /** Reads the picked file, reads the words out of it and keeps them; then tells the page, on the main thread. */
    private static void take(String urn, TrackInfo track, ContentResolver resolver, Uri file) {
        LyricsFile.Failure failure = null;
        Lyrics lyrics = null;
        try {
            String document = readText(resolver, file);
            LyricsFile.Result parsed = LyricsFile.parse(document, track == null ? 0 : track.durationMs);
            Lyrics kept = new Lyrics(parsed.lines, parsed.times, Lyrics.Source.PASTED);
            if (track == null || PastedLyrics.saveImported(track, parsed.plain, kept) == null) {
                failure = LyricsFile.Failure.NOT_KEPT;
            } else {
                lyrics = kept;
                LyricsRepository.rememberPasted(track, kept);
                Logger.printInfo(() -> "Lyrics: a Lyricsfile was imported: " + parsed.lines.length + " lines"
                        + (parsed.wordLevel ? ", word timings not used" : "")
                        + (parsed.title.isEmpty() ? "" : ", for \"" + parsed.title + "\""));
            }
        } catch (LyricsFile.Refused refused) {
            failure = refused.reason;
            Logger.printInfo(() -> "Lyrics: the imported file was refused: " + refused.reason);
        } catch (IOException | RuntimeException | OutOfMemoryError ex) {
            failure = LyricsFile.Failure.NOT_LYRICSFILE;
            Logger.printException(() -> "Lyrics: could not read the picked file", ex);
        }
        final Lyrics words = lyrics;
        final LyricsFile.Failure reason = failure;
        Utils.runOnMainThread(() -> {
            if (words != null) LyricsFileImport.delivered(urn, words);
            else LyricsFileImport.refused(urn, reason == null ? LyricsFile.Failure.NOT_LYRICSFILE : reason);
        });
    }

    private void finishWithFailure(LyricsFile.Failure reason) {
        finishedResult = true;
        String urn = LyricsFileImport.urnOf(getIntent());
        finish();
        if (urn != null) LyricsFileImport.refused(urn, reason);
    }

    /**
     * The file as text: UTF-8 (with or without the byte order mark), UTF-16 when it says so, and Windows-1251 for a
     * file of Russian words saved by an old editor. A file bigger than the reader takes is refused before it is held.
     */
    static String readText(ContentResolver resolver, Uri file) throws IOException, LyricsFile.Refused {
        byte[] data = read(resolver, file);
        if (data.length >= 2) {
            if ((data[0] == (byte) 0xFF && data[1] == (byte) 0xFE)
                    || (data[0] == (byte) 0xFE && data[1] == (byte) 0xFF)) {
                return decode(data, StandardCharsets.UTF_16);
            }
        }
        try {
            return decode(data, StandardCharsets.UTF_8);
        } catch (CharacterCodingException notUtf8) {
            // Russian words are often still saved in the old Windows encoding; the reader needs no more than text.
            return decode(data, Charset.forName("windows-1251"));
        }
    }

    private static byte[] read(ContentResolver resolver, Uri file) throws IOException, LyricsFile.Refused {
        try (InputStream input = resolver.openInputStream(file)) {
            if (input == null) throw new IOException("the picked file cannot be read");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int size = 0;
            for (int read; (read = input.read(buffer)) > 0; ) {
                size += read;
                if (size > MAX_BYTES) throw new LyricsFile.Refused(LyricsFile.Failure.TOO_LARGE);
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static String decode(byte[] data, Charset charset) throws CharacterCodingException {
        return charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data))
                .toString();
    }
}
