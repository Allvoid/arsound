package app.revanced.extension.soundcloud.local;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.shared.Rx;

/**
 * Imported audio files and their playback through the regular SoundCloud player.
 * <p>
 * SoundCloud still contains a local file player: a {@code LocalTrackUrn} made from a file is
 * resolved to a track with metadata read from the file, and played with a file stream.
 * Picked documents can be copied into app storage or linked when their paths are directly readable.
 */
@SuppressWarnings("unused")
public final class LocalMusic {
    private static final String IMPORT_DIRECTORY = "arsound/imported";
    /** Unfinished copies and downloads, in the cache directory: they never show up as tracks. */
    private static final String PART_DIRECTORY = "arsound-part";
    private static final String LINK_PREFERENCES = "arsound_linked_audio";
    private static final String LINK_PATHS = "paths";
    /** A copy this old was left by a killed process (another process may be copying right now). */
    private static final long STALE_PART_MS = 6 * 60 * 60 * 1000L;
    private static final AtomicBoolean partsSwept = new AtomicBoolean();
    /** Choosing a free name and moving a finished copy onto it must not interleave between imports. */
    private static final Object IMPORT_LOCK = new Object();

    private static volatile Object playbackInitiator;

    /**
     * The listing of the import folder, kept while the folder is unchanged: its time changes with every file added or
     * removed. Many paths ask for it (the likes, the imported playlist, the storage screen), some on the main thread,
     * and a folder of thousands of files took a stat per comparison of the sort.
     */
    private static final class Listing {
        final long folderTime;
        final int version;
        final List<File> newestFirst;

        Listing(long folderTime, int version, List<File> newestFirst) {
            this.folderTime = folderTime;
            this.version = version;
            this.newestFirst = newestFirst;
        }
    }

    private static volatile Listing listing;
    /** Bumped by every change the app makes to the folder, which may come within the precision of its time. */
    private static final java.util.concurrent.atomic.AtomicInteger listingVersion = new java.util.concurrent.atomic.AtomicInteger();
    /** The tags of the imported files, read once per file and kept while its size and time stay the same. */
    private static final Map<String, Track> TRACKS = new java.util.concurrent.ConcurrentHashMap<>();
    /** Set while a check of the loaded tracks against their files waits: a batch of downloads adds many at once. */
    private static final AtomicBoolean staleCheckQueued = new AtomicBoolean();

    private LocalMusic() {
    }

    /** The folder changed: the next listing reads it again. */
    private static void folderChanged() {
        listingVersion.incrementAndGet();
    }

    /** Called from the constructor of {@code PlaybackInitiator}. */
    public static void setPlaybackInitiator(Object instance) {
        playbackInitiator = instance;
    }

    public static final class Track {
        public final File file;
        public final String title;
        public final String artist;
        public final long durationMs;

        Track(File file, String title, String artist, long durationMs) {
            this.file = file;
            this.title = title;
            this.artist = artist;
            this.durationMs = durationMs;
        }
    }

    private static File directory(Context context) {
        File directory = new File(context.getFilesDir(), IMPORT_DIRECTORY);
        //noinspection ResultOfMethodCallIgnored
        directory.mkdirs();
        return directory;
    }

    /** Imported files, newest first, without reading their metadata. A copy the caller may change. */
    public static List<File> getFiles(Context context) {
        File directory = directory(context);
        long folderTime = directory.lastModified();
        int version = listingVersion.get();
        Listing kept = listing;
        if (kept != null && kept.folderTime == folderTime && kept.version == version && folderTime != 0) {
            return withLinkedFiles(kept.newestFirst);
        }
        File[] files = directory.listFiles(File::isFile);
        List<File> result = new ArrayList<>();
        if (files == null) return withLinkedFiles(result);
        // The time of each file is read once, not twice per comparison.
        long[] times = new long[files.length];
        Integer[] order = new Integer[files.length];
        for (int i = 0; i < files.length; i++) {
            times[i] = files[i].lastModified();
            order[i] = i;
        }
        Arrays.sort(order, (x, y) -> Long.compare(times[y], times[x]));
        for (Integer i : order) result.add(files[i]);
        listing = new Listing(folderTime, version, java.util.Collections.unmodifiableList(new ArrayList<>(result)));
        return withLinkedFiles(result);
    }

    private static List<File> withLinkedFiles(List<File> own) {
        List<File> files = new ArrayList<>(own);
        SharedPreferences prefs = LocalPrefs.open(LINK_PREFERENCES);
        if (prefs == null) return files;
        List<File> linked = new ArrayList<>();
        for (String path : prefs.getStringSet(LINK_PATHS, Collections.emptySet())) {
            File file = new File(path);
            if (file.isFile() && file.canRead()) linked.add(file);
        }
        linked.sort((a, b) -> a.getPath().compareTo(b.getPath()));
        files.addAll(linked);
        return files;
    }

    public static boolean isLinked(File file) {
        SharedPreferences prefs = LocalPrefs.open(LINK_PREFERENCES);
        return prefs != null && prefs.getStringSet(LINK_PATHS, Collections.emptySet()).contains(file.getPath());
    }

    /** Links files that the audio player can open directly. A cloud document may only be available for copying. */
    public static List<File> linkFiles(Context context, List<Uri> uris) {
        List<File> files = new ArrayList<>();
        for (Uri uri : uris) {
            try {
                File resolved = readableFile(context, uri);
                if (resolved != null && !files.contains(resolved)) files.add(resolved);
            } catch (Exception ex) {
                Logger.printInfo(() -> "Could not link picked audio: " + ex.getClass().getSimpleName());
            }
        }
        synchronized (IMPORT_LOCK) {
            SharedPreferences prefs = LocalPrefs.open(LINK_PREFERENCES);
            if (prefs == null) return Collections.emptyList();
            Set<String> paths = new HashSet<>(prefs.getStringSet(LINK_PATHS, Collections.emptySet()));
            for (File file : files) paths.add(file.getPath());
            if (!prefs.edit().putStringSet(LINK_PATHS, paths).commit()) return Collections.emptyList();
        }
        for (File file : files) app.revanced.extension.soundcloud.download.UnplayedDownloads.onLinked(file);
        if (!files.isEmpty()) onFileAdded();
        return files;
    }

    private static File readableFile(Context context, Uri uri) throws IOException {
        File file = null;
        if ("com.android.externalstorage.documents".equals(uri.getAuthority())) {
            String[] id = DocumentsContract.getDocumentId(uri).split(":", 2);
            if (id.length != 2 || id[1].isEmpty()) return null;
            File root = "primary".equalsIgnoreCase(id[0]) ? Environment.getExternalStorageDirectory() : null;
            if (root == null && Build.VERSION.SDK_INT >= 30) {
                StorageManager manager = context.getSystemService(StorageManager.class);
                if (manager != null) {
                    for (StorageVolume volume : manager.getStorageVolumes()) {
                        if (id[0].equalsIgnoreCase(volume.getUuid())) root = volume.getDirectory();
                    }
                }
            }
            if (root != null) {
                root = root.getCanonicalFile();
                File candidate = new File(root, id[1]).getCanonicalFile();
                if (candidate.getPath().startsWith(root.getPath() + File.separator)) file = candidate;
            }
        } else if ("com.android.providers.media.documents".equals(uri.getAuthority())) {
            String id = DocumentsContract.getDocumentId(uri);
            if (!id.matches("audio:[0-9]+")) return null;
            Uri audio = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.substring(6));
            try (Cursor cursor = context.getContentResolver().query(audio, new String[]{MediaStore.Audio.Media.DATA}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) file = new File(cursor.getString(0)).getCanonicalFile();
            }
        }
        return file != null && file.isFile() && file.canRead() ? file : null;
    }

    /**
     * Imported tracks, newest first. Reads the tags of the files it has not read before (or that changed), so call it
     * off the main thread.
     */
    public static List<Track> getTracks(Context context) {
        List<Track> tracks = new ArrayList<>();
        for (File file : getFiles(context)) tracks.add(track(file));
        return tracks;
    }

    /** The track of an imported file, its tags read once and kept until the file changes. Off the main thread. */
    public static Track track(File file) {
        String key = file.getPath() + "|" + file.length() + "|" + file.lastModified();
        Track kept = TRACKS.get(key);
        if (kept != null) return kept;
        Track read = readTrack(file);
        // The entry of an earlier version of the same file goes.
        String prefix = file.getPath() + "|";
        TRACKS.keySet().removeIf(other -> other.startsWith(prefix));
        TRACKS.put(key, read);
        return read;
    }

    public static Track readTrack(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String title = dot > 0 ? name.substring(0, dot) : name;
        String artist = "";
        long duration = 0;

        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getPath());
            String metadataTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            String metadataArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            String metadataDuration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (metadataTitle != null && !metadataTitle.trim().isEmpty()) title = metadataTitle.trim();
            if (metadataArtist != null) artist = metadataArtist.trim();
            if (metadataDuration != null) duration = Long.parseLong(metadataDuration);
        } catch (Exception ex) {
            Logger.printInfo(() -> "Could not read metadata of " + file + ": " + ex);
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
        return new Track(file, title, artist, duration);
    }

    /**
     * Copies picked documents into the import directory.
     *
     * @return The number of imported files.
     */
    public static int importFiles(Context context, List<Uri> uris) {
        return importFileList(context, uris).size();
    }

    /**
     * Copies picked documents into the import directory.
     *
     * @return The imported files.
     */
    public static List<File> importFileList(Context context, List<Uri> uris) {
        return importFileList(context, uris, name -> {});
    }

    static List<File> importFileList(Context context, List<Uri> uris, java.util.function.Consumer<String> failed) {
        ContentResolver resolver = context.getContentResolver();
        List<File> imported = new ArrayList<>();
        for (Uri uri : uris) {
            String name = displayName(resolver, uri);
            try (InputStream input = resolver.openInputStream(uri)) {
                if (input == null) throw new java.io.IOException("No stream for " + uri);
                imported.add(importThroughPart(context, name, output -> {
                    FileIo.copy(input, output);
                    output.getFD().sync();
                }));
            } catch (Exception ex) {
                Logger.printException(() -> "Could not import " + uri, ex);
                failed.accept(name);
            }
        }
        return imported;
    }

    /** What fills a part file with the content of a new import. */
    public interface PartWriter {
        void write(FileOutputStream output) throws Exception;
    }

    /**
     * Writes a file into the import directory the safe way, for a copy or a download: the content goes to a part file
     * first and is moved onto its name when complete, so a process killed in the middle leaves no truncated file among
     * the imports. A part file that was not moved is deleted.
     *
     * @param name   The wanted name; a free one is taken if it is used.
     * @param writer Writes the content.
     * @return The new file.
     */
    public static File importThroughPart(Context context, String name, PartWriter writer) throws Exception {
        File part = newPartFile(context);
        boolean moved = false;
        try {
            try (FileOutputStream output = new FileOutputStream(part)) {
                writer.write(output);
            }
            // The name is taken only now, so no other import can take it while the content is written.
            File target = moveIntoImports(context, part, name);
            moved = true;
            return target;
        } finally {
            if (!moved) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
    }

    /**
     * A temporary file for a copy or a download that goes into the import directory: write it fully, then
     * move it with {@link File#renameTo} onto a name from {@link #newImportFile}, and delete it if that fails.
     * Leftovers of killed processes are removed here, once per process.
     */
    public static File newPartFile(Context context) throws IOException {
        File directory = new File(context.getCacheDir(), PART_DIRECTORY);
        //noinspection ResultOfMethodCallIgnored
        directory.mkdirs();
        if (partsSwept.compareAndSet(false, true)) {
            File[] parts = directory.listFiles((dir, fileName) -> fileName.endsWith(".part"));
            long limit = System.currentTimeMillis() - STALE_PART_MS;
            if (parts != null) {
                for (File stale : parts) {
                    if (stale.lastModified() < limit && !stale.delete()) {
                        Logger.printInfo(() -> "Could not delete the unfinished copy " + stale);
                    }
                }
            }
        }
        return File.createTempFile("import", ".part", directory);
    }

    /**
     * Moves a finished part file into the import directory under a free name. Every import goes through here: the
     * name is chosen and taken in one step, as renameTo would silently replace a file another import just made.
     */
    public static File moveIntoImports(Context context, File part, String name) throws IOException {
        synchronized (IMPORT_LOCK) {
            File target = newImportFile(context, name);
            if (!part.renameTo(target)) throw new IOException("Could not move " + part + " to " + target);
            folderChanged();
            // The imports of a batch are drawn together: the redraw waits for the last one.
            ImportedLikes.refresh();
            return target;
        }
    }

    /** A new file in the import directory, for a track downloaded from another source. */
    private static File newImportFile(Context context, String name) {
        return uniqueFile(directory(context), FileIo.safeName(name));
    }

    /** Makes a file written into the import directory show up in the imported playlist. */
    public static void onFileAdded() {
        folderChanged();
        // The loaded tracks of the other files stay; only files changed outside Arsound are read again. Once for a
        // batch: the check goes through every loaded file, and a playlist download adds its tracks one by one.
        if (staleCheckQueued.compareAndSet(false, true)) {
            Utils.runOnMainThreadDelayed(() -> {
                staleCheckQueued.set(false);
                // Off the main thread: the check asks the storage about every loaded file.
                Utils.runOnBackgroundThread(LocalTrackLoader::forgetStale);
            }, 1_000);
        }
        ImportedLikes.refresh();
        // The library card of the imported playlist counts the new file.
        PlaylistTracks.refreshLater(SavedPlaylist.getUrn());
    }

    public static boolean delete(Track track) {
        return delete(track.file);
    }

    /** Deletes a stored copy or removes a link, then forgets it in the library. */
    public static boolean delete(File file) {
        boolean deleted;
        synchronized (IMPORT_LOCK) {
            if (isOwnedCopy(file)) {
                deleted = file.delete();
            } else {
                SharedPreferences prefs = LocalPrefs.open(LINK_PREFERENCES);
                if (prefs == null) return false;
                Set<String> paths = new HashSet<>(prefs.getStringSet(LINK_PATHS, Collections.emptySet()));
                if (!paths.remove(file.getPath())) return false;
                deleted = prefs.edit().putStringSet(LINK_PATHS, paths).commit();
            }
        }
        if (deleted) {
            folderChanged();
            LocalTrackLoader.forget(file);
            LocalCovers.onDeleted(file);
            // The next file with this name gets the same path: it must not inherit the playlists it was
            // added to, or the removal from the Imported playlist.
            String entry = LocalAdditions.fileEntry(file);
            for (String playlist : LocalAdditions.forgetEntry(entry)) PlaylistTracks.refreshLater(playlist);
            SavedPlaylist.unexclude(entry);
            ImportedLikes.onFileDeleted(file);
            // The imported playlist lists every imported file without an entry of its own.
            PlaylistTracks.refreshLater(SavedPlaylist.getUrn());
        }
        return deleted;
    }

    private static boolean isOwnedCopy(File file) {
        Context context = Utils.getContext();
        if (context == null) return false;
        try {
            return directory(context).getCanonicalFile().equals(file.getCanonicalFile().getParentFile());
        } catch (IOException ignored) {
            return false;
        }
    }

    private static String displayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return FileIo.safeName(name);
            }
        } catch (Exception ignored) {
        }
        return "track-" + System.currentTimeMillis() + ".mp3";
    }

    private static String cutToBytes(String text, int limit) {
        int bytes = 0;
        int end = 0;
        while (end < text.length()) {
            int point = text.codePointAt(end);
            int size = new String(Character.toChars(point)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > limit) break;
            bytes += size;
            end += Character.charCount(point);
        }
        return text.substring(0, end);
    }

    private static File uniqueFile(File directory, String name) {
        int dot = name.lastIndexOf('.');
        String candidateExt = dot > 0 ? name.substring(dot) : "";
        boolean realExt = !candidateExt.isEmpty() && candidateExt.length() <= 16
                && candidateExt.matches("\\.[A-Za-z0-9]+");
        String base = realExt ? name.substring(0, dot) : name;
        String extension = realExt ? candidateExt : "";
        // A file name is at most 255 bytes, and a long title in Cyrillic or hieroglyphs needs two or three per letter.
        int budget = Math.max(1, 200 - extension.getBytes(StandardCharsets.UTF_8).length);
        base = cutToBytes(base, budget);
        if (base.isEmpty()) base = "track";
        File file = new File(directory, base + extension);
        for (int i = 2; file.exists(); i++) file = new File(directory, base + " (" + i + ")" + extension);
        return file;
    }

    /**
     * Plays imported files in the SoundCloud player, starting with {@code startIndex}.
     *
     * @return False if the player is not ready yet.
     */
    public static boolean play(List<File> files, int startIndex, boolean shuffle) {
        List<String> entries = new ArrayList<>();
        for (File file : files) entries.add(Entry.ofFile(file).stored());
        return playEntries(entries, startIndex, shuffle);
    }

    /**
     * Plays SoundCloud tracks one after another from the first, as a queue of their own ("My Wave").
     *
     * @param entries {@code soundcloud:tracks:ID} entries.
     * @return False if the player is not ready yet or nothing is playable.
     */
    public static boolean playTracks(List<String> entries) {
        return playEntries(entries, 0, false);
    }

    /**
     * Plays SoundCloud tracks and imported files together.
     *
     * @param entries {@code soundcloud:tracks:ID} or {@code file:path} entries.
     * @return False if the player is not ready yet or nothing is playable.
     */
    /** False until the player has been set up in this run; nothing can be played before that. */
    public static boolean canPlay() {
        return playbackInitiator != null;
    }

    private static boolean playEntries(List<String> entries, int startIndex, boolean shuffle) {
        Object initiator = playbackInitiator;
        if (initiator == null || entries.isEmpty()) return false;

        try {
            ClassLoader loader = initiator.getClass().getClassLoader();
            Class<?> urnClass = Class.forName("com.soundcloud.android.foundation.domain.Urn", false, loader);
            Class<?> itemClass = Class.forName("com.soundcloud.android.foundation.actions.models.PlayAllItem", false, loader);
            Class<?> contextClass = Class.forName("com.soundcloud.android.foundation.playqueue.PlaybackContext", false, loader);
            Class<?> linkClass = Class.forName("com.soundcloud.android.foundation.playqueue.PlaybackContext$Link", false, loader);
            Class<?> playAllClass = Class.forName("com.soundcloud.android.foundation.actions.models.PlayParams$PlayAll", false, loader);
            Class<?> singleClass = Class.forName("io.reactivex.rxjava3.core.Single", false, loader);
            Constructor<?> itemConstructor = itemClass.getConstructor(urnClass, boolean.class);

            List<String> ordered = new ArrayList<>(entries.size());
            if (shuffle) {
                ordered.addAll(entries);
                Collections.shuffle(ordered);
            } else {
                // Start at the tapped track and keep the rest in order after it.
                ordered.addAll(entries.subList(startIndex, entries.size()));
                ordered.addAll(entries.subList(0, startIndex));
            }

            List<Object> items = new ArrayList<>();
            for (Object urn : LocalAdditions.toUrns(loader, ordered)) items.add(itemConstructor.newInstance(urn, false));
            if (items.isEmpty()) return false;

            Object playables = findJust(singleClass).invoke(null, items);
            Object playbackContext = linkClass.getConstructor(String.class).newInstance("arsound:local");
            Object params = playAllClass.getConstructor(singleClass, contextClass, String.class)
                    .newInstance(playables, playbackContext, "arsound_local");

            Method playAll = initiator.getClass().getMethod("b", playAllClass);
            Object result = playAll.invoke(initiator, params);
            Rx.subscribeIgnoringErrors(result, error -> Logger.printException(() -> "Local playback failed", error));
            return true;
        } catch (Exception ex) {
            Logger.printException(() -> "Could not play local tracks", ex);
            return false;
        }
    }

    /** {@code Single.just(Object)} is renamed by R8; it is the static factory returning SingleJust. */
    private static Method findJust(Class<?> singleClass) {
        for (Method method : singleClass.getMethods()) {
            if (Modifier.isStatic(method.getModifiers())
                    && method.getReturnType().getSimpleName().equals("SingleJust")
                    && method.getParameterTypes().length == 1
                    && method.getParameterTypes()[0] == Object.class) {
                return method;
            }
        }
        throw new IllegalStateException("Single.just not found");
    }
}

