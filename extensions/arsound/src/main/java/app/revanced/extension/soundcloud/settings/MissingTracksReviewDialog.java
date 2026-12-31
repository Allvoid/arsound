package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Colors.contrast;
import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.download.ClientProfiles;
import app.revanced.extension.soundcloud.local.ImportActivity;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Dimens;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;
import app.revanced.extension.soundcloud.transfer.MissingCandidate;
import app.revanced.extension.soundcloud.transfer.SoundCloudSide;
import app.revanced.extension.soundcloud.transfer.TrackPreviewPlayer;
import app.revanced.extension.soundcloud.transfer.TransferJob;
import app.revanced.extension.soundcloud.transfer.TransferRecord;

/**
 * Interactive review dialog for tracks that were not matched strictly during a transfer.
 * Shows each unmatched track alongside the top SoundCloud search result for its artist and title, lets the user
 * preview-listen right inside the dialog, tick confirmed matches, add them to the transfer's playlist, and export
 * any remaining unmatched tracks as a plain text file ({@code .txt}) or copy them to the clipboard.
 */
final class MissingTracksReviewDialog {
    private static final int LOOKUP_THREADS = 2;

    private final Activity activity;
    private final TransferRecord record;
    private final Consumer<TransferRecord> onUpdated;

    private final int accent;
    private final int primary;
    private final int secondary;
    private final int surface;
    private final int cardBg;
    private final int innerBg;
    private final int dividerColor;

    private final List<RowState> rows = new ArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean saving = new AtomicBoolean();
    private ExecutorService lookupPool;
    private TrackPreviewPlayer previewPlayer;
    private Dialog dialog;

    private LinearLayout progressBox;
    private TextView progressLabel;
    private ProgressBar progressBar;
    private LinearLayout selectionBar;
    private TextView selectionCount;
    private TextView toggleAllBtn;
    private LinearLayout listContainer;
    private CheckBox alsoLikeBox;
    private TextView exportBtn;
    private TextView confirmBtn;

    private static final class RowState {
        MissingCandidate item;
        boolean checked;
        boolean lookupFailed;

        // Bound row views for fast in-place updates without rebuilding the entire list.
        LinearLayout card;
        CheckBox checkBox;
        LinearLayout matchBox;
        TextView playBtn;
        TextView matchLabel;
        TextView matchTitle;
        TextView matchMeta;
        TextView retryBtn;

        RowState(MissingCandidate item) {
            this.item = item;
        }
    }

    MissingTracksReviewDialog(Activity activity, TransferRecord record, Consumer<TransferRecord> onUpdated) {
        this.activity = activity;
        this.record = record;
        this.onUpdated = onUpdated;
        this.accent = ArsoundTheme.palette(activity, "special");
        this.primary = ArsoundTheme.palette(activity, "primary");
        this.secondary = ArsoundTheme.palette(activity, "secondary");
        this.surface = ArsoundTheme.palette(activity, "dialog");
        this.cardBg = blend(surface, primary, 0.055f);
        this.innerBg = blend(surface, primary, 0.095f);
        this.dividerColor = (primary & 0x00FFFFFF) | 0x1A000000;
        buildRows();
    }

    private void buildRows() {
        Map<String, MissingCandidate> byLabel = new HashMap<>();
        for (MissingCandidate candidate : record.candidates) {
            if (candidate != null && !candidate.sourceLabel.isEmpty()) {
                byLabel.putIfAbsent(candidate.sourceLabel, candidate);
            }
        }
        for (String label : record.missing) {
            if (label == null || label.trim().isEmpty()) continue;
            MissingCandidate existing = byLabel.get(label);
            rows.add(new RowState(existing != null ? existing : MissingCandidate.fromLabel(label)));
        }
    }

    void show() {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (rows.isEmpty()) return;

        previewPlayer = new TrackPreviewPlayer(activity, (trackId, state) -> updateAllPlayButtons());

        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);

        LinearLayout root = createRootCard();
        root.addView(createHeader());
        root.addView(createIntroBanner());
        root.addView(createProgressRow());
        root.addView(createSelectionBar());

        ScrollView scroll = createListScroll();
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroll, scrollLp);

        root.addView(createFooter());

        dialog.setContentView(root);
        sizeWindow(dialog);

        LifecycleWatcher watcher = new LifecycleWatcher(activity, dialog);
        activity.getApplication().registerActivityLifecycleCallbacks(watcher);
        dialog.setOnDismissListener(d -> {
            closed.set(true);
            watcher.stop();
            shutdownLookups();
            if (previewPlayer != null) previewPlayer.release();
        });

        root.setAlpha(0f);
        root.setScaleX(0.95f);
        root.setScaleY(0.95f);
        root.setTranslationY(dp(12));
        try {
            dialog.show();
        } catch (RuntimeException ex) {
            closed.set(true);
            watcher.stop();
            if (previewPlayer != null) previewPlayer.release();
            Logger.printInfo(() -> "Review dialog could not open: " + ex);
            return;
        }
        root.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(220).setInterpolator(new DecelerateInterpolator(1.8f)).start();

        refreshToolbarAndButtons();
        startPendingLookups();
    }

    // region Layout

    private LinearLayout createRootCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(surface);
        bg.setCornerRadius(dp(24));
        bg.setStroke(Math.max(1, dp(1)), (accent & 0x00FFFFFF) | 0x45000000);
        card.setBackground(bg);
        card.setClipToPadding(false);
        return card;
    }

    private View createHeader() {
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(18), dp(12), dp(8));

        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(activity);
        titleView.setText(text("Сравнить ненайденные треки", "Compare unmatched tracks"));
        titleView.setTextColor(primary);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titles.addView(titleView);

        TextView subView = new TextView(activity);
        String playlistName = record.title == null || record.title.isEmpty()
                ? text("Плейлист", "Playlist") : record.title;
        subView.setText(text("«" + playlistName + "» · не нашлось " + rows.size() + " из " + record.total,
                "\"" + playlistName + "\" · " + rows.size() + " of " + record.total + " unmatched"));
        subView.setTextColor(secondary);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subView.setSingleLine(true);
        subView.setEllipsize(TextUtils.TruncateAt.END);
        subView.setPadding(0, dp(2), 0, 0);
        titles.addView(subView);

        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = new TextView(activity);
        closeBtn.setText("✕");
        closeBtn.setTextColor(secondary);
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setContentDescription(text("Закрыть", "Close"));
        closeBtn.setMinWidth(dp(40));
        closeBtn.setMinHeight(dp(40));
        closeBtn.setBackground(ripple(0x22FFFFFF, dp(20), Color.TRANSPARENT));
        closeBtn.setOnClickListener(v -> {
            if (dialog != null) dialog.dismiss();
        });
        header.addView(closeBtn);
        return header;
    }

    private View createIntroBanner() {
        LinearLayout banner = new LinearLayout(activity);
        banner.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor((accent & 0x00FFFFFF) | 0x18000000);
        bg.setCornerRadius(dp(14));
        bg.setStroke(Math.max(1, dp(1)), (accent & 0x00FFFFFF) | 0x38000000);
        banner.setBackground(bg);
        banner.setPadding(dp(14), dp(10), dp(14), dp(10));

        TextView info = new TextView(activity);
        info.setText(text(
                "Эти треки не нашлись точь-в-точь. Мы поискали каждый по автору и названию и взяли первый результат. "
                        + "Нажмите ▶ чтобы прослушать, отметьте совпавшие галочкой и добавьте их в плейлист. "
                        + "Остальные можно сохранить текстовым списком.",
                "These tracks were not matched strictly. We searched each by artist and title and picked the first "
                        + "SoundCloud result. Tap ▶ to preview, tick the ones that match, and add them to your "
                        + "playlist. Any remaining tracks can be exported as a text list."));
        info.setTextColor(primary);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        info.setLineSpacing(dp(2), 1f);
        banner.addView(info);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(4), dp(16), dp(8));
        banner.setLayoutParams(lp);
        return banner;
    }

    private View createProgressRow() {
        progressBox = new LinearLayout(activity);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        progressBox.setPadding(dp(18), dp(2), dp(18), dp(6));
        progressBox.setVisibility(View.GONE);

        progressLabel = new TextView(activity);
        progressLabel.setTextColor(secondary);
        progressLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        progressBox.addView(progressLabel);

        progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setProgressTintList(ColorStateList.valueOf(accent));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        barLp.topMargin = dp(4);
        progressBox.addView(progressBar, barLp);
        return progressBox;
    }

    private View createSelectionBar() {
        selectionBar = new LinearLayout(activity);
        selectionBar.setOrientation(LinearLayout.HORIZONTAL);
        selectionBar.setGravity(Gravity.CENTER_VERTICAL);
        selectionBar.setPadding(dp(18), dp(4), dp(16), dp(6));

        selectionCount = new TextView(activity);
        selectionCount.setTextColor(secondary);
        selectionCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        selectionBar.addView(selectionCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        toggleAllBtn = new TextView(activity);
        toggleAllBtn.setTextColor(accent);
        toggleAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        toggleAllBtn.setTypeface(Typeface.DEFAULT_BOLD);
        toggleAllBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        toggleAllBtn.setBackground(ripple((accent & 0x00FFFFFF) | 0x26000000, dp(10), Color.TRANSPARENT));
        toggleAllBtn.setOnClickListener(v -> toggleSelectAll());
        selectionBar.addView(toggleAllBtn);
        return selectionBar;
    }

    private ScrollView createListScroll() {
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        listContainer = new LinearLayout(activity);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(dp(16), dp(4), dp(16), dp(10));
        for (RowState row : rows) {
            listContainer.addView(createRowCard(row));
        }
        scroll.addView(listContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private View createRowCard(RowState row) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(10);
        card.setLayoutParams(cardLp);
        row.card = card;

        // Top row: checkbox + original unmatched track info.
        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        CheckBox box = new CheckBox(activity);
        box.setButtonTintList(ColorStateList.valueOf(accent));
        box.setOnClickListener(v -> {
            if (!row.item.hasCandidate()) {
                box.setChecked(false);
                return;
            }
            row.checked = box.isChecked();
            styleRowCard(row);
            refreshToolbarAndButtons();
        });
        row.checkBox = box;
        top.addView(box);

        LinearLayout srcCol = new LinearLayout(activity);
        srcCol.setOrientation(LinearLayout.VERTICAL);
        srcCol.setPadding(dp(4), 0, 0, 0);

        TextView srcTag = new TextView(activity);
        srcTag.setText(text("ИСКАЛИ", "LOOKED FOR"));
        srcTag.setTextColor(secondary);
        srcTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        srcTag.setTypeface(Typeface.DEFAULT_BOLD);
        srcCol.addView(srcTag);

        TextView srcTitle = new TextView(activity);
        srcTitle.setText(row.item.sourceLabel);
        srcTitle.setTextColor(primary);
        srcTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        srcTitle.setTypeface(Typeface.DEFAULT_BOLD);
        srcCol.addView(srcTitle);

        top.addView(srcCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(top);

        // Inner candidate block: Play button + SoundCloud top result details.
        LinearLayout matchBox = new LinearLayout(activity);
        matchBox.setOrientation(LinearLayout.HORIZONTAL);
        matchBox.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable innerShape = new GradientDrawable();
        innerShape.setColor(innerBg);
        innerShape.setCornerRadius(dp(12));
        matchBox.setBackground(innerShape);
        matchBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams matchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        matchLp.topMargin = dp(8);
        card.addView(matchBox, matchLp);
        row.matchBox = matchBox;

        TextView playBtn = new TextView(activity);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        playBtn.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        playLp.rightMargin = dp(10);
        playBtn.setOnClickListener(v -> {
            if (row.item.hasCandidate() && previewPlayer != null) {
                previewPlayer.toggle(row.item.trackId);
            }
        });
        row.playBtn = playBtn;
        matchBox.addView(playBtn, playLp);

        LinearLayout matchCol = new LinearLayout(activity);
        matchCol.setOrientation(LinearLayout.VERTICAL);

        TextView matchLabel = new TextView(activity);
        matchLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        matchLabel.setTypeface(Typeface.DEFAULT_BOLD);
        row.matchLabel = matchLabel;
        matchCol.addView(matchLabel);

        TextView matchTitle = new TextView(activity);
        matchTitle.setTextColor(primary);
        matchTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        matchTitle.setMaxLines(2);
        matchTitle.setEllipsize(TextUtils.TruncateAt.END);
        row.matchTitle = matchTitle;
        matchCol.addView(matchTitle);

        TextView matchMeta = new TextView(activity);
        matchMeta.setTextColor(secondary);
        matchMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        matchMeta.setSingleLine(true);
        matchMeta.setEllipsize(TextUtils.TruncateAt.END);
        row.matchMeta = matchMeta;
        matchCol.addView(matchMeta);

        matchBox.addView(matchCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView retryBtn = new TextView(activity);
        retryBtn.setText(text("Повторить", "Retry"));
        retryBtn.setTextColor(accent);
        retryBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        retryBtn.setTypeface(Typeface.DEFAULT_BOLD);
        retryBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        retryBtn.setBackground(ripple((accent & 0x00FFFFFF) | 0x26000000, dp(10), Color.TRANSPARENT));
        retryBtn.setOnClickListener(v -> retryRowLookup(row));
        row.retryBtn = retryBtn;
        matchBox.addView(retryBtn);

        // Tapping the card toggles the checkbox (play button & retry button handle their own clicks).
        card.setOnClickListener(v -> {
            if (!row.item.hasCandidate()) return;
            row.checked = !row.checked;
            row.checkBox.setChecked(row.checked);
            styleRowCard(row);
            refreshToolbarAndButtons();
        });

        bindRow(row);
        return card;
    }

    private View createFooter() {
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.VERTICAL);

        View divider = new View(activity);
        divider.setBackgroundColor(dividerColor);
        footer.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        LinearLayout inner = new LinearLayout(activity);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(16), dp(10), dp(16), dp(14));

        alsoLikeBox = new CheckBox(activity);
        alsoLikeBox.setText(text("Также лайкнуть выбранные треки", "Also like selected tracks"));
        alsoLikeBox.setTextColor(secondary);
        alsoLikeBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        alsoLikeBox.setButtonTintList(ColorStateList.valueOf(accent));
        alsoLikeBox.setChecked(record.liked != TransferRecord.LIKES_NOT_ASKED);
        LinearLayout.LayoutParams likeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        likeLp.bottomMargin = dp(8);
        inner.addView(alsoLikeBox, likeLp);

        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);

        exportBtn = new TextView(activity);
        exportBtn.setText(text("Экспорт списка", "Export list"));
        exportBtn.setTextColor(accent);
        exportBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        exportBtn.setTypeface(Typeface.DEFAULT_BOLD);
        exportBtn.setGravity(Gravity.CENTER);
        exportBtn.setMinHeight(dp(42));
        exportBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        exportBtn.setBackground(ripple((accent & 0x00FFFFFF) | 0x26000000, dp(21), Color.TRANSPARENT));
        exportBtn.setOnClickListener(v -> showExportMenu(unselectedLabels()));
        buttons.addView(exportBtn);

        buttons.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        confirmBtn = new TextView(activity);
        confirmBtn.setTextColor(contrast(accent));
        confirmBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        confirmBtn.setTypeface(Typeface.DEFAULT_BOLD);
        confirmBtn.setGravity(Gravity.CENTER);
        confirmBtn.setMinHeight(dp(42));
        confirmBtn.setPadding(dp(18), dp(9), dp(18), dp(9));
        confirmBtn.setBackground(ripple(0x33FFFFFF, dp(21), accent));
        confirmBtn.setOnClickListener(v -> onConfirmPressed());
        buttons.addView(confirmBtn);

        inner.addView(buttons);
        footer.addView(inner);
        return footer;
    }

    private void sizeWindow(Dialog d) {
        Window window = d.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        int width = Math.min(screenW - dp(24), dp(460));
        int height = Math.round(screenH * 0.84f);
        window.setLayout(width, height);
        window.setDimAmount(0.60f);
    }

    // endregion

    // region Row Binding & Playback State

    private void bindRow(RowState row) {
        MissingCandidate c = row.item;
        boolean hasCandidate = c.hasCandidate();
        row.checkBox.setEnabled(hasCandidate);
        if (!hasCandidate) row.checked = false;
        row.checkBox.setChecked(row.checked);
        styleRowCard(row);

        if (hasCandidate) {
            row.playBtn.setVisibility(View.VISIBLE);
            row.retryBtn.setVisibility(View.GONE);
            row.matchLabel.setText(text("ВОЗМОЖНО, ЭТО (SOUNDCLOUD)", "POSSIBLE MATCH (SOUNDCLOUD)"));
            row.matchLabel.setTextColor(accent);
            row.matchTitle.setText(c.title.isEmpty() ? c.urn : c.title);
            row.matchTitle.setVisibility(View.VISIBLE);

            StringBuilder meta = new StringBuilder();
            if (!c.artist.isEmpty()) meta.append(c.artist);
            String dur = MissingCandidate.formatDuration(c.durationMs);
            if (!dur.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(dur);
            }
            if (c.previewOnly) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(text("Превью 30с", "30s preview"));
            }
            row.matchMeta.setText(meta.toString());
            row.matchMeta.setVisibility(meta.length() > 0 ? View.VISIBLE : View.GONE);
            stylePlayButton(row);
        } else if (row.lookupFailed) {
            row.playBtn.setVisibility(View.GONE);
            row.retryBtn.setVisibility(View.VISIBLE);
            row.matchLabel.setText(text("НЕ УДАЛОСЬ ПРОВЕРИТЬ", "COULD NOT CHECK"));
            row.matchLabel.setTextColor(secondary);
            row.matchTitle.setText(text("Ошибка сети при поиске в SoundCloud", "Network error searching SoundCloud"));
            row.matchTitle.setVisibility(View.VISIBLE);
            row.matchMeta.setVisibility(View.GONE);
        } else if (!c.searched) {
            row.playBtn.setVisibility(View.GONE);
            row.retryBtn.setVisibility(View.GONE);
            row.matchLabel.setText(text("ПОИСК В SOUNDCLOUD…", "SEARCHING SOUNDCLOUD…"));
            row.matchLabel.setTextColor(secondary);
            row.matchTitle.setText(text("Подбираем первый результат по названию и автору",
                    "Looking up the top result by artist and title"));
            row.matchTitle.setVisibility(View.VISIBLE);
            row.matchMeta.setVisibility(View.GONE);
        } else {
            row.playBtn.setVisibility(View.GONE);
            row.retryBtn.setVisibility(View.GONE);
            row.matchLabel.setText(text("НЕТ ДОСТУПНОГО ТРЕКА", "NO PLAYABLE MATCH"));
            row.matchLabel.setTextColor(secondary);
            row.matchTitle.setText(text("Доступной полной версии не нашлось (только Go+ или заблокировано)",
                    "No playable full version found (only Go+ or blocked)"));
            row.matchTitle.setVisibility(View.VISIBLE);
            row.matchMeta.setVisibility(View.GONE);
        }
    }

    private void styleRowCard(RowState row) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(16));
        if (row.checked && row.item.hasCandidate()) {
            shape.setColor(blend(surface, accent, 0.12f));
            shape.setStroke(Math.max(1, dp(1.5f)), (accent & 0x00FFFFFF) | 0x99000000);
        } else {
            shape.setColor(cardBg);
            shape.setStroke(Math.max(1, dp(1)), dividerColor);
        }
        row.card.setBackground(shape);
    }

    private void updateAllPlayButtons() {
        if (closed.get()) return;
        for (RowState row : rows) {
            if (row.item.hasCandidate()) stylePlayButton(row);
        }
    }

    private void stylePlayButton(RowState row) {
        if (row.playBtn == null) return;
        String activeId = previewPlayer == null ? "" : previewPlayer.activeTrackId();
        TrackPreviewPlayer.State state = previewPlayer == null
                ? TrackPreviewPlayer.State.IDLE : previewPlayer.state();
        boolean isThis = row.item.hasCandidate() && row.item.trackId.equals(activeId)
                && state != TrackPreviewPlayer.State.IDLE;
        if (isThis && state == TrackPreviewPlayer.State.LOADING) {
            row.playBtn.setText("…");
            row.playBtn.setContentDescription(text("Загрузка предпрослушивания", "Loading preview"));
            row.playBtn.setTextColor(contrast(accent));
            row.playBtn.setBackground(ripple(0x33FFFFFF, dp(20), accent));
        } else if (isThis && state == TrackPreviewPlayer.State.PLAYING) {
            row.playBtn.setText("❚❚");
            row.playBtn.setContentDescription(text("Пауза", "Pause"));
            row.playBtn.setTextColor(contrast(accent));
            row.playBtn.setBackground(ripple(0x33FFFFFF, dp(20), accent));
        } else {
            row.playBtn.setText("▶");
            row.playBtn.setContentDescription(text("Прослушать", "Listen"));
            row.playBtn.setTextColor(accent);
            row.playBtn.setBackground(ripple((accent & 0x00FFFFFF) | 0x33000000, dp(20),
                    (accent & 0x00FFFFFF) | 0x24000000));
        }
    }

    private void refreshToolbarAndButtons() {
        int available = 0;
        int checked = 0;
        for (RowState row : rows) {
            if (row.item.hasCandidate()) {
                available++;
                if (row.checked) checked++;
            }
        }
        if (available == 0) {
            selectionCount.setText(text("Ненайденных треков: " + rows.size(), "Unmatched tracks: " + rows.size()));
            toggleAllBtn.setVisibility(View.GONE);
        } else {
            selectionCount.setText(text("Выбрано: " + checked + " из " + available,
                    "Selected: " + checked + " of " + available));
            toggleAllBtn.setVisibility(View.VISIBLE);
            toggleAllBtn.setText(checked == available
                    ? text("Снять все", "Clear all")
                    : text("Выбрать все", "Select all"));
        }

        alsoLikeBox.setVisibility(available > 0 ? View.VISIBLE : View.GONE);

        if (saving.get()) {
            confirmBtn.setEnabled(false);
            confirmBtn.setText(text("Добавляем…", "Adding…"));
            confirmBtn.setAlpha(0.7f);
            return;
        }
        confirmBtn.setEnabled(true);
        confirmBtn.setAlpha(1f);
        if (checked > 0) {
            confirmBtn.setText(text("Добавить (" + checked + ")", "Add (" + checked + ")"));
            confirmBtn.setBackground(ripple(0x33FFFFFF, dp(21), accent));
            confirmBtn.setTextColor(contrast(accent));
        } else {
            confirmBtn.setText(text("Закрыть", "Close"));
            confirmBtn.setBackground(ripple(0x22FFFFFF, dp(21), innerBg));
            confirmBtn.setTextColor(primary);
        }
    }

    private void toggleSelectAll() {
        int available = 0;
        int checked = 0;
        for (RowState row : rows) {
            if (row.item.hasCandidate()) {
                available++;
                if (row.checked) checked++;
            }
        }
        boolean target = checked < available;
        for (RowState row : rows) {
            if (row.item.hasCandidate()) {
                row.checked = target;
                row.checkBox.setChecked(target);
                styleRowCard(row);
            }
        }
        refreshToolbarAndButtons();
    }

    // endregion

    // region On-demand Candidate Lookup

    private void startPendingLookups() {
        List<RowState> pending = new ArrayList<>();
        for (RowState row : rows) {
            // Verify every unsearched item, every previously saved Go+ preview, and every saved candidate whose
            // stream has not yet been confirmed playable (skips Go+/blocked/unplayable results automatically).
            if (!row.item.searched || row.item.previewOnly || row.item.hasCandidate()) {
                pending.add(row);
            }
        }
        if (pending.isEmpty()) return;

        progressBox.setVisibility(View.VISIBLE);
        progressBar.setMax(pending.size());
        progressBar.setProgress(0);
        progressLabel.setText(text("Проверяем доступные треки: 0 из " + pending.size() + "…",
                "Checking playable tracks: 0 of " + pending.size() + "…"));

        AtomicInteger done = new AtomicInteger();
        int totalPending = pending.size();
        lookupPool = Executors.newFixedThreadPool(Math.min(LOOKUP_THREADS, totalPending));
        for (RowState row : pending) {
            lookupPool.execute(() -> {
                if (closed.get()) return;
                ClientProfiles.FoundTrack hit = null;
                boolean failed = false;
                try {
                    hit = SoundCloudSide.verifyOrFindPlayable(row.item);
                } catch (InterruptedException | java.io.InterruptedIOException ex) {
                    return;
                } catch (Exception ex) {
                    failed = true;
                    Logger.printInfo(() -> "Review lookup failed for " + row.item.sourceLabel + ": " + ex);
                }
                if (closed.get()) return;
                final ClientProfiles.FoundTrack found = hit;
                final boolean hadError = failed;
                final int finished = done.incrementAndGet();
                Utils.runOnMainThread(() -> {
                    if (closed.get() || activity.isFinishing()) return;
                    if (hadError) {
                        row.lookupFailed = true;
                    } else {
                        row.lookupFailed = false;
                        row.item = row.item.resolved(found);
                    }
                    bindRow(row);
                    refreshToolbarAndButtons();
                    progressBar.setProgress(finished);
                    if (finished >= totalPending) {
                        progressBox.setVisibility(View.GONE);
                        persistResolvedCandidates();
                    } else {
                        progressLabel.setText(text("Проверяем доступные треки: " + finished + " из " + totalPending + "…",
                                "Checking playable tracks: " + finished + " of " + totalPending + "…"));
                    }
                });
            });
        }
    }

    private void retryRowLookup(RowState row) {
        if (closed.get()) return;
        row.lookupFailed = false;
        row.item = new MissingCandidate(row.item.sourceId, row.item.sourceLabel, row.item.query,
                row.item.titleFallback, "", "", "", "", 0L, false, false);
        bindRow(row);
        Utils.runOnBackgroundThread(() -> {
            ClientProfiles.FoundTrack hit = null;
            boolean failed = false;
            try {
                hit = SoundCloudSide.searchTopCandidate(row.item.query, row.item.titleFallback);
            } catch (Exception ex) {
                failed = true;
                Logger.printInfo(() -> "Review retry failed for " + row.item.sourceLabel + ": " + ex);
            }
            if (closed.get()) return;
            final ClientProfiles.FoundTrack found = hit;
            final boolean hadError = failed;
            Utils.runOnMainThread(() -> {
                if (closed.get() || activity.isFinishing()) return;
                if (hadError) {
                    row.lookupFailed = true;
                } else {
                    row.lookupFailed = false;
                    row.item = row.item.resolved(found);
                    persistResolvedCandidates();
                }
                bindRow(row);
                refreshToolbarAndButtons();
            });
        });
    }

    private void persistResolvedCandidates() {
        List<MissingCandidate> snapshot = new ArrayList<>(rows.size());
        for (RowState row : rows) snapshot.add(row.item);
        Utils.runOnBackgroundThread(() -> TransferJob.saveResolvedCandidates(record, snapshot));
    }

    private void shutdownLookups() {
        ExecutorService pool = lookupPool;
        lookupPool = null;
        if (pool != null) pool.shutdownNow();
    }

    // endregion

    // region Confirm & Export

    private void onConfirmPressed() {
        List<MissingCandidate> selected = new ArrayList<>();
        for (RowState row : rows) {
            if (row.checked && row.item.hasCandidate()) selected.add(row.item);
        }
        if (selected.isEmpty()) {
            if (dialog != null) dialog.dismiss();
            return;
        }
        if (!saving.compareAndSet(false, true)) return;
        if (previewPlayer != null) previewPlayer.stop();
        refreshToolbarAndButtons();
        boolean alsoLike = alsoLikeBox != null && alsoLikeBox.isChecked();

        Utils.runOnBackgroundThread(() -> {
            TransferRecord updated = null;
            Exception error = null;
            try {
                updated = TransferJob.confirmMissing(record, selected, alsoLike);
            } catch (Exception ex) {
                error = ex;
                Logger.printException(() -> "Review: could not add confirmed tracks", ex);
            }
            final TransferRecord resultRecord = updated;
            final Exception failure = error;
            Utils.runOnMainThread(() -> {
                saving.set(false);
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (failure != null || resultRecord == null) {
                    refreshToolbarAndButtons();
                    String msg = failure instanceof SoundCloudSide.NotReadyException
                            ? text("SoundCloud ещё не готов: откройте библиотеку и попробуйте снова",
                                    "SoundCloud is not ready yet: open the library and try again")
                            : text("Не удалось добавить треки в плейлист. Попробуйте снова.",
                                    "Could not add tracks to the playlist. Please try again.");
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
                    return;
                }
                if (dialog != null && dialog.isShowing()) dialog.dismiss();
                if (onUpdated != null) onUpdated.accept(resultRecord);
                int addedCount = selected.size();
                if (resultRecord.missing.isEmpty()) {
                    Toast.makeText(activity,
                            text("Добавлено треков: " + addedCount + ". Все треки перенесены!",
                                    "Added " + addedCount + " tracks. All tracks are now transferred!"),
                            Toast.LENGTH_LONG).show();
                } else {
                    offerExportRemaining(activity, resultRecord.title, addedCount, resultRecord.missing);
                }
            });
        });
    }

    private List<String> unselectedLabels() {
        List<String> out = new ArrayList<>();
        for (RowState row : rows) {
            if (!row.checked) out.add(row.item.sourceLabel);
        }
        return out;
    }

    private void showExportMenu(List<String> labels) {
        if (labels.isEmpty()) {
            Toast.makeText(activity, text("Все треки уже отмечены галочкой", "All tracks are already ticked"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        String textList = joinLines(labels);
        showActionDialog(
                activity,
                text("Экспорт ненайденных треков", "Export unmatched tracks"),
                text("Треков в списке: " + labels.size()
                                + ". Можно сохранить их в текстовый файл (.txt) или скопировать в буфер обмена.",
                        "Tracks in the list: " + labels.size()
                                + ". Save them as a plain text file (.txt) or copy to the clipboard."),
                text("Сохранить в .txt", "Save .txt"),
                () -> exportToFile(activity, record.title, textList),
                text("Скопировать список", "Copy list"),
                () -> copyToClipboard(activity, record.title, textList),
                text("Отмена", "Cancel")
        );
    }

    /** Shown after adding selected tracks when some unmatched tracks still remain unselected. */
    static void offerExportRemaining(Activity activity, String title, int addedCount, List<String> remaining) {
        if (activity == null || activity.isFinishing() || remaining == null || remaining.isEmpty()) return;
        String textList = joinLines(remaining);
        showActionDialog(
                activity,
                text("Добавлено в плейлист: " + addedCount, "Added to playlist: " + addedCount),
                text("Остались ненайденные треки (" + remaining.size()
                                + "). Экспортировать их список в текстовый файл (.txt), чтобы не потерять?",
                        remaining.size() + " unmatched tracks remain. Export them as a plain text file (.txt) so you "
                                + "don't lose them?"),
                text("Сохранить в .txt", "Save .txt"),
                () -> exportToFile(activity, title, textList),
                text("Скопировать список", "Copy list"),
                () -> copyToClipboard(activity, title, textList),
                text("Закрыть", "Close")
        );
    }

    /**
     * Clean themed dialog with full-width vertically stacked buttons so long Russian/English labels never clip
     * on narrow phone screens.
     */
    static void showActionDialog(Activity activity, String titleText, String messageText,
                                 String primaryLabel, Runnable primaryAction,
                                 String secondaryLabel, Runnable secondaryAction,
                                 String dismissLabel) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        int surface = ArsoundTheme.palette(activity, "dialog");
        int primary = ArsoundTheme.palette(activity, "primary");
        int secondary = ArsoundTheme.palette(activity, "secondary");
        int accent = ArsoundTheme.palette(activity, "special");
        int border = (accent & 0x00FFFFFF) | 0x44000000;
        int secondaryBg = blend(surface, primary, 0.08f);

        Dialog d = new Dialog(activity);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Dimens.dp(activity, 20), Dimens.dp(activity, 20),
                Dimens.dp(activity, 20), Dimens.dp(activity, 16));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Dimens.dp(activity, 22));
        bg.setColor(surface);
        bg.setStroke(Math.max(1, Dimens.dp(activity, 1)), border);
        root.setBackground(bg);

        TextView titleView = new TextView(activity);
        titleView.setText(titleText);
        titleView.setTextColor(primary);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(titleView);

        TextView msgView = new TextView(activity);
        msgView.setText(messageText);
        msgView.setTextColor(secondary);
        msgView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        msgView.setLineSpacing(Dimens.dp(activity, 2), 1f);
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = Dimens.dp(activity, 10);
        msgLp.bottomMargin = Dimens.dp(activity, 18);
        root.addView(msgView, msgLp);

        if (primaryLabel != null && !primaryLabel.isEmpty()) {
            TextView btn = makeStackedButton(activity, primaryLabel, contrast(accent), accent, 0x33FFFFFF, true);
            btn.setOnClickListener(v -> {
                d.dismiss();
                if (primaryAction != null) primaryAction.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Dimens.dp(activity, 8);
            root.addView(btn, lp);
        }

        if (secondaryLabel != null && !secondaryLabel.isEmpty()) {
            TextView btn = makeStackedButton(activity, secondaryLabel, primary, secondaryBg,
                    (accent & 0x00FFFFFF) | 0x26000000, true);
            btn.setOnClickListener(v -> {
                d.dismiss();
                if (secondaryAction != null) secondaryAction.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Dimens.dp(activity, 6);
            root.addView(btn, lp);
        }

        if (dismissLabel != null && !dismissLabel.isEmpty()) {
            TextView btn = makeStackedButton(activity, dismissLabel, secondary, Color.TRANSPARENT,
                    (primary & 0x00FFFFFF) | 0x1A000000, false);
            btn.setOnClickListener(v -> d.dismiss());
            root.addView(btn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        d.setContentView(root);
        d.show();
        Window window = d.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(screenW - Dimens.dp(activity, 32), Dimens.dp(activity, 400));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setDimAmount(0.55f);
        }
    }

    private static TextView makeStackedButton(Activity activity, String label, int textColor,
                                              int bgColor, int rippleColor, boolean bold) {
        TextView btn = new TextView(activity);
        btn.setText(label);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        if (bold) btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(Dimens.dp(activity, 44));
        btn.setPadding(Dimens.dp(activity, 16), Dimens.dp(activity, 10),
                Dimens.dp(activity, 16), Dimens.dp(activity, 10));
        btn.setBackground(ripple(rippleColor, Dimens.dp(activity, 14), bgColor));
        return btn;
    }

    static void exportToFile(Context context, String title, String content) {
        String fileName = MissingCandidate.exportFileName(title, text("не найдено", "not found"));
        ImportActivity.exportText(context, fileName, content);
    }

    static void copyToClipboard(Context context, String title, String content) {
        try {
            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            clipboard.setPrimaryClip(ClipData.newPlainText(title == null ? "Tracks" : title, content));
            Toast.makeText(context, text("Список скопирован", "List copied"), Toast.LENGTH_SHORT).show();
        } catch (RuntimeException ex) {
            Logger.printInfo(() -> "Could not copy missing tracks: " + ex);
        }
    }

    static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    // endregion

    // region Helpers

    private int dp(float value) {
        return Dimens.dp(activity, value);
    }

    private static int blend(int base, int overlay, float amount) {
        int r = Math.round(Color.red(base) * (1f - amount) + Color.red(overlay) * amount);
        int g = Math.round(Color.green(base) * (1f - amount) + Color.green(overlay) * amount);
        int b = Math.round(Color.blue(base) * (1f - amount) + Color.blue(overlay) * amount);
        return Color.argb(255, Math.max(0, Math.min(255, r)),
                Math.max(0, Math.min(255, g)), Math.max(0, Math.min(255, b)));
    }

    private static RippleDrawable ripple(int rippleColor, float radius, int bgColor) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(radius);
        shape.setColor(bgColor);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), shape, null);
    }

    private static final class LifecycleWatcher implements Application.ActivityLifecycleCallbacks {
        private final Activity activity;
        private final Dialog dialog;
        private boolean stopped;

        LifecycleWatcher(Activity activity, Dialog dialog) {
            this.activity = activity;
            this.dialog = dialog;
        }

        void stop() {
            if (stopped) return;
            stopped = true;
            try {
                activity.getApplication().unregisterActivityLifecycleCallbacks(this);
            } catch (Exception ignored) {
            }
        }

        @Override
        public void onActivityDestroyed(Activity destroyed) {
            if (destroyed != activity) return;
            stop();
            try {
                if (dialog.isShowing()) dialog.dismiss();
            } catch (Exception ignored) {
            }
        }

        @Override public void onActivityCreated(Activity a, Bundle b) {}
        @Override public void onActivityStarted(Activity a) {}
        @Override public void onActivityResumed(Activity a) {}
        @Override public void onActivityPaused(Activity a) {}
        @Override public void onActivityStopped(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    }

    // endregion
}
