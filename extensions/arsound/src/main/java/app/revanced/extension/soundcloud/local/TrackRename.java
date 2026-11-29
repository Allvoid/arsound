package app.revanced.extension.soundcloud.local;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Dimens;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * Local per-track title and artist overrides stored by track ID on this device only.
 * <p>
 * Applied in {@code Track.getTitle()}, {@code Track.getCreatorName()} (which feed the full-screen player, mini-player,
 * playlists, likes, queue, and library search) and in {@code NotificationMetadata.<init>} (the media notification shade).
 */
@SuppressWarnings("unused")
public final class TrackRename {
    private static final String PREFERENCES_NAME = "arsound_track_renames";
    private static final String ENTRIES_KEY = "entries";
    private static final String ROW_TAG = "arsound_track_rename_row";
    private static final int MAX_ORIGINALS_CACHE = 1024;

    static final class Override {
        final String title;
        final String artist;

        Override(String title, String artist) {
            this.title = title;
            this.artist = artist;
        }
    }

    private static final Map<String, Override> overrides = new ConcurrentHashMap<>();
    private static final Map<String, String[]> originals = new ConcurrentHashMap<>();
    private static volatile boolean loaded;
    private static volatile boolean empty = true;

    /**
     * The track whose getter is running on this thread. The patched getters keep their own body and only pass the
     * original value through {@link #trackTitle(CharSequence)} / {@link #trackArtist(CharSequence)}, so a field the
     * app renames can never turn every title into an empty string: the worst case is a lost override.
     */
    private static final ThreadLocal<Object> currentTrack = new ThreadLocal<>();

    private static volatile Field trackUrnField;
    private static volatile boolean fieldsResolved;

    private TrackRename() {
    }

    // region Injection points

    /** Called at the start of {@code Track.getTitle()} / {@code getCreatorName()} with the track itself. */
    public static void begin(Object track) {
        if (track == null) {
            currentTrack.remove();
            return;
        }
        resolveFields(track.getClass());
        currentTrack.set(track);
    }

    /**
     * Injection point at the return of {@code Track.getTitle()}: the original title goes in, the local override (or
     * the same title) comes out.
     */
    public static CharSequence trackTitle(CharSequence original) {
        final Object track = currentTrack.get();
        try {
            if (track == null) return original;
            final Object urn = trackUrnField != null ? trackUrnField.get(track) : null;
            final String key = keyOf(urn);
            if (key == null) return original;
            if (original != null) rememberOriginal(key, original.toString(), null);
            ensureLoaded();
            if (!empty) {
                final Override entry = overrides.get(key);
                if (entry != null && entry.title != null && !entry.title.isEmpty()) return entry.title;
            }
            return original;
        } catch (Throwable ex) {
            Logger.printException(() -> "TrackRename: could not read track title", ex);
            return original;
        } finally {
            currentTrack.remove();
        }
    }

    /**
     * Injection point at the return of {@code Track.getCreatorName()}: the original artist goes in, the local
     * override (or the same artist) comes out.
     */
    public static CharSequence trackArtist(CharSequence original) {
        final Object track = currentTrack.get();
        try {
            if (track == null) return original;
            final Object urn = trackUrnField != null ? trackUrnField.get(track) : null;
            final String key = keyOf(urn);
            if (key == null) return original;
            if (original != null) rememberOriginal(key, null, original.toString());
            ensureLoaded();
            if (!empty) {
                final Override entry = overrides.get(key);
                if (entry != null && entry.artist != null && !entry.artist.isEmpty()) return entry.artist;
            }
            return original;
        } catch (Throwable ex) {
            Logger.printException(() -> "TrackRename: could not read track artist", ex);
            return original;
        } finally {
            currentTrack.remove();
        }
    }

    /** Injection point in {@code NotificationMetadata.<init>} for the notification title. */
    public static String overrideTitle(Object trackUrn, String original) {
        try {
            String key = keyOf(trackUrn);
            if (key == null) return original;
            if (original != null) rememberOriginal(key, original, null);
            ensureLoaded();
            if (empty) return original;
            Override entry = overrides.get(key);
            return entry != null && entry.title != null && !entry.title.isEmpty() ? entry.title : original;
        } catch (Throwable ex) {
            return original;
        }
    }

    /** Injection point in {@code NotificationMetadata.<init>} for the notification artist. */
    public static String overrideArtist(Object trackUrn, String original) {
        try {
            String key = keyOf(trackUrn);
            if (key == null) return original;
            if (original != null) rememberOriginal(key, null, original);
            ensureLoaded();
            if (empty) return original;
            Override entry = overrides.get(key);
            return entry != null && entry.artist != null && !entry.artist.isEmpty() ? entry.artist : original;
        } catch (Throwable ex) {
            return original;
        }
    }

    // endregion

    // region Track menu row & dialog

    /** Adds "Переименовать (локально)" to SoundCloud's track overflow menu. */
    public static void addTrackMenuRow(Dialog dialog, Object trackUrn) {
        try {
            String key = keyOf(trackUrn);
            if (key == null) return;
            MenuRows.TrackMenu menu = MenuRows.TrackMenu.find(dialog);
            if (menu == null) return;
            menu.removeTagged(ROW_TAG);

            String[] fallback = readHeaderFallback(dialog);
            ViewGroup row = MenuRows.opening(dialog,
                    text("Переименовать (локально)", "Rename (locally)"),
                    "ic_actions_edit",
                    activity -> showDialog(activity, key, fallback[0], fallback[1]));
            row.setTag(ROW_TAG);
            menu.addBelowItems(row);
        } catch (Throwable ex) {
            Logger.printException(() -> "TrackRename: could not add track menu row", ex);
        }
    }

    /** Opens the themed rename dialog for the track identified by {@code key}. */
    static void showDialog(Context context, String key, String fallbackTitle, String fallbackArtist) {
        ensureLoaded();
        String[] orig = originals.get(key);
        String origTitle = orig != null && orig[0] != null ? orig[0] : (fallbackTitle != null ? fallbackTitle : "");
        String origArtist = orig != null && orig[1] != null ? orig[1] : (fallbackArtist != null ? fallbackArtist : "");
        Override current = overrides.get(key);
        String shownTitle = current != null && current.title != null && !current.title.isEmpty() ? current.title : origTitle;
        String shownArtist = current != null && current.artist != null && !current.artist.isEmpty() ? current.artist : origArtist;

        int padH = Dimens.dp(context, 24);
        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(padH, Dimens.dp(context, 4), padH, Dimens.dp(context, 6));

        int primary = ArsoundTheme.palette(context, "primary");
        int secondary = ArsoundTheme.palette(context, "secondary");
        int accent = ArsoundTheme.palette(context, "special");
        int surface = ArsoundTheme.palette(context, "dialog");

        TextView titleLabel = fieldLabel(context, text("Название", "Title"), secondary);
        form.addView(titleLabel);

        EditText titleField = styledField(context, shownTitle, origTitle.isEmpty() ? text("Название трека", "Track title") : origTitle,
                primary, secondary, accent, surface, EditorInfo.IME_ACTION_NEXT);
        form.addView(titleField, fieldParams(context, 6, 14));

        TextView artistLabel = fieldLabel(context, text("Исполнитель", "Artist"), secondary);
        form.addView(artistLabel);

        EditText artistField = styledField(context, shownArtist, origArtist.isEmpty() ? text("Исполнитель", "Artist") : origArtist,
                primary, secondary, accent, surface, EditorInfo.IME_ACTION_DONE);
        form.addView(artistField, fieldParams(context, 6, 4));

        ArsoundDialog builder = new ArsoundDialog(context)
                .setTitle(text("Переименовать трек", "Rename track"))
                .setMessage(text("Изменения сохраняются только на этом устройстве",
                        "Changes are saved on this device only"))
                .setView(form)
                .setNegativeButton(text("Отмена", "Cancel"), null)
                .setPositiveButton(text("Сохранить", "Save"), (d, which) -> {
                    String newTitle = titleField.getText().toString().trim();
                    String newArtist = artistField.getText().toString().trim();
                    String saveTitle = newTitle.isEmpty() || newTitle.equals(origTitle) ? null : newTitle;
                    String saveArtist = newArtist.isEmpty() || newArtist.equals(origArtist) ? null : newArtist;
                    if (saveTitle == null && saveArtist == null) {
                        clear(key);
                        Toast.makeText(context, text("Возвращено оригинальное название", "Restored original name"),
                                Toast.LENGTH_SHORT).show();
                    } else {
                        save(key, saveTitle, saveArtist);
                        Toast.makeText(context, text("Название сохранено", "Name saved"), Toast.LENGTH_SHORT).show();
                    }
                    notifyUiChanged();
                });

        if (current != null) {
            builder.setNeutralButton(text("Сбросить", "Reset"), (d, which) -> {
                clear(key);
                notifyUiChanged();
                Toast.makeText(context, text("Сброшено к оригиналу", "Reset to original"), Toast.LENGTH_SHORT).show();
            });
        }

        Dialog shown = builder.show();
        if (shown.getWindow() != null) {
            shown.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    private static TextView fieldLabel(Context context, String text, int color) {
        TextView label = new TextView(context);
        label.setTag(ArsoundDialog.KEEP_COLORS);
        label.setText(text);
        label.setTextColor(color);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        label.setTypeface(label.getTypeface(), Typeface.BOLD);
        return label;
    }

    private static EditText styledField(Context context, String value, String hint,
                                        int primary, int secondary, int accent, int surface, int imeAction) {
        EditText field = new EditText(context);
        field.setTag(ArsoundDialog.KEEP_COLORS);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(imeAction);
        field.setText(value);
        field.setHint(hint);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        field.setTextColor(primary);
        field.setHintTextColor((secondary & 0x00FFFFFF) | 0x88000000);
        field.setHighlightColor((accent & 0x00FFFFFF) | 0x44000000);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            android.graphics.drawable.Drawable cursor = field.getTextCursorDrawable();
            if (cursor != null) cursor.setTint(accent);
        }
        int padH = Dimens.dp(context, 14);
        int padV = Dimens.dp(context, 11);
        field.setPadding(padH, padV, padH, padV);
        field.setBackground(inputBox(context, primary, accent, false));
        field.setOnFocusChangeListener((v, focused) ->
                v.setBackground(inputBox(context, primary, accent, focused)));
        if (value != null && !value.isEmpty()) field.setSelection(value.length());
        return field;
    }

    private static GradientDrawable inputBox(Context context, int primary, int accent, boolean focused) {
        GradientDrawable box = new GradientDrawable();
        box.setCornerRadius(Dimens.dp(context, 12));
        box.setColor((primary & 0x00FFFFFF) | 0x10000000);
        box.setStroke(Math.max(1, Dimens.dp(context, focused ? 1.5f : 1f)),
                focused ? ((accent & 0x00FFFFFF) | 0xCC000000) : ((primary & 0x00FFFFFF) | 0x26000000));
        return box;
    }

    private static LinearLayout.LayoutParams fieldParams(Context context, int topDp, int bottomDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = Dimens.dp(context, topDp);
        params.bottomMargin = Dimens.dp(context, bottomDp);
        return params;
    }

    /** Reads visible title/artist from the track bottom-sheet header as a fallback when originals were not cached yet. */
    private static String[] readHeaderFallback(Dialog dialog) {
        String[] result = new String[]{"", ""};
        try {
            View header = dialog.findViewById(Utils.getResourceIdentifier(ResourceType.ID, "header"));
            if (header == null && dialog.getWindow() != null) header = dialog.getWindow().getDecorView();
            if (header == null) return result;
            java.util.List<String> texts = new java.util.ArrayList<>(2);
            collectHeaderTexts(header, texts, 0);
            if (texts.size() >= 1) result[0] = texts.get(0);
            if (texts.size() >= 2) result[1] = texts.get(1);
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static void collectHeaderTexts(View view, java.util.List<String> out, int depth) {
        if (out.size() >= 2 || depth > 5 || view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null) {
                String s = cs.toString().trim();
                if (!s.isEmpty()) out.add(s);
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount() && out.size() < 2; i++) {
                collectHeaderTexts(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void notifyUiChanged() {
        try {
            HeartRefresh.emitAgain();
            for (String[] recent : AdditionsStore.recentPlaylists()) {
                if (recent != null && recent.length > 0 && recent[0] != null) {
                    PlaylistChanges.playlistChanged(recent[0]);
                }
            }
        } catch (Throwable ex) {
            Logger.printException(() -> "TrackRename: could not refresh UI after rename", ex);
        }
    }

    // endregion

    // region Storage & lookup

    static String keyOf(Object trackUrn) {
        if (trackUrn == null) return null;
        String id = DownloadTrackPatch.parseTrackId(trackUrn);
        if (id != null && !id.isEmpty()) return id;
        String raw = trackUrn.toString();
        return raw == null || raw.isEmpty() ? null : raw;
    }

    static void save(String key, String title, String artist) {
        if (key == null || key.isEmpty()) return;
        ensureLoaded();
        if ((title == null || title.isEmpty()) && (artist == null || artist.isEmpty())) {
            clear(key);
            return;
        }
        overrides.put(key, new Override(title, artist));
        empty = false;
        persist();
    }

    static void clear(String key) {
        if (key == null || key.isEmpty()) return;
        ensureLoaded();
        overrides.remove(key);
        empty = overrides.isEmpty();
        persist();
    }

    static Override get(String key) {
        if (key == null) return null;
        ensureLoaded();
        return empty ? null : overrides.get(key);
    }

    private static void ensureLoaded() {
        if (loaded) return;
        synchronized (TrackRename.class) {
            if (loaded) return;
            SharedPreferences prefs = LocalPrefs.open(PREFERENCES_NAME);
            if (prefs != null) {
                try {
                    JSONObject root = new JSONObject(prefs.getString(ENTRIES_KEY, "{}"));
                    Iterator<String> keys = root.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        JSONObject item = root.optJSONObject(k);
                        if (item == null) continue;
                        String t = item.optString("t", null);
                        String a = item.optString("a", null);
                        if (t != null && t.isEmpty()) t = null;
                        if (a != null && a.isEmpty()) a = null;
                        if (t != null || a != null) overrides.put(k, new Override(t, a));
                    }
                } catch (Exception ex) {
                    Logger.printException(() -> "TrackRename: could not load saved renames", ex);
                }
            }
            empty = overrides.isEmpty();
            loaded = true;
        }
    }

    private static void persist() {
        synchronized (TrackRename.class) {
            SharedPreferences prefs = LocalPrefs.open(PREFERENCES_NAME);
            if (prefs == null) return;
            try {
                JSONObject root = new JSONObject();
                for (Map.Entry<String, Override> entry : overrides.entrySet()) {
                    Override value = entry.getValue();
                    if (value == null) continue;
                    JSONObject item = new JSONObject();
                    if (value.title != null && !value.title.isEmpty()) item.put("t", value.title);
                    if (value.artist != null && !value.artist.isEmpty()) item.put("a", value.artist);
                    if (item.length() > 0) root.put(entry.getKey(), item);
                }
                prefs.edit().putString(ENTRIES_KEY, root.toString()).apply();
            } catch (Exception ex) {
                Logger.printException(() -> "TrackRename: could not persist renames", ex);
            }
        }
    }

    private static void rememberOriginal(String key, String title, String artist) {
        if (originals.size() > MAX_ORIGINALS_CACHE) originals.clear();
        String[] pair = originals.get(key);
        if (pair == null) {
            pair = new String[]{title, artist};
            originals.put(key, pair);
            return;
        }
        if (title != null && pair[0] == null) pair[0] = title;
        if (artist != null && pair[1] == null) pair[1] = artist;
    }

    private static void resolveFields(Class<?> trackClass) {
        if (fieldsResolved) return;
        synchronized (TrackRename.class) {
            if (fieldsResolved) return;
            // Only the urn is read here: the title and the artist come from the getter that already ran (the patched
            // methods keep their own bodies), so a renamed field cannot blank them.
            for (Class<?> type = trackClass; type != null && type != Object.class && trackUrnField == null;
                 type = type.getSuperclass()) {
                try {
                    Field urn = type.getDeclaredField("trackUrn");
                    urn.setAccessible(true);
                    trackUrnField = urn;
                } catch (Throwable ignored) {
                }
            }
            fieldsResolved = true;
        }
    }

    // endregion
}
