package app.revanced.extension.soundcloud.lyrics;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;

import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Colors;
import app.revanced.extension.soundcloud.shared.Dimens;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * Theme-adaptive dialog for fine per-line subtitle timestamp editing, opened from {@link LyricsSyncDock}.
 * Shows a live playback clock, a "shift following lines" ripple toggle, tap-to-seek preview on any line,
 * precision −0.2s/+0.2s nudges, and a one-tap "Now" button to snap a line to the current vocal timestamp.
 */
final class LyricsLineEditor {
    interface Done {
        void onSave(long[] editedTimes);

        void onResetAll();
    }

    private static final long LINE_NUDGE_MS = 200L;
    private static final long CLOCK_POLL_MS = 120L;

    private LyricsLineEditor() {
    }

    static void show(Context context, TrackInfo track, Lyrics displayedLyrics, Typeface face, Done callback) {
        if (context == null || track == null || displayedLyrics == null || displayedLyrics.lines.length == 0) return;

        int accent = ArsoundTheme.palette(context, "special");
        int primary = ArsoundTheme.palette(context, "primary");
        int secondary = ArsoundTheme.palette(context, "secondary");
        int onAccent = Colors.contrast(accent);

        long[] working = LyricsTiming.initialTimes(displayedLyrics, track.durationMs);
        boolean[] ripple = {true};
        int count = displayedLyrics.lines.length;
        TextView[] timeViews = new TextView[count];
        LinearLayout[] rowViews = new LinearLayout[count];

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(context, 16), dp(context, 4), dp(context, 16), dp(context, 4));
        // Keep our custom themed accents untouched by ArsoundDialog.tintFields.
        root.setTag(ArsoundDialog.KEEP_COLORS);

        // Top controls bar: live track clock + ripple toggle chip.
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topParams.bottomMargin = dp(context, 10);

        TextView clockPill = new TextView(context);
        clockPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clockPill.setTypeface(face != null ? face : Typeface.MONOSPACE, Typeface.BOLD);
        clockPill.setTextColor(accent);
        clockPill.setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6));
        GradientDrawable clockBg = new GradientDrawable();
        clockBg.setCornerRadius(dp(context, 12));
        clockBg.setColor(Colors.withAlpha(accent, 0x24));
        clockPill.setBackground(clockBg);
        topBar.addView(clockPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        topBar.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView rippleChip = new TextView(context);
        rippleChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        if (face != null) rippleChip.setTypeface(face);
        rippleChip.setPadding(dp(context, 11), dp(context, 6), dp(context, 11), dp(context, 6));
        Runnable styleRipple = () -> {
            boolean on = ripple[0];
            rippleChip.setText(on ? text("✓ Сдвигать следующие", "✓ Shift following")
                    : text("Только эту строку", "This line only"));
            rippleChip.setTextColor(on ? onAccent : secondary);
            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setCornerRadius(dp(context, 14));
            chipBg.setColor(on ? accent : Colors.withAlpha(primary, 0x14));
            rippleChip.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(Colors.withAlpha(accent, 0x40)), chipBg, null));
        };
        styleRipple.run();
        rippleChip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            ripple[0] = !ripple[0];
            styleRipple.run();
        });
        topBar.addView(rippleChip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(topBar, topParams);

        TextView tip = new TextView(context);
        tip.setText(text("Нажмите на строку для перемотки, «●» — привязать к текущему моменту песни.",
                "Tap a line to seek and preview, or \"●\" to snap it to the current song time."));
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tip.setTextColor(secondary);
        LinearLayout.LayoutParams tipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipParams.bottomMargin = dp(context, 10);
        root.addView(tip, tipParams);

        Runnable refreshTimes = () -> {
            for (int i = 0; i < count; i++) {
                if (timeViews[i] != null) timeViews[i].setText(LyricsTiming.formatTime(working[i]));
            }
        };

        // Line rows.
        for (int i = 0; i < count; i++) {
            String line = displayedLyrics.lines[i];
            if (line == null || line.trim().isEmpty()) continue;
            final int index = i;

            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8));
            GradientDrawable rowBg = new GradientDrawable();
            rowBg.setCornerRadius(dp(context, 14));
            rowBg.setColor(Colors.withAlpha(primary, 0x0C));
            row.setBackground(rowBg);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(context, 7);
            rowViews[i] = row;

            // Lyric text (tap to seek ~1.2s before line to preview).
            TextView lyricText = new TextView(context);
            lyricText.setText(line.trim());
            lyricText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            if (face != null) lyricText.setTypeface(face);
            lyricText.setTextColor(primary);
            lyricText.setOnClickListener(v -> {
                long previewPos = Math.max(0L, working[index] - 1_200L);
                LyricsClock.seekTo(track.urn, previewPos);
            });
            row.addView(lyricText, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Controls row: timestamp + −0.2 + +0.2 + Now.
            LinearLayout controls = new LinearLayout(context);
            controls.setOrientation(LinearLayout.HORIZONTAL);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams ctrlParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ctrlParams.topMargin = dp(context, 6);

            TextView ts = new TextView(context);
            ts.setText(LyricsTiming.formatTime(working[index]));
            ts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            ts.setTypeface(face != null ? face : Typeface.MONOSPACE, Typeface.BOLD);
            ts.setTextColor(secondary);
            timeViews[i] = ts;
            controls.addView(ts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView minus = miniBtn(context, face, "−0.2", primary, accent);
            minus.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                long[] updated = LyricsTiming.shiftLine(working, index, -LINE_NUDGE_MS, ripple[0]);
                System.arraycopy(updated, 0, working, 0, working.length);
                refreshTimes.run();
            });
            controls.addView(minus, btnParams(context, 0));

            TextView plus = miniBtn(context, face, "+0.2", primary, accent);
            plus.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                long[] updated = LyricsTiming.shiftLine(working, index, LINE_NUDGE_MS, ripple[0]);
                System.arraycopy(updated, 0, working, 0, working.length);
                refreshTimes.run();
            });
            controls.addView(plus, btnParams(context, 5));

            TextView snap = miniAccentBtn(context, face, text("● Сейчас", "● Now"), accent, onAccent);
            snap.setOnClickListener(v -> {
                long pos = LyricsClock.positionFor(track.urn);
                if (pos < 0) return;
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                long[] updated = LyricsTiming.setLineTime(working, index, pos, ripple[0]);
                System.arraycopy(updated, 0, working, 0, working.length);
                refreshTimes.run();
            });
            controls.addView(snap, btnParams(context, 6));

            row.addView(controls, ctrlParams);
            root.addView(row, rowParams);
        }

        // Poll current playback position to update the clock pill & highlight the active row live.
        Handler handler = new Handler(Looper.getMainLooper());
        int[] highlighted = {-1};
        Runnable poll = new Runnable() {
            @Override
            public void run() {
                long pos = LyricsClock.positionFor(track.urn);
                clockPill.setText((LyricsClock.isPlaying() ? "▶ " : "⏸ ")
                        + (pos >= 0 ? LyricsTiming.formatTime(pos) : "00:00.0"));
                int activeIdx = -1;
                if (pos >= 0) {
                    for (int i = 0; i < working.length; i++) {
                        if (working[i] <= pos + 150L) activeIdx = i;
                        else break;
                    }
                }
                if (activeIdx != highlighted[0]) {
                    if (highlighted[0] >= 0 && highlighted[0] < count && rowViews[highlighted[0]] != null) {
                        styleRow(context, rowViews[highlighted[0]], timeViews[highlighted[0]], false, primary, secondary, accent);
                    }
                    if (activeIdx >= 0 && activeIdx < count && rowViews[activeIdx] != null) {
                        styleRow(context, rowViews[activeIdx], timeViews[activeIdx], true, primary, secondary, accent);
                    }
                    highlighted[0] = activeIdx;
                }
                handler.postDelayed(this, CLOCK_POLL_MS);
            }
        };

        Dialog dialog = new ArsoundDialog(context)
                .setTitle(text("Настройка строк", "Edit line timings"))
                .setView(root)
                .setNeutralButton(text("Сбросить", "Reset"), (d, w) -> callback.onResetAll())
                .setNegativeButton(text("Отмена", "Cancel"), null)
                .setPositiveButton(text("Сохранить", "Save"), (d, w) -> callback.onSave(Arrays.copyOf(working, working.length)))
                .setOnDismissListener(d -> handler.removeCallbacks(poll))
                .show();
        if (dialog.isShowing()) handler.post(poll);
    }

    private static void styleRow(Context context, LinearLayout row, TextView ts, boolean active,
                                 int primary, int secondary, int accent) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 14));
        bg.setColor(Colors.withAlpha(active ? accent : primary, active ? 0x24 : 0x0C));
        if (active) bg.setStroke(Math.max(1, dp(context, 1)), Colors.withAlpha(accent, 0x80));
        row.setBackground(bg);
        if (ts != null) ts.setTextColor(active ? accent : secondary);
    }

    private static TextView miniBtn(Context context, Typeface face, String label, int primary, int accent) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        if (face != null) view.setTypeface(face);
        view.setTextColor(primary);
        view.setPadding(dp(context, 9), dp(context, 5), dp(context, 9), dp(context, 5));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 10));
        bg.setColor(Colors.withAlpha(primary, 0x16));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(Colors.withAlpha(accent, 0x40)), bg, null));
        return view;
    }

    private static TextView miniAccentBtn(Context context, Typeface face, String label, int accent, int onAccent) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        view.setTypeface(face != null ? face : Typeface.DEFAULT_BOLD, Typeface.BOLD);
        view.setTextColor(onAccent);
        view.setPadding(dp(context, 10), dp(context, 5), dp(context, 10), dp(context, 5));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 10));
        bg.setColor(accent);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null));
        return view;
    }

    private static LinearLayout.LayoutParams btnParams(Context context, int leftDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (leftDp > 0) p.leftMargin = dp(context, leftDp);
        return p;
    }

    private static int dp(Context context, float value) {
        return Dimens.dp(context, value);
    }
}
