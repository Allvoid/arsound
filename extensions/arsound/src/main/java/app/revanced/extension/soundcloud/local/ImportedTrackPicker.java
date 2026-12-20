package app.revanced.extension.soundcloud.local;

import static app.revanced.extension.soundcloud.shared.Colors.withAlpha;
import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.shared.Dimens;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * Bottom sheet for picking already-imported audio files to include in a playlist locally.
 * Styled like SoundCloud's track list: rounded square covers, title, artist + duration, search, and tick boxes.
 */
final class ImportedTrackPicker {
    private static final int ROW_DP = 64;
    private static final int COVER_DP = 46;
    private static final int CORNER_DP = 6;
    private static final int SEARCH_THRESHOLD = 5;
    private static final int MAX_CACHE_BYTES = 4 * 1024 * 1024;

    private static final LruCache<String, Bitmap> THUMBNAILS = new LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getByteCount();
        }
    };

    private static final ThreadPoolExecutor COVERS = new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> {
        Thread thread = new Thread(task, "arsound-track-picker-covers");
        thread.setDaemon(true);
        return thread;
    });

    static {
        COVERS.allowCoreThreadTimeOut(true);
    }

    private ImportedTrackPicker() {
    }

    static void forgetCover(java.io.File audio) {
        if (audio == null) return;
        String prefix = audio.getPath() + "|";
        for (String key : new ArrayList<>(THUMBNAILS.snapshot().keySet())) {
            if (key.startsWith(prefix)) THUMBNAILS.remove(key);
        }
    }

    static void show(Context context, String playlistUrn, List<LocalMusic.Track> imported, Set<String> existingEntries) {
        if (imported.isEmpty()) {
            Toast.makeText(context,
                    text("В «Импортированных» пока нет треков. Нажмите «Добавить свой файл».",
                            "No tracks in \"Imported\" yet. Tap \"Add my file\"."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Dialog dialog = (Dialog) Class.forName("com.google.android.material.bottomsheet.BottomSheetDialog")
                    .getConstructor(Context.class, int.class)
                    .newInstance(context, 0);

            int surface = ArsoundTheme.palette(context, "dialog");
            int primary = ArsoundTheme.palette(context, "primary");
            int secondary = ArsoundTheme.palette(context, "secondary");
            int accent = ArsoundTheme.palette(context, "special");
            int placeholderBg = withAlpha(primary, 0x12);
            int coverPx = Dimens.dp(context, COVER_DP);
            int cornerPx = Dimens.dp(context, CORNER_DP);
            int rowPx = Dimens.dp(context, ROW_DP);

            Set<String> selected = new HashSet<>(existingEntries);
            Set<String> noCover = java.util.Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<>());
            boolean[] closed = {false};
            boolean[] changed = {false};

            dialog.setOnDismissListener(d -> closed[0] = true);

            LinearLayout root = new LinearLayout(context);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(surface);
            root.setPadding(0, Dimens.dp(context, 8), 0, Dimens.dp(context, 16));

            // Drag handle.
            View handle = new View(context);
            GradientDrawable handleBg = new GradientDrawable();
            handleBg.setCornerRadius(Dimens.dp(context, 2));
            handleBg.setColor(withAlpha(secondary, 0x66));
            handle.setBackground(handleBg);
            LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(
                    Dimens.dp(context, 36), Dimens.dp(context, 4));
            handleLp.gravity = Gravity.CENTER_HORIZONTAL;
            handleLp.bottomMargin = Dimens.dp(context, 12);
            root.addView(handle, handleLp);

            // Header with title, count, and Done action.
            LinearLayout header = new LinearLayout(context);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(Dimens.dp(context, 16), 0, Dimens.dp(context, 12), Dimens.dp(context, 4));

            LinearLayout titleCol = new LinearLayout(context);
            titleCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleView = new TextView(context);
            titleView.setText(text("Импортированные треки", "Imported tracks"));
            titleView.setTextColor(primary);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            titleCol.addView(titleView);

            TextView subtitleView = new TextView(context);
            subtitleView.setTextColor(secondary);
            subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            titleCol.addView(subtitleView);

            header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView doneButton = new TextView(context);
            doneButton.setText(text("Готово", "Done"));
            doneButton.setTextColor(accent);
            doneButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            doneButton.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            doneButton.setPadding(Dimens.dp(context, 12), Dimens.dp(context, 8),
                    Dimens.dp(context, 12), Dimens.dp(context, 8));
            GradientDrawable doneMask = new GradientDrawable();
            doneMask.setCornerRadius(Dimens.dp(context, 16));
            doneMask.setColor(0xFFFFFFFF);
            doneButton.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(withAlpha(accent, 0x33)), null, doneMask));
            doneButton.setOnClickListener(v -> dialog.dismiss());
            header.addView(doneButton);

            root.addView(header);

            Runnable updateSubtitle = () -> {
                int inPlaylist = 0;
                for (LocalMusic.Track track : imported) {
                    if (selected.contains(Entry.ofFile(track.file).stored())) inPlaylist++;
                }
                subtitleView.setText(text(
                        "В плейлисте: " + inPlaylist + " из " + imported.size(),
                        "In playlist: " + inPlaylist + " of " + imported.size()));
            };
            updateSubtitle.run();

            List<LocalMusic.Track> filtered = new ArrayList<>(imported);
            BaseAdapter adapter = new BaseAdapter() {
                @Override
                public int getCount() {
                    return filtered.size();
                }

                @Override
                public LocalMusic.Track getItem(int position) {
                    return filtered.get(position);
                }

                @Override
                public long getItemId(int position) {
                    return position;
                }

                @Override
                public View getView(int position, View convertView, ViewGroup parent) {
                    Holder holder;
                    if (convertView == null) {
                        LinearLayout row = new LinearLayout(context);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setMinimumHeight(rowPx);
                        row.setPadding(Dimens.dp(context, 16), Dimens.dp(context, 8),
                                Dimens.dp(context, 16), Dimens.dp(context, 8));
                        GradientDrawable mask = new GradientDrawable();
                        mask.setColor(0xFFFFFFFF);
                        row.setBackground(new RippleDrawable(
                                ColorStateList.valueOf(withAlpha(accent, 0x26)), null, mask));

                        FrameLayout coverBox = new FrameLayout(context);
                        GradientDrawable bg = new GradientDrawable();
                        bg.setCornerRadius(cornerPx);
                        bg.setColor(placeholderBg);
                        coverBox.setBackground(bg);
                        coverBox.setClipToOutline(true);
                        coverBox.setOutlineProvider(new ViewOutlineProvider() {
                            @Override
                            public void getOutline(View view, Outline outline) {
                                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerPx);
                            }
                        });

                        TextView note = new TextView(context);
                        note.setText("♪");
                        note.setTextColor(withAlpha(secondary, 0xAA));
                        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
                        note.setGravity(Gravity.CENTER);
                        coverBox.addView(note, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                        ImageView cover = new ImageView(context);
                        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        coverBox.addView(cover, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                        LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(coverPx, coverPx);
                        coverLp.rightMargin = Dimens.dp(context, 12);
                        row.addView(coverBox, coverLp);

                        LinearLayout labels = new LinearLayout(context);
                        labels.setOrientation(LinearLayout.VERTICAL);

                        TextView title = new TextView(context);
                        title.setTextColor(primary);
                        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                        title.setSingleLine(true);
                        title.setEllipsize(TextUtils.TruncateAt.END);
                        labels.addView(title);

                        TextView sub = new TextView(context);
                        sub.setTextColor(secondary);
                        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                        sub.setSingleLine(true);
                        sub.setEllipsize(TextUtils.TruncateAt.END);
                        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        subLp.topMargin = Dimens.dp(context, 2);
                        labels.addView(sub, subLp);

                        row.addView(labels, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        TickBox box = new TickBox(context, accent, withAlpha(secondary, 0x80));
                        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                                Dimens.dp(context, 22), Dimens.dp(context, 22));
                        boxLp.leftMargin = Dimens.dp(context, 12);
                        row.addView(box, boxLp);

                        holder = new Holder(row, cover, note, title, sub, box);
                        row.setTag(holder);
                        convertView = row;
                    } else {
                        holder = (Holder) convertView.getTag();
                    }

                    LocalMusic.Track track = getItem(position);
                    String entry = Entry.ofFile(track.file).stored();
                    holder.title.setText(track.title);
                    String meta = trackMeta(track);
                    holder.subtitle.setText(meta);
                    holder.subtitle.setVisibility(meta.isEmpty() ? View.GONE : View.VISIBLE);
                    holder.box.setChecked(selected.contains(entry));
                    bindCover(holder, track, coverPx, closed, noCover);

                    return convertView;
                }
            };

            if (imported.size() > SEARCH_THRESHOLD) {
                EditText search = new EditText(context);
                search.setSingleLine(true);
                search.setInputType(InputType.TYPE_CLASS_TEXT);
                search.setHint(text("Поиск по названию или исполнителю", "Search by title or artist"));
                search.setTextColor(primary);
                search.setHintTextColor(withAlpha(secondary, 0xA6));
                search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                GradientDrawable searchBg = new GradientDrawable();
                searchBg.setCornerRadius(Dimens.dp(context, 12));
                searchBg.setColor(withAlpha(primary, 0x12));
                search.setBackground(searchBg);
                search.setPadding(Dimens.dp(context, 14), Dimens.dp(context, 10),
                        Dimens.dp(context, 14), Dimens.dp(context, 10));
                LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                searchLp.leftMargin = Dimens.dp(context, 16);
                searchLp.rightMargin = Dimens.dp(context, 16);
                searchLp.topMargin = Dimens.dp(context, 8);
                searchLp.bottomMargin = Dimens.dp(context, 8);
                root.addView(search, searchLp);

                search.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        String q = s.toString().trim().toLowerCase(Locale.ROOT);
                        filtered.clear();
                        for (LocalMusic.Track track : imported) {
                            if (matchesQuery(track, q)) filtered.add(track);
                        }
                        adapter.notifyDataSetChanged();
                    }
                });
            }

            ListView list = new ListView(context);
            list.setAdapter(adapter);
            list.setDivider(new ColorDrawable(withAlpha(primary, 0x10)));
            list.setDividerHeight(Math.max(1, Dimens.dp(context, 0.5f)));
            list.setOnItemClickListener((parent, view, position, id) -> {
                LocalMusic.Track track = filtered.get(position);
                String entry = Entry.ofFile(track.file).stored();
                boolean added;
                if (selected.contains(entry)) {
                    selected.remove(entry);
                    AdditionsStore.remove(playlistUrn, entry);
                    added = false;
                } else {
                    selected.add(entry);
                    AdditionsStore.add(playlistUrn, entry);
                    added = true;
                }
                changed[0] = true;
                PlaylistChanges.playlistChanged(playlistUrn);
                Holder holder = (Holder) view.getTag();
                if (holder != null) holder.box.setChecked(added);
                updateSubtitle.run();
                Toast.makeText(context, added
                                ? text("Добавлено: " + track.title, "Added: " + track.title)
                                : text("Убрано: " + track.title, "Removed: " + track.title),
                        Toast.LENGTH_SHORT).show();
            });

            int maxHeight = Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.58f);
            int naturalHeight = imported.size() * rowPx;
            int listHeight = Math.min(naturalHeight, maxHeight);
            root.addView(list, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, listHeight));

            dialog.setContentView(root);
            dialog.show();
        } catch (Exception ex) {
            Logger.printException(() -> "Could not show the imported track picker", ex);
        }
    }

    private static void bindCover(Holder holder, LocalMusic.Track track, int coverPx, boolean[] closed,
                                  Set<String> noCover) {
        String key = track.file.getPath() + "|" + track.file.lastModified();
        holder.coverKey = key;
        Bitmap cached = THUMBNAILS.get(key);
        if (cached != null) {
            holder.cover.setImageBitmap(cached);
            holder.note.setVisibility(View.GONE);
            return;
        }
        holder.cover.setImageDrawable(null);
        holder.note.setVisibility(View.VISIBLE);
        if (noCover.contains(key)) return;
        COVERS.execute(() -> {
            if (closed[0]) return;
            Bitmap bitmap = LocalCovers.thumbnailForAudio(track.file, coverPx);
            if (bitmap == null) {
                noCover.add(key);
                return;
            }
            THUMBNAILS.put(key, bitmap);
            if (closed[0]) return;
            Utils.runOnMainThread(() -> {
                if (key.equals(holder.coverKey) && !closed[0]) {
                    holder.cover.setImageBitmap(bitmap);
                    holder.note.setVisibility(View.GONE);
                }
            });
        });
    }

    static boolean matchesQuery(LocalMusic.Track track, String query) {
        if (query == null || query.isEmpty()) return true;
        return contains(track.title, query)
                || contains(track.artist, query)
                || contains(track.file.getName(), query);
    }

    private static boolean contains(String value, String query) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(query);
    }

    static String trackMeta(LocalMusic.Track track) {
        String artist = track.artist == null ? "" : track.artist.trim();
        String duration = formatDuration(track.durationMs);
        if (artist.isEmpty()) return duration;
        if (duration.isEmpty()) return artist;
        return artist + " · " + duration;
    }

    static String formatDuration(long durationMs) {
        if (durationMs <= 0) return "";
        long totalSeconds = durationMs / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }

    private static final class Holder {
        final View root;
        final ImageView cover;
        final TextView note;
        final TextView title;
        final TextView subtitle;
        final TickBox box;
        String coverKey;

        Holder(View root, ImageView cover, TextView note, TextView title, TextView subtitle, TickBox box) {
            this.root = root;
            this.cover = cover;
            this.note = note;
            this.title = title;
            this.subtitle = subtitle;
            this.box = box;
        }
    }
}
