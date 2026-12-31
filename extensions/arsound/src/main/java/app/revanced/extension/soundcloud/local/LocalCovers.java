package app.revanced.extension.soundcloud.local;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.shared.AtomicFiles;

/**
 * Covers of imported tracks and of playlists on this device, kept apart from the audio files.
 * <p>
 * A cover is stored once, named by the hash of its bytes: all tracks of an album point to the same
 * file. The player and lists share its URL. A user-picked cover takes priority.
 */
@SuppressWarnings("unused")
public final class LocalCovers {
    private static final String PREFERENCES_NAME = "arsound_local_covers";
    private static final String DIRECTORY = "arsound/covers";
    /** Most bytes of covers kept in memory: the rest is read from the files again. */
    private static final int MEMORY_LIMIT_BYTES = 6 * 1024 * 1024;
    /** Marks a file whose cover the user picked: it replaces the picture embedded in the file. */
    private static final String USER_PREFIX = "user:";
    /** The cover a file had before the user picked one, given back when the picked one is removed. */
    private static final String PREVIOUS_PREFIX = "previous:";
    /** Keys of playlist covers: the prefix and the playlist urn. */
    private static final String PLAYLIST_PREFIX = "playlist:";
    /** Keys of animated covers (video / GIF / animated WebP) of imported tracks: prefix + audio filename -> media filename. */
    private static final String ANIM_PREFIX = "anim:";
    /** Set once the covers saved before cutting to a square are cut. */
    private static final String SQUARED_KEY = "covers_squared";

    /** Stored animated cover file of an imported track, paired with whether it is a video or an animated image. */
    public static final class AnimatedCover {
        public final File file;
        public final boolean video;

        public AnimatedCover(File file, boolean video) {
            this.file = file;
            this.video = video;
        }
    }

    /** Cover hash to bytes, the least recently used dropped first; bounded by size, not by count. */
    private static final LruCache<String, byte[]> memory = new LruCache<String, byte[]>(MEMORY_LIMIT_BYTES) {
        @Override
        protected int sizeOf(String hash, byte[] bytes) {
            return bytes.length;
        }
    };
    /** Raw SHA-1 of an embedded picture to the hash of its stored square copy, so tracks of an album do not re-encode it. */
    private static final Map<String, String> embeddedHashes = new ConcurrentHashMap<>();
    private static final int MAX_EMBEDDED_HASHES = 2048;

    private LocalCovers() {
    }

    private static SharedPreferences preferences() {
        return LocalPrefs.open(PREFERENCES_NAME);
    }

    private static File directory() {
        Context context = Utils.getContext();
        if (context == null) return null;
        File directory = new File(context.getFilesDir(), DIRECTORY);
        //noinspection ResultOfMethodCallIgnored
        directory.mkdirs();
        return directory;
    }

    private static boolean isUserCover(SharedPreferences preferences, File audio) {
        return preferences.getBoolean(USER_PREFIX + audio.getName(), false);
    }

    /**
     * The patch drops the source bytes after this call so a loaded playlist cannot retain
     * a separate copy of the picture for every row.
     */
    public static void storeEmbedded(byte[] embedded, File audio) {
        if (audio == null || embedded == null || embedded.length == 0) return;
        try {
            squareStoredCoversOnce();
            SharedPreferences preferences = preferences();
            if (preferences != null && !isUserCover(preferences, audio)) {
                keepEmbedded(preferences, audio, embedded);
            }
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not store the cover of " + audio, ex);
        }
    }

    /**
     * Stores a picture embedded in an audio file once per unique image and links the file to it,
     * so {@link #addCoverUrl} and playlist covers can load it from disk.
     *
     * @return The stored cover hash, or null if it could not be stored.
     */
    private static String keepEmbedded(SharedPreferences preferences, File audio, byte[] embedded) {
        try {
            File directory = directory();
            if (directory == null) return null;
            String existing = preferences.getString(audio.getName(), null);
            if (existing != null && CoverImages.coverFile(directory, existing).isFile()) return existing;
            String rawHash = CoverImages.hash(embedded);
            String known = embeddedHashes.get(rawHash);
            if (known != null) {
                synchronized (LocalCovers.class) {
                    if (CoverImages.coverFile(directory, known).isFile()) {
                        String key = isUserCover(preferences, audio) ? PREVIOUS_PREFIX + audio.getName() : audio.getName();
                        preferences.edit().putString(key, known).apply();
                        firstTrackRequests.removeIf(req -> req.endsWith('/' + audio.getName()));
                        return known;
                    }
                }
            }
            byte[] bytes = CoverImages.square(embedded);
            String hash = storeAndRecord(bytes, (prefs, stored) -> {
                String key = isUserCover(prefs, audio) ? PREVIOUS_PREFIX + audio.getName() : audio.getName();
                prefs.edit().putString(key, stored).apply();
            });
            if (hash != null) {
                if (embeddedHashes.size() >= MAX_EMBEDDED_HASHES) embeddedHashes.clear();
                embeddedHashes.put(rawHash, hash);
                firstTrackRequests.removeIf(req -> req.endsWith('/' + audio.getName()));
            }
            return hash;
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not store the embedded cover of " + audio, ex);
            return null;
        }
    }

    /** Extracts and stores the picture embedded in an audio file, if it has one. Blocks: call it off the main thread. */
    private static String extractEmbeddedCover(SharedPreferences preferences, File audio) {
        if (audio == null || !audio.isFile()) return null;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(audio.getPath());
            byte[] embedded = retriever.getEmbeddedPicture();
            if (embedded == null || embedded.length == 0) return null;
            return keepEmbedded(preferences, audio, embedded);
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printInfo(() -> "Could not read the embedded cover of " + audio.getName() + ": " + ex);
            return null;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * BlurringPlayerArtworkLoader falls back to this URL when directImage() is null.
     * Lists and the player share the same cover file, including for user-picked covers.
     *
     * @param track The {@code Track} made from a local file.
     */
    public static void addCoverUrl(Object track) {
        squareStoredCoversOnce();
        try {
            Object urn = track.getClass().getMethod("getTrackUrn").invoke(track);
            File audio = (File) urn.getClass().getMethod("getFile").invoke(urn);
            SharedPreferences preferences = preferences();
            File directory = directory();
            String hash = preferences == null || directory == null ? null : preferences.getString(audio.getName(), null);
            if (hash == null) return;
            File cover = CoverImages.coverFile(directory, hash);
            if (!cover.isFile()) return;
            Field field = track.getClass().getDeclaredField("imageUrlTemplate");
            field.setAccessible(true);
            if (field.get(track) == null || isUserCover(preferences, audio)) {
                field.set(track, Uri.fromFile(cover).toString());
            }
        } catch (Exception ex) {
            Logger.printException(() -> "Could not set the cover address", ex);
        }
    }

    private static synchronized byte[] read(String hash) throws Exception {
        byte[] bytes = memory.get(hash);
        if (bytes != null) return bytes;
        File directory = directory();
        if (directory == null) return null;
        File file = CoverImages.coverFile(directory, hash);
        if (!file.isFile()) return null;
        bytes = Files.readAllBytes(file.toPath());
        memory.put(hash, bytes);
        return bytes;
    }

    /** The size SoundCloud's artwork links are asked for in small lists: 100 by 100 pixels. */
    private static final String THUMBNAIL_SIZE = "large";

    /**
     * A small picture of a playlist cover, for lists that Arsound draws itself. Blocks: call it off the main thread.
     *
     * @param address What {@link #playlistArtwork} gave: the address of a file on the phone, or SoundCloud's link
     *                with the size left open.
     * @param side    About how many pixels wide the picture is shown.
     * @return The picture, or null if there is none or it cannot be loaded (for example without a network).
     */
    static Bitmap thumbnail(String address, int side) {
        if (address == null || address.isEmpty()) return null;
        try {
            byte[] bytes = address.startsWith("file:")
                    ? Files.readAllBytes(new File(Uri.parse(address).getPath()).toPath())
                    : CoverImages.download(address.replace("{size}", THUMBNAIL_SIZE));
            return CoverImages.decodeThumbnail(bytes, side);
        } catch (IOException ex) {
            // No network or SoundCloud is switched off: the list keeps its placeholder.
            Logger.printInfo(() -> "No thumbnail for " + address + ": " + ex);
            return null;
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not load the thumbnail of " + address, ex);
            return null;
        }
    }

    /** A small picture of an imported track's cover (stored or embedded). Blocks: call it off the main thread. */
    static Bitmap thumbnailForAudio(File audio, int side) {
        if (audio == null) return null;
        try {
            SharedPreferences preferences = preferences();
            String hash = preferences == null ? null : preferences.getString(audio.getName(), null);
            byte[] bytes = hash == null ? null : read(hash);
            if (bytes == null && preferences != null && !isUserCover(preferences, audio)) {
                hash = extractEmbeddedCover(preferences, audio);
                if (hash != null) bytes = read(hash);
            }
            return bytes == null ? null : CoverImages.decodeThumbnail(bytes, side);
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printInfo(() -> "No thumbnail for audio " + audio.getName() + ": " + ex);
            return null;
        }
    }

    /** Downloads a cover for an imported file. Blocks: call it off the main thread. */
    public static void save(File audio, String imageUrl) {
        if (audio == null || imageUrl == null || imageUrl.isEmpty()) return;
        try {
            byte[] bytes = CoverImages.square(CoverImages.download(imageUrl));
            String hash = storeAndRecord(bytes, (preferences, stored) -> {
                // A cover picked by the user stays; the found one is given back if the user removes it.
                String key = isUserCover(preferences, audio) ? PREVIOUS_PREFIX + audio.getName() : audio.getName();
                preferences.edit().putString(key, stored).apply();
            });
            if (hash == null) return;
            Logger.printInfo(() -> "Cover saved for " + audio.getName() + ": " + hash + ", " + bytes.length + " bytes");
            LocalTrackLoader.forget(audio);
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not save the cover of " + audio, ex);
        }
    }

    /**
     * Sets a picture picked by the user as the cover of an imported file, in lists and in the player.
     * Blocks: call it off the main thread.
     */
    public static boolean setUserCover(File audio, byte[] image) {
        return setUserCoverWithMedia(audio, image, null);
    }

    /**
     * Sets a photo, GIF/animated WebP, or video picked by the user as the cover of an imported file.
     * Streams from {@code uri} to disk so videos of any size are handled without loading them into memory.
     * Blocks: call it off the main thread.
     */
    public static boolean setUserCoverFromUri(Context context, File audio, Uri uri) {
        if (context == null || audio == null || uri == null) return false;
        File temp = null;
        try {
            temp = File.createTempFile("arsound-cover-", ".tmp", context.getCacheDir());
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 OutputStream output = new FileOutputStream(temp)) {
                if (input == null) return false;
                byte[] buffer = new byte[64 * 1024];
                long copied = 0;
                for (int read; (read = input.read(buffer)) != -1; ) {
                    output.write(buffer, 0, read);
                    copied += read;
                }
                if (copied == 0) return false;
            }

            // 1. Standard image or animated image (GIF / animated WebP / AVIF).
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(temp.getPath(), bounds);
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                if (isAnimatedImage(temp)) {
                    byte[] poster = decodeStillPoster(temp);
                    if (poster == null) return false;
                    String mediaName = storeMediaFile(temp, CoverImages.ANIM_EXTENSION);
                    if (mediaName == null) return false;
                    return setUserCoverWithMedia(audio, poster, mediaName);
                }
                byte[] bytes = Files.readAllBytes(temp.toPath());
                return setUserCoverWithMedia(audio, bytes, null);
            }

            // 2. HEIC / AVIF still or animated image decoded via ImageDecoder (API 28+).
            byte[] decodedImage = decodeWithImageDecoder(temp);
            if (decodedImage != null) {
                String mediaName = isAnimatedImage(temp) ? storeMediaFile(temp, CoverImages.ANIM_EXTENSION) : null;
                return setUserCoverWithMedia(audio, decodedImage, mediaName);
            }

            // 3. Video (MP4, WebM, MKV, MOV, etc.): extract a poster frame for lists/notifications and keep the video.
            byte[] frame = extractVideoPoster(temp);
            if (frame == null) {
                Logger.printInfo(() -> "Picked cover is neither a readable image nor a supported video");
                return false;
            }
            String mediaName = storeMediaFile(temp, CoverImages.VIDEO_EXTENSION);
            if (mediaName == null) return false;
            return setUserCoverWithMedia(audio, frame, mediaName);
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not set the cover of " + audio, ex);
            return false;
        } finally {
            if (temp != null) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    private static boolean setUserCoverWithMedia(File audio, byte[] posterImage, String animatedMediaName) {
        try {
            String hash = storeAndRecord(CoverImages.square(posterImage), (preferences, stored) -> {
                SharedPreferences.Editor editor = preferences.edit();
                String previous = preferences.getString(audio.getName(), null);
                if (previous != null && !isUserCover(preferences, audio)) editor.putString(PREVIOUS_PREFIX + audio.getName(), previous);
                editor.putString(audio.getName(), stored).putBoolean(USER_PREFIX + audio.getName(), true);
                if (animatedMediaName != null) editor.putString(ANIM_PREFIX + audio.getName(), animatedMediaName);
                else editor.remove(ANIM_PREFIX + audio.getName());
                editor.commit();
            });
            if (hash == null) return false;
            removeUnused();
            LocalTrackLoader.forget(audio);
            ImportedTrackPicker.forgetCover(audio);
            firstTrackRequests.removeIf(req -> req.endsWith('/' + audio.getName()));
            app.revanced.extension.soundcloud.player.AnimatedTrackCover.onCoverChanged(audio);
            Logger.printInfo(() -> "User cover set for " + audio.getName() + ": " + hash
                    + (animatedMediaName == null ? "" : " (animated: " + animatedMediaName + ")"));
            return true;
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not set the cover of " + audio, ex);
            return false;
        }
    }

    private static synchronized String storeMediaFile(File source, String extension) throws Exception {
        File directory = directory();
        if (directory == null) return null;
        String hash = CoverImages.hashFile(source);
        String fileName = hash + extension;
        File target = CoverImages.animatedCoverFile(directory, fileName);
        if (target.isFile() && target.length() == source.length()) return fileName;
        File part = new File(directory, fileName + ".tmp");
        try (InputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(part)) {
            byte[] buffer = new byte[64 * 1024];
            for (int read; (read = input.read(buffer)) != -1; ) {
                output.write(buffer, 0, read);
            }
            output.getFD().sync();
        } catch (IOException ex) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw ex;
        }
        if (target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
        if (!part.renameTo(target)) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new IOException("Could not move animated cover into place: " + target);
        }
        return fileName;
    }

    private static boolean isAnimatedImage(File file) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false;
        if (app.revanced.extension.soundcloud.shared.AnimatedImageProbe.isStillJpegOrPng(file)) return false;
        boolean headerAnimated = app.revanced.extension.soundcloud.shared.AnimatedImageProbe.hasAnimatedHeader(file);
        try {
            boolean[] infoAnimated = new boolean[1];
            Drawable drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file), (decoder, info, source) -> {
                infoAnimated[0] = info.isAnimated();
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                int longSide = Math.max(w, h);
                if (longSide > 128) {
                    float scale = 128f / longSide;
                    decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                }
            });
            return infoAnimated[0] || drawable instanceof AnimatedImageDrawable;
        } catch (Exception | OutOfMemoryError ex) {
            if (!headerAnimated) return false;
            Logger.printInfo(() -> "Animated cover probe fallback for " + file.getName() + ": " + ex);
            try {
                boolean[] infoAnimated = new boolean[1];
                Drawable drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file),
                        (decoder, info, source) -> infoAnimated[0] = info.isAnimated());
                return infoAnimated[0] || drawable instanceof AnimatedImageDrawable;
            } catch (Exception | OutOfMemoryError fallbackEx) {
                Logger.printInfo(() -> "Animated cover probe failed for " + file.getName() + ": " + fallbackEx);
                return false;
            }
        }
    }

    private static byte[] decodeStillPoster(File file) {
        Bitmap bitmap = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), bounds);
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1280) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            bitmap = BitmapFactory.decodeFile(file.getPath(), opts);
            if (bitmap == null) return decodeWithImageDecoder(file);
            return compressJpeg(bitmap);
        } catch (Exception | OutOfMemoryError ex) {
            return null;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    private static byte[] decodeWithImageDecoder(File file) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null;
        Bitmap bitmap = null;
        try {
            bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                int longSide = Math.max(w, h);
                if (longSide > 1280) {
                    float scale = 1280f / longSide;
                    decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                }
            });
            return bitmap == null ? null : compressJpeg(bitmap);
        } catch (Exception | OutOfMemoryError ex) {
            return null;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    private static byte[] extractVideoPoster(File file) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Bitmap frame = null;
        try {
            retriever.setDataSource(file.getPath());
            if (!"yes".equals(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))) return null;
            long duration = 0;
            try {
                duration = Long.parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            } catch (RuntimeException ignored) {
            }
            long atUs = duration > 2500 ? 1_000_000L : 0L;
            frame = retriever.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null) frame = retriever.getFrameAtTime();
            return frame == null ? null : compressJpeg(frame);
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not extract video cover frame", ex);
            return null;
        } finally {
            if (frame != null) frame.recycle();
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static byte[] compressJpeg(Bitmap bitmap) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        boolean ok = bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output);
        return ok ? output.toByteArray() : null;
    }

    /** Returns the animated cover of an imported audio file, or null if it has only a static cover. */
    public static AnimatedCover animatedCoverFor(File audio) {
        if (audio == null) return null;
        SharedPreferences preferences = preferences();
        File directory = directory();
        if (preferences == null || directory == null) return null;
        String fileName = preferences.getString(ANIM_PREFIX + audio.getName(), null);
        if (fileName == null || fileName.isEmpty()) return null;
        File file = CoverImages.animatedCoverFile(directory, fileName);
        if (!file.isFile()) return null;
        return new AnimatedCover(file, CoverImages.isVideoFileName(fileName));
    }

    /** Decodes a local track URN string to its imported audio file, or null for non-local tracks. */
    public static File localFileForUrnText(String urn) {
        return Urns.decodeLocalFileUrn(urn);
    }

    public static boolean hasUserCover(File audio) {
        SharedPreferences preferences = preferences();
        return preferences != null && isUserCover(preferences, audio);
    }

    /** Removes the cover picked by the user: the file shows its own picture or the saved cover again. */
    public static void removeUserCover(File audio) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return;
        String previous = preferences.getString(PREVIOUS_PREFIX + audio.getName(), null);
        SharedPreferences.Editor editor = preferences.edit()
                .remove(USER_PREFIX + audio.getName())
                .remove(PREVIOUS_PREFIX + audio.getName())
                .remove(ANIM_PREFIX + audio.getName());
        if (previous != null) {
            editor.putString(audio.getName(), previous);
        } else {
            editor.remove(audio.getName());
        }
        editor.commit();
        removeUnused();
        LocalTrackLoader.forget(audio);
        ImportedTrackPicker.forgetCover(audio);
        app.revanced.extension.soundcloud.player.AnimatedTrackCover.onCoverChanged(audio);
        Logger.printInfo(() -> "User cover removed for " + audio.getName());
    }

    /** Notes where a stored cover is used. */
    private interface Reference {
        void record(SharedPreferences preferences, String hash);
    }

    /**
     * Stores a cover and notes where it is used in one step under the lock of {@link #removeUnused()}:
     * a cover written but not noted yet would be taken for unused and deleted.
     *
     * @return The hash, or null without a context.
     */
    private static synchronized String storeAndRecord(byte[] bytes, Reference reference) throws Exception {
        String hash = store(bytes);
        SharedPreferences preferences = preferences();
        if (hash == null || preferences == null) return null;
        reference.record(preferences, hash);
        return hash;
    }

    /**
     * Writes a cover once, named by its hash. Call it under the lock of {@link #removeUnused()}.
     *
     * @return The hash, or null without a context.
     */
    private static String store(byte[] bytes) throws Exception {
        String hash = CoverImages.hash(bytes);
        File directory = directory();
        if (directory == null) return null;
        File file = CoverImages.coverFile(directory, hash);
        // The same cover of another track of the album is already there, unless it was cut short.
        if (file.isFile() && file.length() == bytes.length) return hash;
        // Written aside and moved, so a file under the final name is never half written. A part file
        // left by a killed process is removed with the unused covers.
        AtomicFiles.write(new File(directory, hash + ".tmp"), file, bytes);
        return hash;
    }

    // region Playlist covers

    /** Playlist urn to the address of its cover file, read once from the preferences. */
    private static volatile Map<String, String> playlistCovers;

    private static Map<String, String> playlistCovers() {
        Map<String, String> covers = playlistCovers;
        if (covers != null) return covers;
        covers = new ConcurrentHashMap<>();
        SharedPreferences preferences = preferences();
        File directory = directory();
        if (preferences == null || directory == null) return covers;
        for (Map.Entry<String, ?> entry : preferences.getAll().entrySet()) {
            if (!entry.getKey().startsWith(PLAYLIST_PREFIX)) continue;
            File file = CoverImages.coverFile(directory, String.valueOf(entry.getValue()));
            if (file.isFile()) {
                covers.put(entry.getKey().substring(PLAYLIST_PREFIX.length()), Uri.fromFile(file).toString());
            }
        }
        playlistCovers = covers;
        return covers;
    }

    private static volatile Field artworkField;
    private static volatile Field urnField;

    /**
     * Injection point: replaces {@code Playlist.getArtworkImageUrl()}, which has no spare register
     * for the original value. The header of the playlist screen and the cards of the library load
     * the playlist picture by this address.
     *
     * @return The cover set on this device, otherwise SoundCloud's artwork.
     */
    public static String playlistArtwork(Object playlist) {
        try {
            Map<String, String> covers = playlistCovers();
            String urn = playlistUrn(playlist);
            String cover = covers.isEmpty() ? null : covers.get(urn);
            if (cover != null) return cover;
            String remote = remoteArtwork(playlist, urn);
            String copy = offlineCopy(urn, remote);
            return copy != null ? copy : remote;
        } catch (Exception ex) {
            Logger.printException(() -> "Could not give the playlist cover", ex);
            return null;
        }
    }

    private static String playlistUrn(Object playlist) throws Exception {
        if (artworkField == null) {
            Field urn = playlist.getClass().getDeclaredField("urn");
            urn.setAccessible(true);
            urnField = urn;
            Field artwork = playlist.getClass().getDeclaredField("artworkImageUrl");
            artwork.setAccessible(true);
            artworkField = artwork;
        }
        return String.valueOf(urnField.get(playlist));
    }

    /** SoundCloud's artwork of the playlist, otherwise the cover of its first track added on the phone. */
    private static String remoteArtwork(Object playlist, String urn) throws Exception {
        String artwork = (String) artworkField.get(playlist);
        return artwork != null && !artwork.isEmpty() ? artwork : firstTrackCover(urn);
    }

    /** Marks the cover of a playlist taken from its first track added on the phone: entry, then address. */
    private static final String FIRST_TRACK_PREFIX = "first:";
    private static final Set<String> firstTrackRequests = ConcurrentHashMap.newKeySet();
    /** Playlists whose first track is being compared with the remembered one in the background. */
    private static final Set<String> firstTrackChecks = ConcurrentHashMap.newKeySet();
    /** Playlists asked for again while their check runs: it may have read the list before a change. */
    private static final Set<String> firstTrackRechecks = ConcurrentHashMap.newKeySet();
    /** When the first track of each playlist was last compared, on the elapsed-time clock. */
    private static final Map<String, Long> firstTrackCheckedAt = new ConcurrentHashMap<>();
    private static final long FIRST_TRACK_CHECK_MS = 3_000;

    /**
     * SoundCloud gives a playlist the artwork of its first track, but only for tracks on the server.
     * A playlist made of tracks added on the phone gets the cover of its first such track instead.
     * The address is found once in the background and remembered.
     * <p>
     * This runs whenever a screen binds the playlist, often on the main thread, so it only reads the
     * remembered address. The list of tracks, which can mean listing the import folder, is read in
     * the background and the screen is told if the cover changes.
     *
     * @return The remembered address, or null until it is found.
     */
    private static String firstTrackCover(String playlistUrn) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return null;
        String address = rememberedAddress(preferences.getString(FIRST_TRACK_PREFIX + playlistUrn, null));
        checkFirstTrack(preferences, playlistUrn);
        return address;
    }

    /** @return The address in a remembered value (entry, then address), or null if none or its file is gone. */
    private static String rememberedAddress(String saved) {
        int separator = saved == null ? -1 : saved.indexOf('\n');
        String address = separator > 0 ? saved.substring(separator + 1) : null;
        // A cover file of an imported track goes away with its album.
        boolean present = address != null && (!address.startsWith("file:") || coverFileExists(address));
        return present ? address : null;
    }

    /** Whether a cover file is there, asked of the file system at most every half minute per file: cells bind often. */
    private static boolean coverFileExists(String address) {
        long now = SystemClock.elapsedRealtime();
        long[] known = coverFileChecks.get(address);
        if (known != null && now - known[0] < COVER_FILE_CHECK_MS) return known[1] != 0;
        boolean exists = new File(Uri.parse(address).getPath()).isFile();
        if (coverFileChecks.size() > 4096) {
            // Old answers are no longer fresh: dropping them keeps the map from growing for the process's life.
            long stale = now - COVER_FILE_CHECK_MS;
            coverFileChecks.entrySet().removeIf(entry -> entry.getValue()[0] < stale);
        }
        coverFileChecks.put(address, new long[]{now, exists ? 1 : 0});
        return exists;
    }

    private static final java.util.Map<String, long[]> coverFileChecks = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long COVER_FILE_CHECK_MS = 30_000;

    /** Compares the first track of a playlist with the remembered one in the background, one check at a time. */
    private static void checkFirstTrack(SharedPreferences preferences, String playlistUrn) {
        // Every bind of a cell asks, many times a second while a list scrolls: a fresh check is enough.
        // A change of the tracks drops the freshness, see onPlaylistChanged.
        long now = SystemClock.elapsedRealtime();
        Long checkedAt = firstTrackCheckedAt.get(playlistUrn);
        if (checkedAt != null && now - checkedAt < FIRST_TRACK_CHECK_MS) return;
        if (!firstTrackChecks.add(playlistUrn)) return;
        firstTrackCheckedAt.put(playlistUrn, now);
        Utils.runOnBackgroundThread(() -> {
            try {
                updateFirstTrackCover(preferences, playlistUrn);
            } catch (Exception | OutOfMemoryError ex) {
                Logger.printException(() -> "Could not check the first track cover of " + playlistUrn, ex);
            } finally {
                firstTrackChecks.remove(playlistUrn);
                // The tracks changed while this check read them: compared again with the new list.
                if (firstTrackRechecks.remove(playlistUrn)) {
                    firstTrackCheckedAt.remove(playlistUrn);
                    checkFirstTrack(preferences, playlistUrn);
                }
            }
        });
    }

    /** Called when the tracks of a playlist changed: its first track is compared again at the next bind. */
    static void onPlaylistChanged(String playlistUrn) {
        firstTrackCheckedAt.remove(playlistUrn);
        if (firstTrackChecks.contains(playlistUrn)) firstTrackRechecks.add(playlistUrn);
    }

    private static void updateFirstTrackCover(SharedPreferences preferences, String playlistUrn) {
        List<String> entries = LocalAdditions.getShownEntries(playlistUrn);
        String key = FIRST_TRACK_PREFIX + playlistUrn;
        String saved = preferences.getString(key, null);
        if (entries.isEmpty()) {
            // The playlist lost its tracks: the cover of the first one goes too, and is looked for again if tracks come back.
            if (saved != null) {
                preferences.edit().remove(key).apply();
                firstTrackRequests.removeIf(request -> request.startsWith(playlistUrn + '\n'));
                Utils.runOnMainThread(() -> LocalAdditions.notifyPlaylistChanged(playlistUrn));
            }
            return;
        }
        String first = entries.get(0);
        if (rememberedAddress(saved) != null && saved.substring(0, saved.indexOf('\n')).equals(first)) return;
        if (firstTrackRequests.add(playlistUrn + '\n' + first)) findFirstTrackCover(preferences, playlistUrn, first);
    }

    private static void findFirstTrackCover(SharedPreferences preferences, String playlistUrn, String entry) {
        String requestKey = playlistUrn + '\n' + entry;
        boolean foundCover = false;
        try {
            String address = null;
            if (entry.startsWith("file:")) {
                File audio = new File(entry.substring(5));
                File directory = directory();
                String hash = preferences.getString(audio.getName(), null);
                if (directory != null && (hash == null || !CoverImages.coverFile(directory, hash).isFile())) {
                    hash = extractEmbeddedCover(preferences, audio);
                }
                if (hash != null && directory != null && CoverImages.coverFile(directory, hash).isFile()) {
                    address = CoverImages.fileAddress(directory, hash);
                }
            } else {
                String id = app.revanced.extension.soundcloud.download.DownloadTrackPatch.parseTrackId(entry);
                String[] response = id == null ? null
                        : app.revanced.extension.soundcloud.download.DownloadTrackPatch.apiGet("https://api-v2.soundcloud.com/tracks/" + id);
                if (response != null && response[1] != null) {
                    org.json.JSONObject track = new org.json.JSONObject(response[1]);
                    String url = track.optString("artwork_url", "");
                    if (url.isEmpty() || "null".equals(url)) {
                        org.json.JSONObject user = track.optJSONObject("user");
                        url = user == null ? "" : user.optString("avatar_url", "");
                    }
                    // SoundCloud loads artwork by a template with the size left open.
                    if (!url.isEmpty() && !"null".equals(url)) address = url.replace("-large.", "-{size}.");
                }
            }
            if (address == null) {
                Logger.printInfo(() -> "No cover for the first track of " + playlistUrn);
                return;
            }
            foundCover = true;
            String found = address;
            preferences.edit().putString(FIRST_TRACK_PREFIX + playlistUrn, entry + '\n' + address).apply();
            Logger.printInfo(() -> "Playlist " + playlistUrn + " takes the cover of its first track: " + found);
            Utils.runOnMainThread(() -> LocalAdditions.notifyPlaylistChanged(playlistUrn));
        } catch (IOException ex) {
            // Without a network the cover is looked for again at the next start.
            Logger.printInfo(() -> "No first track cover of " + playlistUrn + " without a network: " + ex);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not find the first track cover of " + playlistUrn, ex);
        } finally {
            if (!foundCover) firstTrackRequests.remove(requestKey);
        }
    }

    /** The covers set on this device for playlists, playlist urn to the file of the cover. */
    static Map<String, File> playlistCoverFiles() {
        Map<String, File> files = new LinkedHashMap<>();
        SharedPreferences preferences = preferences();
        File directory = directory();
        if (preferences == null || directory == null) return files;
        for (Map.Entry<String, ?> entry : preferences.getAll().entrySet()) {
            if (!entry.getKey().startsWith(PLAYLIST_PREFIX)) continue;
            File file = CoverImages.coverFile(directory, String.valueOf(entry.getValue()));
            if (file.isFile()) files.put(entry.getKey().substring(PLAYLIST_PREFIX.length()), file);
        }
        return files;
    }

    public static boolean hasPlaylistCover(String playlistUrn) {
        return playlistCovers().containsKey(playlistUrn);
    }

    /** The cover set on this device for one playlist goes to another. */
    static void movePlaylistCover(String from, String to) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return;
        String stored = preferences.getString(PLAYLIST_PREFIX + from, null);
        if (stored == null) return;
        preferences.edit().remove(PLAYLIST_PREFIX + from).putString(PLAYLIST_PREFIX + to, stored).commit();
        String address = playlistCovers().remove(from);
        if (address != null) playlistCovers().put(to, address);
    }

    /** Sets the cover of a playlist on this device, or removes it for a null image. Blocks. */
    public static boolean setPlaylistCover(String playlistUrn, byte[] image) {
        try {
            SharedPreferences preferences = preferences();
            File directory = directory();
            if (preferences == null || directory == null) return false;
            if (image == null) {
                preferences.edit().remove(PLAYLIST_PREFIX + playlistUrn).commit();
                playlistCovers().remove(playlistUrn);
            } else {
                String hash = storeAndRecord(CoverImages.square(image), (prefs, stored) ->
                        prefs.edit().putString(PLAYLIST_PREFIX + playlistUrn, stored).commit());
                if (hash == null) return false;
                playlistCovers().put(playlistUrn, CoverImages.fileAddress(directory, hash));
            }
            removeUnused();
            Logger.printInfo(() -> "Playlist cover " + (image == null ? "removed" : "set") + " for " + playlistUrn);
            return true;
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not set the playlist cover", ex);
            return false;
        }
    }

    // endregion

    // region Offline copies of playlist covers

    /**
     * Library playlists show SoundCloud's artwork by its link, and the image cache does not keep it:
     * without a network the library had empty squares. A copy of each cover is kept here and given
     * instead of the link. Keys: the prefix and the playlist urn, the value is the cover hash.
     */
    private static final String OFFLINE_PREFIX = "offline:";
    /** The link each copy was made from: a playlist with another cover gets a new copy. */
    private static final String OFFLINE_SOURCE_PREFIX = "offline-source:";
    /** The size put into the link template: the playlist header shows the cover large. */
    private static final String OFFLINE_SIZE = "t500x500";
    /** Failed downloads in a row after which the network counts as gone. */
    private static final int OFFLINE_FAILURES_TO_STOP = 3;
    /** A copy that failed is tried again when the playlist is shown, at most this often. */
    private static final long OFFLINE_RETRY_MS = 60_000;

    /** Playlist urn to the link of the copy and the address of its file, read once from the preferences. */
    private static volatile Map<String, String[]> offlineCopies;
    /**
     * Library playlists still without an up-to-date copy, with the time of the last try. Android cuts
     * the network of an app in the background, so the copies missed at the start are made when the
     * library is on screen.
     */
    private static final Map<String, Long> offlineAttempts = new ConcurrentHashMap<>();

    private static Map<String, String[]> offlineCopies() {
        Map<String, String[]> copies = offlineCopies;
        if (copies != null) return copies;
        copies = new ConcurrentHashMap<>();
        SharedPreferences preferences = preferences();
        File directory = directory();
        if (preferences == null || directory == null) return copies;
        for (Map.Entry<String, ?> entry : preferences.getAll().entrySet()) {
            if (!entry.getKey().startsWith(OFFLINE_PREFIX)) continue;
            String urn = entry.getKey().substring(OFFLINE_PREFIX.length());
            File file = CoverImages.coverFile(directory, String.valueOf(entry.getValue()));
            String source = preferences.getString(OFFLINE_SOURCE_PREFIX + urn, null);
            if (file.isFile() && source != null) {
                copies.put(urn, new String[]{source, Uri.fromFile(file).toString()});
            }
        }
        offlineCopies = copies;
        return copies;
    }

    /**
     * @param remote The link SoundCloud would load.
     * @return The address of the stored copy, or null to load the link.
     */
    private static String offlineCopy(String urn, String remote) {
        // The cover of an imported file is on the phone already, and without artwork there is nothing to keep.
        if (remote == null || !remote.startsWith("http")) return null;
        String[] copy = offlineCopies().get(urn);
        // A library playlist whose copy is missing, or one that got another cover: the old copy stays
        // until the new one is downloaded.
        boolean stale = copy == null ? offlineAttempts.containsKey(urn) : !remote.equals(copy[0]);
        if (stale) tryOfflineCopy(urn, remote, copy != null);
        return copy == null ? null : copy[1];
    }

    private static void tryOfflineCopy(String urn, String remote, boolean redraw) {
        long now = System.currentTimeMillis();
        Long last = offlineAttempts.get(urn);
        if (last != null && now - last < OFFLINE_RETRY_MS) return;
        offlineAttempts.put(urn, now);
        Utils.runOnBackgroundThread(() -> {
            if (!saveOfflineCopy(urn, remote)) return;
            offlineAttempts.remove(urn);
            removeUnused();
            // The old copy is on screen; without one, the link was shown and nothing changes.
            if (redraw) Utils.runOnMainThread(() -> LocalAdditions.notifyPlaylistChanged(urn));
        });
    }

    /** Downloads the cover of a playlist and keeps it as its copy. Blocks. @return True if saved. */
    private static boolean saveOfflineCopy(String urn, String remote) {
        try {
            String hash = storeAndRecord(CoverImages.download(remote.replace("{size}", OFFLINE_SIZE)), (preferences, stored) ->
                    preferences.edit()
                            .putString(OFFLINE_PREFIX + urn, stored)
                            .putString(OFFLINE_SOURCE_PREFIX + urn, remote)
                            .commit());
            File directory = directory();
            if (hash == null || directory == null) return false;
            offlineCopies().put(urn, new String[]{remote, CoverImages.fileAddress(directory, hash)});
            return true;
        } catch (IOException ex) {
            // No network or SoundCloud is switched off: tried again later.
            Logger.printInfo(() -> "No copy of the cover of " + urn + " yet: " + ex);
            return false;
        } catch (Exception | OutOfMemoryError ex) {
            Logger.printException(() -> "Could not keep the cover of " + urn, ex);
            return false;
        }
    }

    /**
     * Keeps a copy of the cover of every library playlist: downloads the missing and changed ones and
     * removes the copies of playlists no longer in the library. Blocks: call it off the main thread.
     *
     * @param playlists The {@code Playlist}s of the library.
     */
    public static void keepOfflineCopies(List<Object> playlists) {
        if (playlists.isEmpty()) return;
        Map<String, String> wanted = new LinkedHashMap<>();
        Set<String> library = new HashSet<>();
        for (Object playlist : playlists) {
            try {
                String urn = playlistUrn(playlist);
                library.add(urn);
                String remote = remoteArtwork(playlist, urn);
                String[] copy = offlineCopies().get(urn);
                if (remote != null && remote.startsWith("http") && (copy == null || !remote.equals(copy[0]))) {
                    wanted.put(urn, remote);
                }
            } catch (Exception ex) {
                Logger.printException(() -> "Could not read a library playlist cover", ex);
                return;
            }
        }

        int saved = 0, failures = 0;
        for (Map.Entry<String, String> entry : wanted.entrySet()) {
            String urn = entry.getKey();
            if (failures >= OFFLINE_FAILURES_TO_STOP) {
                // Not tried: tried as soon as the playlist is shown.
                offlineAttempts.put(urn, 0L);
            } else if (saveOfflineCopy(urn, entry.getValue())) {
                offlineAttempts.remove(urn);
                saved++;
                failures = 0;
            } else {
                offlineAttempts.put(urn, System.currentTimeMillis());
                failures++;
            }
        }

        SharedPreferences preferences = preferences();
        int removed = 0;
        if (preferences != null) {
            SharedPreferences.Editor editor = preferences.edit();
            for (String urn : offlineCopies().keySet()) {
                if (library.contains(urn)) continue;
                editor.remove(OFFLINE_PREFIX + urn).remove(OFFLINE_SOURCE_PREFIX + urn);
                offlineCopies().remove(urn);
                removed++;
            }
            editor.commit();
        }
        offlineAttempts.keySet().retainAll(library);
        if (saved > 0 || removed > 0) removeUnused();
        int total = library.size(), done = saved, gone = removed, missing = wanted.size() - saved;
        Logger.printInfo(() -> "Playlist covers kept for offline: " + total + " in library, downloaded " + done
                + ", not downloaded " + missing + ", removed " + gone);
    }

    // endregion

    // region Squaring old covers

    private static volatile boolean squaringChecked;

    /**
     * Covers saved before they were cut to a square keep the black bars of a video frame. They are
     * cut once, in the background; the tracks then load their cover address again.
     */
    private static void squareStoredCoversOnce() {
        if (squaringChecked) return;
        squaringChecked = true;
        SharedPreferences preferences = preferences();
        if (preferences == null || preferences.getBoolean(SQUARED_KEY, false)) return;
        Utils.runOnBackgroundThread(LocalCovers::squareStoredCovers);
    }

    private static synchronized void squareStoredCovers() {
        SharedPreferences preferences = preferences();
        File directory = directory();
        if (preferences == null || directory == null) return;
        // Old hash to the hash of the square copy.
        Map<String, String> replaced = new HashMap<>();
        File[] covers = directory.listFiles();
        if (covers != null) {
            for (File cover : covers) {
                // A part file of a killed process is not a cover.
                if (!CoverImages.isCoverFile(cover)) continue;
                try {
                    byte[] image = Files.readAllBytes(cover.toPath());
                    byte[] bytes = CoverImages.square(image);
                    if (bytes == image) continue;
                    String hash = store(bytes);
                    if (hash != null) replaced.put(CoverImages.hashOf(cover), hash);
                } catch (Exception | OutOfMemoryError ex) {
                    Logger.printException(() -> "Could not cut the cover " + cover, ex);
                }
            }
        }
        SharedPreferences.Editor editor = preferences.edit();
        for (Map.Entry<String, ?> entry : preferences.getAll().entrySet()) {
            String hash = replaced.get(String.valueOf(entry.getValue()));
            if (hash != null) editor.putString(entry.getKey(), hash);
        }
        editor.putBoolean(SQUARED_KEY, true).commit();
        for (String hash : replaced.keySet()) memory.remove(hash);
        playlistCovers = null;
        offlineCopies = null;
        removeUnused();
        Logger.printInfo(() -> "Stored covers cut to a square: " + replaced.size());
        if (!replaced.isEmpty()) LocalTrackLoader.clearCache();
    }

    // endregion

    /**
     * Returns the stored cover file addressed by a {@code file:} URL, if it lies directly inside the cover
     * directory. Used by the notification image provider, which otherwise only accepts HTTP(S) URLs.
     *
     * @return The cover file, or null if the URL is not a local cover in this app's cover directory.
     */
    public static File coverFileForUrl(File filesDir, String url) {
        if (filesDir == null || url == null || url.isEmpty()) return null;
        try {
            java.net.URI uri = new java.net.URI(url);
            if (!"file".equalsIgnoreCase(uri.getScheme())) return null;
            String host = uri.getHost();
            // UriToUrlMapperKt.d may emit "file://null/..." when the original file: URI had no host.
            if (host != null && !host.isEmpty() && !"null".equals(host)) return null;
            String path = uri.getPath();
            if (path == null || path.isEmpty()) return null;
            File coversDir = new File(filesDir, DIRECTORY).getCanonicalFile();
            File candidate = new File(path).getCanonicalFile();
            if (!coversDir.equals(candidate.getParentFile())) return null;
            if (!CoverImages.isCoverFile(candidate) || !candidate.isFile()) return null;
            return candidate;
        } catch (Exception ex) {
            return null;
        }
    }

    public static boolean hasCover(File audio) {
        SharedPreferences preferences = preferences();
        return preferences != null && preferences.contains(audio.getName());
    }

    /** Forgets the cover of a deleted file and removes covers nothing uses any more. */
    public static void onDeleted(File audio) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return;
        // Applied, not committed: removeUnused reads the preferences in memory. Both callers (the delete of the
        // local music screen and the clean-up of unplayed downloads) run in the background; a caller on the main
        // thread would have to move removeUnused off it, as it lists the folder of covers.
        preferences.edit().remove(audio.getName()).remove(USER_PREFIX + audio.getName())
                .remove(PREVIOUS_PREFIX + audio.getName()).remove(ANIM_PREFIX + audio.getName()).apply();
        removeUnused();
    }

    /** Removes the cover files no track or playlist uses. */
    private static synchronized void removeUnused() {
        SharedPreferences preferences = preferences();
        File directory = directory();
        if (preferences == null || directory == null) return;
        Set<String> used = new HashSet<>();
        for (Object value : preferences.getAll().values()) used.add(String.valueOf(value));
        File[] covers = directory.listFiles();
        if (covers == null) return;
        for (File cover : covers) {
            if (CoverImages.isAnimatedCoverFile(cover)) {
                if (used.contains(cover.getName())) continue;
                //noinspection ResultOfMethodCallIgnored
                cover.delete();
                continue;
            }
            String hash = CoverImages.hashOf(cover);
            if (used.contains(hash)) continue;
            memory.remove(hash);
            embeddedHashes.values().removeIf(hash::equals);
            //noinspection ResultOfMethodCallIgnored
            cover.delete();
        }
    }
}
