package app.revanced.extension.soundcloud.lyrics;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.revanced.extension.soundcloud.shared.Colors;
import app.revanced.extension.soundcloud.shared.Dimens;

/**
 * Full-width SoundCloud-styled Play/Pause pill that smoothly replaces the player's comment input bar
 * ({@code quick_comments_compose_view}) with a horizontal fill-reveal animation while lyrics are shown.
 */
final class LyricsPlayBar extends LinearLayout {
    private final PlayPauseGlyph glyph;
    private final TextView label;
    private float reveal;
    private boolean playing;

    LyricsPlayBar(Context context, int accent, Runnable onTogglePlay) {
        super(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER);
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);

        float radius = dp(24);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radius);
        bg.setColor(0xD91A1A1A);
        bg.setStroke(Math.round(dp(1)), 0x38FFFFFF);
        setBackground(new RippleDrawable(ColorStateList.valueOf(Colors.withAlpha(accent, 0x44)), bg, null));

        glyph = new PlayPauseGlyph(context);
        int glyphSize = Math.round(dp(18));
        LayoutParams glyphParams = new LayoutParams(glyphSize, glyphSize);
        glyphParams.rightMargin = Math.round(dp(10));
        addView(glyph, glyphParams);

        label = new TextView(context);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(0xFFFFFFFF);
        label.setSingleLine(true);
        addView(label, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        setPlaying(LyricsClock.isPlaying());
        setOnClickListener(v -> onTogglePlay.run());
    }

    /** Updates the play/pause icon and text to match the current playback state. */
    void setPlaying(boolean isPlaying) {
        this.playing = isPlaying;
        glyph.setPlaying(isPlaying);
        String caption = isPlaying ? text("Пауза", "Pause") : text("Воспроизвести", "Play");
        label.setText(caption);
        setContentDescription(caption);
    }

    /**
     * Drives the smooth horizontal fill-reveal animation ({@code 0f} hidden -> {@code 1f} full width).
     */
    void setReveal(float progress) {
        float clamped = Math.max(0f, Math.min(1f, progress));
        if (Math.abs(clamped - reveal) < 0.002f && (getVisibility() == VISIBLE) == (clamped > 0.01f)) return;
        reveal = clamped;
        boolean visible = clamped > 0.01f;
        setVisibility(visible ? VISIBLE : GONE);
        setAlpha(visible ? Math.min(1f, clamped * 1.4f) : 0f);
        invalidate();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (reveal <= 0.01f) return;
        if (reveal >= 0.995f) {
            super.dispatchDraw(canvas);
            return;
        }
        int save = canvas.save();
        canvas.clipRect(0f, 0f, getWidth() * reveal, getHeight());
        super.dispatchDraw(canvas);
        canvas.restoreToCount(save);
    }

    private float dp(float value) {
        return Dimens.dpExact(getContext(), value);
    }

    /** Crisp white Play triangle / Pause bars drawn directly on Canvas. */
    private static final class PlayPauseGlyph extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path playPath = new Path();
        private boolean playing;

        PlayPauseGlyph(Context context) {
            super(context);
            paint.setColor(0xFFFFFFFF);
            paint.setStyle(Paint.Style.FILL);
        }

        void setPlaying(boolean playing) {
            if (this.playing == playing) return;
            this.playing = playing;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (playing) {
                float barW = w * 0.26f;
                float gap = w * 0.18f;
                float top = h * 0.14f;
                float bottom = h * 0.86f;
                float left1 = (w - 2 * barW - gap) * 0.5f;
                float left2 = left1 + barW + gap;
                float r = barW * 0.35f;
                canvas.drawRoundRect(left1, top, left1 + barW, bottom, r, r, paint);
                canvas.drawRoundRect(left2, top, left2 + barW, bottom, r, r, paint);
            } else {
                playPath.reset();
                playPath.moveTo(w * 0.24f, h * 0.14f);
                playPath.lineTo(w * 0.86f, h * 0.50f);
                playPath.lineTo(w * 0.24f, h * 0.86f);
                playPath.close();
                canvas.drawPath(playPath, paint);
            }
        }
    }
}
