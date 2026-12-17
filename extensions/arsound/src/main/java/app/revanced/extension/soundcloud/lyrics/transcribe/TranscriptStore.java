package app.revanced.extension.soundcloud.lyrics.transcribe;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import app.revanced.extension.soundcloud.shared.AtomicFiles;

/**
 * The recognised texts on the phone, one file per track and model, in the app's own files folder (not the cache: the
 * system may empty a cache when space runs short, and recognising a song costs minutes of work).
 * <p>
 * A file holds a finished transcript, or a partial one that the next try continues.
 * Used by {@link TranscriptionManager} and {@link TranscriptionJob}.
 */
final class TranscriptStore {
    /** A name longer than this is replaced by a hash: the urn of an imported file carries its whole path. */
    private static final int MAX_NAME = 80;

    private final File directory;
    /**
     * The last "the recognition failed" answer per track. The lyrics page asks at every bind, and the answer
     * is two or three file reads: kept until the store of that track changes (guarded by this).
     */
    private final java.util.Map<String, Boolean> failedBefore = new java.util.HashMap<>();

    TranscriptStore(File directory) {
        this.directory = directory;
    }

    /** Whether the newest try of the track failed. The first ask reads the files, the rest are answered from memory. */
    synchronized boolean failedBefore(String urn) {
        Boolean known = failedBefore.get(urn);
        if (known != null) return known;
        Transcript last = latestTry(urn);
        boolean failed = last != null && last.state == Transcript.State.FAILED;
        if (failedBefore.size() > 4096) failedBefore.clear();  // a long session over many tracks
        failedBefore.put(urn, failed);
        return failed;
    }

    /** The transcript of a track made with a model, in any state; null if there is none or the file is no good. */
    synchronized Transcript read(String urn, String modelId) {
        return readFile(file(urn, modelId));
    }

    /**
     * The finished transcript to show for a track: the newest of all models. The model follows the language the user
     * named for the song, and a song heard again in another language (a wrong answer put right) shows the new text. A
     * transcript made for a track of another length (uploaded again under the same urn) does not count.
     */
    synchronized Transcript latest(String urn, long durationMs) {
        Transcript newest = null;
        for (AsrModel model : AsrModel.values()) {
            Transcript transcript = read(urn, model.id);
            if (isUsable(transcript, durationMs) && (newest == null || transcript.createdAt > newest.createdAt)) {
                newest = transcript;
            }
        }
        return newest;
    }

    /** The newest try of any model in any state (finished, failed, cut short); null if the track was never tried. */
    synchronized Transcript latestTry(String urn) {
        Transcript newest = null;
        for (AsrModel model : AsrModel.values()) {
            Transcript transcript = read(urn, model.id);
            if (transcript != null && (newest == null || transcript.createdAt > newest.createdAt)) newest = transcript;
        }
        return newest;
    }

    private static boolean isUsable(Transcript transcript, long durationMs) {
        return transcript != null && transcript.isDone() && transcript.lines.length > 0
                && Math.abs(transcript.durationMs - durationMs) <= 2000;
    }

    /** Every finished transcript with words, in no order: for the search by lyrics. Reads files; off the main thread. */
    void forEachDone(java.util.function.BiConsumer<String, String[]> action) {
        File[] files;
        synchronized (this) {
            files = directory.listFiles();
        }
        if (files == null) return;
        for (File file : files) {
            if (!file.getName().endsWith(".txt")) continue;
            Transcript transcript = readFile(file);
            if (transcript != null && transcript.isDone() && transcript.lines.length > 0) {
                action.accept(transcript.urn, transcript.lines);
            }
        }
    }

    synchronized void write(Transcript transcript) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("No folder " + directory);
        File target = file(transcript.urn, transcript.modelId);
        AtomicFiles.write(new File(directory, target.getName() + ".tmp"), target,
                TranscriptCodec.encode(transcript).getBytes(StandardCharsets.UTF_8));
        failedBefore.remove(transcript.urn);  // its answer is old now
        if (transcript.isDone()) app.revanced.extension.soundcloud.lyrics.LyricsSearch.onSaved(transcript.urn, transcript.lines);
    }

    synchronized void delete(String urn, String modelId) {
        //noinspection ResultOfMethodCallIgnored
        file(urn, modelId).delete();
        failedBefore.remove(urn);
    }

    /**
     * How many finished transcripts are stored (those with words). The files are read without the lock of the store:
     * each is replaced whole by a rename, and a page opening a text must not wait for all of them to be decoded.
     */
    int doneCount() {
        File[] files;
        synchronized (this) {
            files = directory.listFiles();
        }
        if (files == null) return 0;
        int count = 0;
        for (File file : files) {
            Transcript transcript = readFile(file);
            if (transcript != null && transcript.isDone()) count++;
        }
        return count;
    }

    /** Space everything here takes, in bytes. */
    synchronized long size() {
        long total = 0;
        File[] files = directory.listFiles();
        if (files == null) return 0;
        for (File file : files) total += file.length();
        return total;
    }

    synchronized void clear() {
        failedBefore.clear();
        app.revanced.extension.soundcloud.lyrics.LyricsSearch.invalidate();
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    File file(String urn, String modelId) {
        return new File(directory, safeName(urn) + "." + modelId + ".txt");
    }

    /** The urn with every character that a file name does not like turned into an underscore; a long one is hashed. */
    static String safeName(String urn) {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < urn.length(); i++) {
            char c = urn.charAt(i);
            name.append(c < 128 && (Character.isLetterOrDigit(c) || c == '-' || c == '_') ? c : '_');
        }
        if (name.length() <= MAX_NAME) return name.toString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(urn.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("h");
            for (byte b : digest) hex.append(String.format("%02x", b & 0xFF));
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            return name.substring(0, MAX_NAME);
        }
    }

    private static Transcript readFile(File file) {
        if (!file.isFile()) return null;
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) > 0) output.write(buffer, 0, count);
            return TranscriptCodec.decode(new String(output.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            return null;
        }
    }
}
