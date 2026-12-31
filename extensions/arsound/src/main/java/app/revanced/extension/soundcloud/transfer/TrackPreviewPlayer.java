package app.revanced.extension.soundcloud.transfer;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import java.io.File;
import java.util.Collections;
import java.util.Map;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.download.ClientProfiles;
import app.revanced.extension.soundcloud.download.HlsDownloader;

/**
 * Lightweight preview player for comparing unmatched SoundCloud track candidates inside a dialog.
 * Resolves a playable stream URL off the main thread, assembles HLS (including fMP4 AAC playlists that stock
 * {@link MediaPlayer} rejects with -1007) into a short local preview file, requests transient audio focus so
 * SoundCloud's main player pauses politely, and cleans up all temp files and resources on stop or dismissal.
 */
public final class TrackPreviewPlayer {
    public enum State { IDLE, LOADING, PLAYING }

    public interface Listener {
        /** Called on the main thread when the active preview track or its state changes. */
        void onState(String trackId, State state);
    }

    private final Context appContext;
    private final Listener listener;
    private final AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private final AudioManager.OnAudioFocusChangeListener focusListener = focusChange -> {
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            Utils.runOnMainThread(this::stop);
        }
    };

    private MediaPlayer player;
    private File activeTempFile;
    private String activeTrackId = "";
    private State state = State.IDLE;
    private volatile int generation;
    private volatile boolean released;

    public TrackPreviewPlayer(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        Utils.runOnBackgroundThread(() -> HlsDownloader.sweepPreviewFiles(appContext));
    }

    public String activeTrackId() {
        return activeTrackId;
    }

    public State state() {
        return state;
    }

    /** Toggles preview playback for {@code trackId}: stops if already loading/playing, otherwise starts it. */
    public void toggle(String trackId) {
        if (released || trackId == null || trackId.isEmpty()) return;
        if (trackId.equals(activeTrackId) && state != State.IDLE) {
            stop();
            return;
        }
        start(trackId);
    }

    private void start(String trackId) {
        releaseMediaPlayer();
        int gen = ++generation;
        activeTrackId = trackId;
        state = State.LOADING;
        notifyListener();

        Utils.runOnBackgroundThread(() -> {
            String url = null;
            File localFile = null;
            try {
                url = ClientProfiles.resolveFullPlayableUrl(trackId);
                if (url != null && !url.isEmpty() && ClientProfiles.isHlsUrl(url)) {
                    // Android MediaPlayer (NuPlayer) fails with error -1007 on SoundCloud's fMP4 AAC HLS playlists
                    // (#EXT-X-MAP + .m4s). Assemble the first ~4 segments into a standard local .m4a/.mp3 file instead.
                    localFile = HlsDownloader.assemblePreview(appContext, trackId, url,
                            () -> released || gen != generation);
                }
            } catch (Exception ex) {
                Logger.printInfo(() -> "Preview: could not prepare preview for " + trackId + ": " + ex);
            }
            String streamUrl = url;
            File preparedFile = localFile;
            Utils.runOnMainThread(() -> {
                if (released || gen != generation) {
                    deleteQuietly(preparedFile);
                    return;
                }
                if (preparedFile != null) {
                    prepareAndPlayLocal(gen, trackId, preparedFile);
                    return;
                }
                if (streamUrl == null || streamUrl.isEmpty() || ClientProfiles.isHlsUrl(streamUrl)) {
                    ClientProfiles.invalidatePlayableCache(trackId);
                    failPreview(gen, text("Не удалось загрузить предпрослушивание", "Could not load preview"));
                    return;
                }
                prepareAndPlayRemote(gen, trackId, streamUrl);
            });
        });
    }

    private void prepareAndPlayLocal(int gen, String trackId, File localFile) {
        MediaPlayer mp = null;
        try {
            requestFocus();
            mp = createMediaPlayer();
            mp.setDataSource(localFile.getAbsolutePath());
            activeTempFile = localFile;
            attachListenersAndPrepare(mp, gen, trackId, null);
        } catch (Exception ex) {
            safeRelease(mp);
            deleteActiveTempFile();
            Logger.printInfo(() -> "Preview: local prepare failed for " + trackId + ": " + ex);
            failPreview(gen, text("Не удалось воспроизвести трек", "Could not play track"));
        }
    }

    private void prepareAndPlayRemote(int gen, String trackId, String streamUrl) {
        MediaPlayer mp = null;
        try {
            requestFocus();
            mp = createMediaPlayer();
            Map<String, String> headers = Collections.singletonMap("User-Agent", ClientProfiles.previewUserAgent());
            mp.setDataSource(appContext, Uri.parse(streamUrl), headers);
            attachListenersAndPrepare(mp, gen, trackId, streamUrl);
        } catch (Exception ex) {
            safeRelease(mp);
            Logger.printInfo(() -> "Preview: remote prepare failed for " + trackId + ": " + ex);
            fallbackToDownloadedPreview(gen, trackId, streamUrl);
        }
    }

    private MediaPlayer createMediaPlayer() {
        MediaPlayer mp = new MediaPlayer();
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        return mp;
    }

    private void attachListenersAndPrepare(MediaPlayer mp, int gen, String trackId, String remoteUrlForFallback) {
        final MediaPlayer created = mp;
        mp.setOnPreparedListener(ready -> {
            if (released || gen != generation) {
                safeRelease(created);
                return;
            }
            try {
                ready.start();
                state = State.PLAYING;
                notifyListener();
            } catch (RuntimeException ex) {
                Logger.printInfo(() -> "Preview: start failed for " + trackId + ": " + ex);
                failPreview(gen, text("Не удалось воспроизвести трек", "Could not play track"));
            }
        });
        mp.setOnCompletionListener(done -> {
            if (gen == generation) stop();
        });
        mp.setOnErrorListener((ignored, what, extra) -> {
            Logger.printInfo(() -> "Preview: MediaPlayer error " + what + "/" + extra + " for " + trackId);
            if (gen != generation || released) return true;
            if (remoteUrlForFallback != null) {
                // Retry once by downloading the first chunk through DownloadHttp (works through proxies & Samsung quirks).
                releaseMediaPlayer();
                fallbackToDownloadedPreview(gen, trackId, remoteUrlForFallback);
                return true;
            }
            ClientProfiles.invalidatePlayableCache(trackId);
            failPreview(gen, text("Не удалось воспроизвести трек", "Could not play track"));
            return true;
        });
        player = mp;
        mp.prepareAsync();
    }

    private void fallbackToDownloadedPreview(int gen, String trackId, String streamUrl) {
        Utils.runOnBackgroundThread(() -> {
            File file = HlsDownloader.downloadProgressivePreview(appContext, trackId, streamUrl,
                    ClientProfiles.previewUserAgent(), () -> released || gen != generation);
            Utils.runOnMainThread(() -> {
                if (released || gen != generation) {
                    deleteQuietly(file);
                    return;
                }
                if (file == null) {
                    ClientProfiles.invalidatePlayableCache(trackId);
                    failPreview(gen, text("Не удалось воспроизвести трек", "Could not play track"));
                    return;
                }
                prepareAndPlayLocal(gen, trackId, file);
            });
        });
    }

    private void failPreview(int gen, String message) {
        if (gen != generation) return;
        stop();
        try {
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show();
        } catch (RuntimeException ignored) {
        }
    }

    /** Stops any active or loading preview and abandons audio focus. */
    public void stop() {
        generation++;
        releaseMediaPlayer();
        abandonFocus();
        boolean changed = !activeTrackId.isEmpty() || state != State.IDLE;
        activeTrackId = "";
        state = State.IDLE;
        if (changed && !released) notifyListener();
    }

    /** Permanently releases resources when the dialog is closed. */
    public void release() {
        if (released) return;
        released = true;
        generation++;
        releaseMediaPlayer();
        abandonFocus();
        activeTrackId = "";
        state = State.IDLE;
    }

    private void releaseMediaPlayer() {
        MediaPlayer mp = player;
        player = null;
        safeRelease(mp);
        deleteActiveTempFile();
    }

    private void deleteActiveTempFile() {
        File f = activeTempFile;
        activeTempFile = null;
        deleteQuietly(f);
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static void safeRelease(MediaPlayer mp) {
        if (mp == null) return;
        try {
            if (mp.isPlaying()) mp.stop();
        } catch (RuntimeException ignored) {
        }
        try {
            mp.reset();
        } catch (RuntimeException ignored) {
        }
        try {
            mp.release();
        } catch (RuntimeException ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void requestFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setOnAudioFocusChangeListener(focusListener)
                        .build();
                audioManager.requestAudioFocus(focusRequest);
            } else {
                audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
        } catch (RuntimeException ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void abandonFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
                focusRequest = null;
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void notifyListener() {
        if (listener != null) {
            try {
                listener.onState(activeTrackId, state);
            } catch (RuntimeException ignored) {
            }
        }
    }
}
