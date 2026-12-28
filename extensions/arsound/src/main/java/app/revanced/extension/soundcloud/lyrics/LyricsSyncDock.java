package app.revanced.extension.soundcloud.lyrics;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import app.revanced.extension.soundcloud.shared.Colors;
import app.revanced.extension.soundcloud.shared.Dimens;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * Floating theme-adaptive subtitle timing adjuster shown at the bottom of the lyrics overlay after holding the
 * lyrics button for 3 seconds. Lets the user nudge timing live while watching the highlighted line react in real
 * time, scrub smoothly with a slider, reset to original timings, or open {@link LyricsLineEditor} for per-line edits.
 */
final class LyricsSyncDock extends LinearLayout {
    interface Host {
        void onOffsetChanged(long newOffsetMs);

        void onResetTiming();

        void onOpenLineEditor();

        void onCloseSyncDock();
    }

    /** Slider range in tenths of a second: -15.0s .. +15.0s (300 steps of 0.1s). */
    private static final int SLIDER_HALF_STEPS = 150;
    private static final long STEP_MS = 100L;
    private static final long[] NUDGES_MS = {-1_000L, -500L, -100L, 100L, 500L, 1_000L};

    private final Host host;
    private final int accent;
    private final int primary;
    private final int secondary;
    private final int surface;

    private final TextView offsetBadge;
    private final SeekBar slider;
    private final TextView resetButton;
    private final TextView linesButton;
    private boolean updatingSlider;
    private long currentOffsetMs;
    private boolean hasCustomLines;

    LyricsSyncDock(Context context, Typeface face, Host host) {
        super(context);
        this.host = host;
        this.accent = ArsoundTheme.palette(context, "special");
        this.primary = ArsoundTheme.palette(context, "primary");
        this.secondary = ArsoundTheme.palette(context, "secondary");
        this.surface = ArsoundTheme.palette(context, "dialog");

        setOrientation(VERTICAL);
        setClickable(true);
        setFocusable(true);
        setElevation(dp(12));
        setPadding(dp(14), dp(12), dp(14), dp(12));

        GradientDrawable card = new GradientDrawable();
        card.setColor(Colors.withAlpha(surface, 0xEC));
        card.setCornerRadius(dp(22));
        card.setStroke(Math.max(1, dp(1)), Colors.withAlpha(accent, 0x55));
        setBackground(card);

        // Header: title + live offset badge + Done pill.
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(context);
        title.setText(text("Коррекция субтитров", "Lyrics sync"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(face != null ? face : Typeface.DEFAULT_BOLD, Typeface.BOLD);
        title.setTextColor(primary);
        title.setSingleLine(true);
        header.addView(title, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        offsetBadge = new TextView(context);
        offsetBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        offsetBadge.setTypeface(face != null ? face : Typeface.DEFAULT_BOLD, Typeface.BOLD);
        offsetBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        LayoutParams badgeParams = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeParams.rightMargin = dp(8);
        header.addView(offsetBadge, badgeParams);

        TextView done = makeAccentPill(context, face, text("Готово", "Done"));
        done.setOnClickListener(v -> host.onCloseSyncDock());
        header.addView(done, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(header, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Direction guide labels above slider.
        LinearLayout guide = new LinearLayout(context);
        guide.setOrientation(HORIZONTAL);
        guide.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams guideParams = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        guideParams.topMargin = dp(10);

        TextView earlier = new TextView(context);
        earlier.setText(text("◀ Раньше", "◀ Earlier"));
        earlier.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        earlier.setTextColor(secondary);
        guide.addView(earlier, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView hint = new TextView(context);
        hint.setText(text("Сдвиг времени", "Timing offset"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hint.setTextColor(Colors.withAlpha(secondary, 0xAA));
        hint.setGravity(Gravity.CENTER);
        guide.addView(hint, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView later = new TextView(context);
        later.setText(text("Позже ▶", "Later ▶"));
        later.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        later.setTextColor(secondary);
        later.setGravity(Gravity.END);
        guide.addView(later, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addView(guide, guideParams);

        // Smooth SeekBar centered at 0.0s.
        slider = new SeekBar(context);
        slider.setMax(SLIDER_HALF_STEPS * 2);
        slider.setProgress(SLIDER_HALF_STEPS);
        slider.setThumbTintList(ColorStateList.valueOf(accent));
        slider.setProgressTintList(ColorStateList.valueOf(accent));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(Colors.withAlpha(secondary, 0x55)));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || updatingSlider) return;
                long offset = (progress - SLIDER_HALF_STEPS) * STEP_MS;
                currentOffsetMs = offset;
                renderState();
                host.onOffsetChanged(offset);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        LayoutParams sliderParams = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sliderParams.topMargin = dp(2);
        addView(slider, sliderParams);

        // Six precision nudge pills (-1s .. +1s).
        LinearLayout nudges = new LinearLayout(context);
        nudges.setOrientation(HORIZONTAL);
        nudges.setGravity(Gravity.CENTER);
        LayoutParams nudgesParams = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nudgesParams.topMargin = dp(6);
        String unit = text("с", "s");
        for (int i = 0; i < NUDGES_MS.length; i++) {
            final long delta = NUDGES_MS[i];
            String label = formatNudgeLabel(delta, unit);
            TextView pill = makeSoftPill(context, face, label, 12);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(2), dp(8), dp(2), dp(8));
            pill.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                currentOffsetMs += delta;
                syncSlider();
                renderState();
                host.onOffsetChanged(currentOffsetMs);
            });
            LayoutParams p = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) p.leftMargin = dp(5);
            nudges.addView(pill, p);
        }
        addView(nudges, nudgesParams);

        // Bottom utility row: per-line editor + Reset.
        LinearLayout footer = new LinearLayout(context);
        footer.setOrientation(HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams footerParams = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerParams.topMargin = dp(10);

        linesButton = makeSoftPill(context, face, text("✎  Настроить строки", "✎  Edit lines"), 13);
        linesButton.setGravity(Gravity.CENTER);
        linesButton.setPadding(dp(12), dp(9), dp(12), dp(9));
        linesButton.setOnClickListener(v -> host.onOpenLineEditor());
        LayoutParams linesParams = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        linesParams.rightMargin = dp(8);
        footer.addView(linesButton, linesParams);

        resetButton = makeSoftPill(context, face, text("↺  Сбросить", "↺  Reset"), 13);
        resetButton.setGravity(Gravity.CENTER);
        resetButton.setPadding(dp(14), dp(9), dp(14), dp(9));
        resetButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            host.onResetTiming();
        });
        footer.addView(resetButton, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(footer, footerParams);

        renderState();
    }

    /** Updates the dock UI to reflect the track's current adjustment and whether per-line editing is available. */
    void setState(LyricsTiming.Adjustment adjustment, boolean hasLines) {
        currentOffsetMs = adjustment == null ? 0L : adjustment.offsetMs;
        hasCustomLines = adjustment != null && adjustment.customTimes != null;
        linesButton.setEnabled(hasLines);
        linesButton.setAlpha(hasLines ? 1f : 0.45f);
        syncSlider();
        renderState();
    }

    void showAnimated() {
        animate().cancel();
        if (getVisibility() != VISIBLE) {
            setVisibility(VISIBLE);
            setAlpha(0f);
            setTranslationY(dp(24));
        }
        animate().alpha(1f).translationY(0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator(1.8f)).start();
    }

    void hideAnimated(Runnable after) {
        if (getVisibility() != VISIBLE) {
            if (after != null) after.run();
            return;
        }
        animate().cancel();
        animate().alpha(0f).translationY(dp(20)).setDuration(160).withEndAction(() -> {
            setVisibility(GONE);
            if (after != null) after.run();
        }).start();
    }

    private void syncSlider() {
        updatingSlider = true;
        int steps = (int) Math.max(-SLIDER_HALF_STEPS, Math.min(SLIDER_HALF_STEPS, Math.round(currentOffsetMs / (double) STEP_MS)));
        slider.setProgress(SLIDER_HALF_STEPS + steps);
        updatingSlider = false;
    }

    private void renderState() {
        String formatted = LyricsTiming.formatOffset(currentOffsetMs, text("с", "s"));
        if (hasCustomLines) formatted += " · ✎";
        offsetBadge.setText(formatted);
        boolean modified = currentOffsetMs != 0L || hasCustomLines;
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(12));
        badgeBg.setColor(Colors.withAlpha(modified ? accent : secondary, modified ? 0x33 : 0x22));
        offsetBadge.setBackground(badgeBg);
        offsetBadge.setTextColor(modified ? accent : secondary);

        resetButton.setEnabled(modified);
        resetButton.setAlpha(modified ? 1f : 0.42f);
    }

    private static String formatNudgeLabel(long deltaMs, String unit) {
        if (deltaMs == -1_000L) return "−1" + unit;
        if (deltaMs == 1_000L) return "+1" + unit;
        if (deltaMs == -500L) return "−0.5";
        if (deltaMs == 500L) return "+0.5";
        if (deltaMs == -100L) return "−0.1";
        return "+0.1";
    }

    private TextView makeSoftPill(Context context, Typeface face, String label, float sp) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (face != null) view.setTypeface(face);
        view.setTextColor(primary);
        view.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(Colors.withAlpha(primary, 0x16));
        bg.setStroke(Math.max(1, dp(1)), Colors.withAlpha(primary, 0x26));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(Colors.withAlpha(accent, 0x40)), bg, null));
        return view;
    }

    private TextView makeAccentPill(Context context, Typeface face, String label) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        view.setTypeface(face != null ? face : Typeface.DEFAULT_BOLD, Typeface.BOLD);
        view.setTextColor(Colors.contrast(accent));
        view.setSingleLine(true);
        view.setPadding(dp(14), dp(7), dp(14), dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(accent);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null));
        return view;
    }

    private int dp(float value) {
        return Dimens.dp(getContext(), value);
    }
}
