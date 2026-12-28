package app.revanced.extension.soundcloud.lyrics;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;

import app.revanced.extension.soundcloud.shared.Colors;
import app.revanced.extension.soundcloud.shared.Dimens;

/**
 * Recognises both a normal tap (toggles lyrics) and a 3-second continuous hold (opens subtitle timing adjustment)
 * on the player's lyrics button, drawing a smooth theme-accent circular progress ring while the button is held.
 * Used by {@link LyricsLayer}.
 */
final class LyricsHoldHelper implements View.OnTouchListener {
    /** Total hold time required to open the subtitle timing adjuster. */
    static final long HOLD_DURATION_MS = 3_000L;
    /** Brief grace delay before showing the hold ring so normal taps never flicker. */
    private static final long RING_DELAY_MS = 280L;
    /** Maximum press duration that still counts as a regular tap on release. */
    private static final long TAP_MAX_MS = 550L;

    private final View button;
    private final Runnable onTap;
    private final Runnable onHoldComplete;
    private final int touchSlop;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HoldRingDrawable ring;

    private boolean tracking;
    private boolean triggered;
    private float downX, downY;
    private long downTime;
    private ValueAnimator animator;
    private Drawable previousForeground;
    private boolean foregroundApplied;

    private final Runnable startRing = new Runnable() {
        @Override
        public void run() {
            if (!tracking || triggered) return;
            ring.setAccent(LyricsManager.accent(button.getContext()));
            ring.setProgress(0f);
            applyForeground();
            button.animate().scaleX(1.08f).scaleY(1.08f).setDuration(180).start();
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(HOLD_DURATION_MS - RING_DELAY_MS);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> ring.setProgress((float) a.getAnimatedValue()));
            animator.start();
        }
    };

    private final Runnable fireHold = new Runnable() {
        @Override
        public void run() {
            if (!tracking || triggered) return;
            triggered = true;
            tracking = false;
            clearHoldVisuals();
            button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            button.setScaleX(1.16f);
            button.setScaleY(1.16f);
            button.animate().scaleX(1f).scaleY(1f).setDuration(260)
                    .setInterpolator(new OvershootInterpolator(2.0f)).start();
            onHoldComplete.run();
        }
    };

    private LyricsHoldHelper(View button, Runnable onTap, Runnable onHoldComplete) {
        this.button = button;
        this.onTap = onTap;
        this.onHoldComplete = onHoldComplete;
        this.touchSlop = ViewConfiguration.get(button.getContext()).getScaledTouchSlop();
        this.ring = new HoldRingDrawable(Dimens.dpExact(button.getContext(), 2.5f),
                LyricsManager.accent(button.getContext()));
    }

    static void attach(View button, Runnable onTap, Runnable onHoldComplete) {
        LyricsHoldHelper helper = new LyricsHoldHelper(button, onTap, onHoldComplete);
        button.setOnTouchListener(helper);
        // Keep accessibility click working while suppressing duplicate native click on touch.
        button.setOnClickListener(v -> onTap.run());
        button.setLongClickable(true);
    }

    @Override
    public boolean onTouch(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelPending();
                tracking = true;
                triggered = false;
                downX = event.getX();
                downY = event.getY();
                downTime = SystemClock.uptimeMillis();
                v.setPressed(true);
                handler.postDelayed(startRing, RING_DELAY_MS);
                handler.postDelayed(fireHold, HOLD_DURATION_MS);
                return true;

            case MotionEvent.ACTION_MOVE:
                if (!tracking) return true;
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                boolean outside = event.getX() < -touchSlop || event.getY() < -touchSlop
                        || event.getX() > v.getWidth() + touchSlop || event.getY() > v.getHeight() + touchSlop;
                if (outside || dx * dx + dy * dy > (float) (touchSlop * 2) * (touchSlop * 2)) {
                    cancelPending();
                    v.setPressed(false);
                }
                return true;

            case MotionEvent.ACTION_UP:
                v.setPressed(false);
                boolean wasTracking = tracking;
                boolean wasTriggered = triggered;
                long heldMs = SystemClock.uptimeMillis() - downTime;
                cancelPending();
                if (wasTracking && !wasTriggered && heldMs <= TAP_MAX_MS) {
                    v.playSoundEffect(android.view.SoundEffectConstants.CLICK);
                    onTap.run();
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                v.setPressed(false);
                cancelPending();
                return true;

            default:
                return false;
        }
    }

    private void cancelPending() {
        tracking = false;
        handler.removeCallbacks(startRing);
        handler.removeCallbacks(fireHold);
        clearHoldVisuals();
    }

    private void applyForeground() {
        if (foregroundApplied) return;
        previousForeground = button.getForeground();
        button.setForeground(ring);
        foregroundApplied = true;
    }

    private void clearHoldVisuals() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        ring.setProgress(0f);
        if (foregroundApplied) {
            button.setForeground(previousForeground);
            previousForeground = null;
            foregroundApplied = false;
        }
        if (!triggered) {
            button.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
        }
    }

    /** Sweeping circular progress arc drawn around the lyrics button while held. */
    private static final class HoldRingDrawable extends Drawable {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private final float strokeWidth;
        private float progress;

        HoldRingDrawable(float strokeWidth, int accent) {
            this.strokeWidth = strokeWidth;
            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(strokeWidth);
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeWidth(strokeWidth);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
            setAccent(accent);
        }

        void setAccent(int accent) {
            trackPaint.setColor(Colors.withAlpha(accent, 0x38));
            arcPaint.setColor(accent | 0xFF000000);
        }

        void setProgress(float value) {
            progress = Math.max(0f, Math.min(1f, value));
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            if (progress <= 0.001f) return;
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float inset = strokeWidth * 0.7f;
            oval.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
            canvas.drawOval(oval, trackPaint);
            canvas.drawArc(oval, -90f, 360f * progress, false, arcPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            arcPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            arcPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
