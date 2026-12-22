package app.revanced.extension.soundcloud.local;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.app.Activity;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;

/**
 * An invisible screen that opens the system file picker, imports the picked audio files and,
 * if a playlist is given, adds them to that playlist on this device.
 * <p>
 * It also picks a picture from the gallery as the cover of an imported track or of a playlist.
 */
@SuppressWarnings("unused")
public final class ImportActivity extends LocalActivity {
    private static final String EXTRA_PLAYLIST_URN = "arsound_playlist_urn";
    private static final String EXTRA_COVER_FILE = "arsound_cover_file";
    private static final String EXTRA_COVER_PLAYLIST = "arsound_cover_playlist";
    private static final int REQUEST_PICK = 1;
    private static final int REQUEST_COVER = 2;
    private static final int REQUEST_FOLDER = 3;
    private static final String EXTRA_WATCH_FOLDER = "arsound_watch_folder";
    private static final String EXTRA_EXPORT_PLAYLIST = "arsound_export_playlist";
    private static final String EXTRA_EXPORT_NAME = "arsound_export_name";
    private static final int REQUEST_EXPORT = 4;
    private static final String EXTRA_EXPORT_VERSION = "arsound_export_version";
    private static final int REQUEST_EXPORT_VERSION = 5;
    /** A picked picture bigger than this is refused: it is read into memory before it is made smaller. */
    private static final int MAX_PICTURE_BYTES = 32 * 1024 * 1024;

    /** Asks where to save a playlist as M3U8 ({@link PlaylistExport}); the file name is suggested. */
    static void exportPlaylist(Context context, String playlistUrn, String fileName) {
        try {
            context.startActivity(newIntent(context).putExtra(EXTRA_EXPORT_PLAYLIST, playlistUrn)
                    .putExtra(EXTRA_EXPORT_NAME, fileName));
        } catch (Exception ex) {
            Logger.printException(() -> "Could not open the save screen", ex);
        }
    }

    /** Asks where to save the current track's version as WAV ({@code player.VersionExporter}). */
    public static void exportVersion(Context context) {
        try {
            context.startActivity(newIntent(context).putExtra(EXTRA_EXPORT_VERSION, "1"));
        } catch (Exception ex) {
            Logger.printException(() -> "Could not open the version export screen", ex);
        }
    }

    /** Opens the folder picker for the watched folder. */
    public static void pickWatchFolder(Context context) {
        startForCover(context, EXTRA_WATCH_FOLDER, "1");
    }

    /**
     * Opens the file picker.
     *
     * @param playlistUrn The playlist to add the imported files to, or null to only import them.
     */
    public static void start(Context context, String playlistUrn) {
        try {
            Intent intent = newIntent(context);
            if (playlistUrn != null) intent.putExtra(EXTRA_PLAYLIST_URN, playlistUrn);
            context.startActivity(intent);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not open the import screen", ex);
        }
    }

    /** An intent for this screen; it starts a task of its own when the caller is not an activity. */
    private static Intent newIntent(Context context) {
        Intent intent = new Intent(context, ImportActivity.class);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    /** Opens the gallery to pick the cover of an imported file. */
    public static void pickTrackCover(Context context, File audio) {
        startForCover(context, EXTRA_COVER_FILE, audio.getPath());
    }

    /** Opens the gallery to pick the cover of a playlist on this device. */
    public static void pickPlaylistCover(Context context, String playlistUrn) {
        startForCover(context, EXTRA_COVER_PLAYLIST, playlistUrn);
    }

    private static void startForCover(Context context, String extra, String value) {
        try {
            context.startActivity(newIntent(context).putExtra(extra, value));
        } catch (Exception ex) {
            Logger.printException(() -> "Could not open the cover picker", ex);
        }
    }

    private boolean isCoverPick() {
        return getIntent().hasExtra(EXTRA_COVER_FILE) || getIntent().hasExtra(EXTRA_COVER_PLAYLIST);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) return;
        if (isCoverPick()) {
            openGallery();
            return;
        }
        if (getIntent().hasExtra(EXTRA_EXPORT_VERSION)) {
            try {
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("audio/wav")
                        .putExtra(Intent.EXTRA_TITLE, "arsound-version.wav"), REQUEST_EXPORT_VERSION);
            } catch (Exception ex) {
                Logger.printException(() -> "Could not open the save screen", ex);
                finish();
            }
            return;
        }
        if (getIntent().hasExtra(EXTRA_EXPORT_PLAYLIST)) {
            try {
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("audio/x-mpegurl")
                        .putExtra(Intent.EXTRA_TITLE, getIntent().getStringExtra(EXTRA_EXPORT_NAME)), REQUEST_EXPORT);
            } catch (Exception ex) {
                Logger.printException(() -> "Could not open the save screen", ex);
                finish();
            }
            return;
        }
        if (getIntent().hasExtra(EXTRA_WATCH_FOLDER)) {
            try {
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_FOLDER);
            } catch (Exception ex) {
                Logger.printException(() -> "Could not open the folder picker", ex);
                finish();
            }
            return;
        }
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("audio/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQUEST_PICK);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not open the file picker", ex);
            finish();
        }
    }

    /** The system photo picker needs no permission; older systems get the "choose an image" screen. */
    private void openGallery() {
        Intent picker = new Intent("android.provider.action.PICK_IMAGES");
        if (Build.VERSION.SDK_INT < 33 || picker.resolveActivity(getPackageManager()) == null) {
            picker = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        }
        try {
            startActivityForResult(picker, REQUEST_COVER);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not open the gallery", ex);
            finish();
        }
    }

    /** Reads the whole stream, or returns null if it is longer than the limit. */
    private static byte[] readLimited(InputStream input, int limit) throws IOException {
        // Sized by what the stream says is left, so a picture is held once, not copied while it grows.
        byte[] data = new byte[Math.min(Math.max(input.available(), 64 * 1024), limit)];
        int size = 0;
        while (true) {
            if (size == data.length) {
                int next = input.read();
                if (next == -1) return data;
                if (size >= limit) return null;
                data = Arrays.copyOf(data, (int) Math.min((long) size * 2, limit));
                data[size++] = (byte) next;
            }
            int read = input.read(data, size, data.length - size);
            if (read == -1) return size == data.length ? data : Arrays.copyOf(data, size);
            size += read;
        }
    }

    private void onCoverPicked(Uri uri) {
        Context context = getApplicationContext();
        String file = getIntent().getStringExtra(EXTRA_COVER_FILE);
        String playlistUrn = getIntent().getStringExtra(EXTRA_COVER_PLAYLIST);
        Utils.runOnBackgroundThread(() -> {
            boolean saved = false;
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                // Read at once: the access to the picture goes with this screen. LocalCovers makes a big picture smaller.
                byte[] image = input == null ? null : readLimited(input, MAX_PICTURE_BYTES);
                if (image == null) {
                    Logger.printInfo(() -> "The picked picture is missing or bigger than " + MAX_PICTURE_BYTES + " bytes");
                } else {
                    saved = file != null
                            ? LocalCovers.setUserCover(new File(file), image)
                            : LocalCovers.setPlaylistCover(playlistUrn, image);
                }
            } catch (Exception | OutOfMemoryError ex) {
                Logger.printException(() -> "Could not read the picked picture", ex);
            }
            boolean done = saved;
            Utils.runOnMainThread(() -> {
                if (playlistUrn != null) {
                    LocalAdditions.notifyPlaylistChanged(playlistUrn);
                    // The open header is not bound again by the list: its playlist did not change.
                    PlaylistHeader.redraw(playlistUrn);
                }
                if (file != null) LocalAdditions.notifyTrackChanged(new File(file));
                Toast.makeText(context, done
                        ? text("Обложка сохранена на этом телефоне", "The cover is saved on this phone")
                        : text("Не удалось сохранить обложку", "Could not save the cover"), Toast.LENGTH_SHORT).show();
            });
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK && resultCode == RESULT_OK && data != null) {
            onFilesPicked(data);
            return;
        }
        finish();
        if (requestCode == REQUEST_EXPORT_VERSION) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                final Uri destination = data.getData();
                final Context context = getApplicationContext();
                Utils.runOnBackgroundThread(() -> {
                    boolean saved = app.revanced.extension.soundcloud.player.VersionExporter.exportToUri(context, destination);
                    Utils.runOnMainThread(() -> Toast.makeText(context, saved
                            ? text("Версия сохранена в файл", "Version saved to the file")
                            : text("Не удалось сохранить: нужен скачанный или импортированный трек",
                                    "Could not save: a downloaded or imported track is needed"),
                            Toast.LENGTH_SHORT).show());
                });
            }
            return;
        }
        if (requestCode == REQUEST_EXPORT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                PlaylistExport.write(getApplicationContext(), getIntent().getStringExtra(EXTRA_EXPORT_PLAYLIST), data.getData());
            }
        } else if (requestCode == REQUEST_FOLDER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) onFolderPicked(data.getData());
        } else if (requestCode == REQUEST_COVER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) onCoverPicked(data.getData());
        }
    }

    private void onFolderPicked(Uri folder) {
        try {
            getContentResolver().takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not keep the folder access", ex);
        }
        WatchFolder.setFolder(getApplicationContext(), folder);
    }

    private void onFilesPicked(Intent data) {
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            finish();
            return;
        }

        Context context = getApplicationContext();
        String playlistUrn = getIntent().getStringExtra(EXTRA_PLAYLIST_URN);
        Toast.makeText(context, text("Импортирую…", "Importing…"), Toast.LENGTH_SHORT).show();
        Utils.runOnBackgroundThread(() -> {
            List<String> failed = new ArrayList<>();
            try {
                List<File> files = LocalMusic.importFileList(context, uris, failed::add);
                boolean addToPlaylist = playlistUrn != null && !SavedPlaylist.isSavedPlaylist(playlistUrn);
                if (addToPlaylist) {
                    List<String> entries = new ArrayList<>(files.size());
                    for (File file : files) entries.add(LocalAdditions.fileEntry(file));
                    LocalAdditions.addAll(playlistUrn, entries);
                }
                String saved = SavedPlaylist.getUrn();
                Utils.runOnMainThread(() -> {
                    if (addToPlaylist) LocalAdditions.notifyPlaylistChanged(playlistUrn);
                    if (saved != null) LocalAdditions.notifyPlaylistChanged(saved);
                    String summary = text("Импортировано: ", "Imported: ") + files.size()
                            + text(" из ", " of ") + uris.size();
                    if (failed.isEmpty() || isFinishing() || isDestroyed()) {
                        Toast.makeText(context, summary, Toast.LENGTH_LONG).show();
                        finish();
                    } else {
                        new ArsoundDialog(this).setTitle(summary)
                                .setMessage(text("Не удалось прочитать или сохранить:\n", "Could not read or save:\n")
                                        + String.join("\n", failed))
                                .setPositiveButton(text("Закрыть", "Close"), null)
                                .setOnDismissListener(dialog -> finish()).show();
                    }
                });
            } catch (RuntimeException ex) {
                Logger.printException(() -> "Could not complete local import", ex);
                Utils.runOnMainThread(() -> {
                    Toast.makeText(context, text("Не удалось завершить импорт. Проверьте раздел «Импортированные».",
                            "Import did not finish. Check the Imported section."), Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        });
    }
}
