package app.revanced.extension.soundcloud.recommendations;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;
import app.revanced.extension.soundcloud.player.TrackTitleResolver;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;

/** The "artist in My Wave" row of the track menu: ban, boost or clear the artist's rule. */
final class WaveArtistMenuRow {
    private static final String ROW_TAG = "arsound_wave_artist_row";

    private WaveArtistMenuRow() {
    }

    static void add(Dialog dialog, Object trackUrn) {
        try {
            if (!TrackUrn.isTrack(trackUrn)) return;
            View menuItems = dialog.findViewById(Utils.getResourceIdentifier(ResourceType.ID, "menuItems"));
            if (menuItems == null || !(menuItems.getParent() instanceof LinearLayout)) return;
            LinearLayout parent = (LinearLayout) menuItems.getParent();
            View existing = parent.findViewWithTag(ROW_TAG);
            if (existing != null) parent.removeView(existing);

            String urn = TrackUrn.normalize(trackUrn);
            Context context = dialog.getContext();
            ViewGroup row = DownloadTrackPatch.createMenuRow(context,
                    text("Исполнитель в «Моей волне»…", "Artist in My Wave…"),
                    "ic_actions_star_sparkle", v -> {
                        dialog.dismiss();
                        open(context, urn);
                    });
            row.setTag(ROW_TAG);
            parent.addView(row, parent.indexOfChild(menuItems) + 1, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } catch (Exception ex) {
            Logger.printException(() -> "Could not add the My Wave artist row", ex);
        }
    }

    private static void open(Context context, String urn) {
        String[] artist = artistOf(urn);
        if (artist != null) {
            showDialog(context, artist[0], artist[1]);
            return;
        }
        // The track may not have been in a wave yet: ask SoundCloud for its artist in the background.
        Utils.runOnBackgroundThread(() -> {
            String[] fetched = null;
            try {
                Map<String, String[]> found = TrackTitleResolver.fetchTracks(Collections.singletonList(urn));
                String[] track = found.get(urn);
                if (track != null && track.length >= 2) {
                    SongRef song = new SongRef(track[0], 0, track[1]);
                    String key = song.artistKey();
                    if (!key.isEmpty()) fetched = new String[]{key, displayArtist(song)};
                }
            } catch (Exception ex) {
                Logger.printInfo(() -> "My Wave: artist of " + urn + " was not read: " + ex);
            }
            String[] result = fetched;
            Utils.runOnMainThread(() -> {
                if (result != null) showDialog(context, result[0], result[1]);
                else Toast.makeText(context, text("Исполнитель не определён", "The artist could not be found"),
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    private static String[] artistOf(String urn) {
        SongRef song = KnownTracks.get(urn);
        if (song == null) {
            try {
                Map<String, String[]> stored = TrackTitleResolver.storedTitles(Collections.singletonList(urn));
                String[] track = stored.get(urn);
                if (track != null && track.length >= 2) song = new SongRef(track[0], 0, track[1]);
            } catch (Exception ignored) {
                // Fall through to asking the API.
            }
        }
        if (song == null) return null;
        String key = song.artistKey();
        if (key.isEmpty()) return null;
        return new String[]{key, displayArtist(song)};
    }

    private static String displayArtist(SongRef song) {
        String[] parts = SongNames.artistAndTitle(song.title, song.artist);
        if (parts != null && parts[0] != null && !parts[0].isEmpty()) return parts[0];
        return song.artist == null || song.artist.isEmpty() ? song.artistKey() : song.artist;
    }

    private static void showDialog(Context context, String key, String displayName) {
        boolean banned = WaveArtistRules.isBanned(key);
        boolean boosted = WaveArtistRules.isBoosted(key);
        List<String> labels = new ArrayList<>();
        labels.add(banned ? text("Вернуть в волну", "Allow in the wave") : text("Забанить в волне", "Ban in the wave"));
        labels.add(boosted ? text("Убрать повышение", "Remove the boost") : text("Повышать в волне", "Boost in the wave"));
        if (banned || boosted) labels.add(text("Убрать все правила", "Clear all rules"));
        CharSequence[] items = labels.toArray(new CharSequence[0]);
        new ArsoundDialog(context)
                .setTitle(displayName)
                .setMessage(text("Правила исполнителя действуют на подбор новых треков «Моей волны».",
                        "Artist rules apply to the tracks My Wave picks next."))
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        if (banned) {
                            WaveArtistRules.unban(key);
                            toast(context, text("Исполнитель снова может попасть в волну",
                                    "The artist may appear in the wave again"));
                        } else {
                            WaveArtistRules.ban(key, displayName);
                            toast(context, text("Исполнитель больше не появится в волне",
                                    "The artist will no longer appear in the wave"));
                        }
                    } else if (which == 1) {
                        if (boosted) {
                            WaveArtistRules.unboost(key);
                            toast(context, text("Повышение убрано", "The boost was removed"));
                        } else {
                            WaveArtistRules.boost(key, displayName);
                            toast(context, text("Исполнитель будет чаще в волне",
                                    "The artist will be more common in the wave"));
                        }
                    } else {
                        WaveArtistRules.unban(key);
                        WaveArtistRules.unboost(key);
                        toast(context, text("Правила исполнителя убраны", "The artist's rules were cleared"));
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void toast(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }
}
