package app.revanced.extension.soundcloud.wallpaper;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.lang.ref.WeakReference;

import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * Background drawable for toolbars controlled by SoundCloud's {@code ToolbarAlphaBehavior} (such as the track page)
 * when a wallpaper is active.
 * <p>
 * At the top of the page the behavior sets alpha to 0 so the bar is invisible; as the page scrolls and the title fades
 * in, the behavior ramps alpha to 255. Painting the exact aligned slice of the window's wallpaper (or the frosted glass
 * strip when {@link TopBarStyle#GLASS} is chosen) hides scrolled content behind the title without creating a dark bar.
 */
final class WallpaperBarDrawable extends Drawable {
    private final WeakReference<View> host;
    private final int surface;
    private final float density;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint overlay = new Paint();
    private final int[] location = new int[2];
    private int filterDim = -1;
    private int alpha;

    WallpaperBarDrawable(View host) {
        this.host = new WeakReference<>(host);
        Context context = host.getContext();
        this.surface = ArsoundTheme.palette(context, "surface") | 0xFF000000;
        this.density = context.getResources().getDisplayMetrics().density;
    }

    @Override
    public void draw(Canvas canvas) {
        if (alpha <= 0) return;
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;

        View view = host.get();
        int screenWidth = bounds.width();
        int screenHeight = bounds.height();
        int offsetX = 0;
        int offsetY = 0;
        if (view != null) {
            View root = view.getRootView();
            if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                screenWidth = root.getWidth();
                screenHeight = root.getHeight();
            }
            view.getLocationInWindow(location);
            offsetX = location[0];
            offsetY = location[1];
        }

        TopBarStyle style = TopBarStyle.current();
        if (style == TopBarStyle.SOUNDCLOUD) {
            overlay.setShader(null);
            overlay.setColor(surface);
            overlay.setAlpha(alpha);
            canvas.drawRect(bounds, overlay);
            return;
        }

        if (style == TopBarStyle.GLASS) {
            drawGlass(canvas, bounds, screenWidth, screenHeight, offsetX, offsetY);
            return;
        }

        Bitmap bitmap = WallpaperStore.bitmap();
        if (bitmap == null) {
            overlay.setShader(null);
            overlay.setColor(surface);
            overlay.setAlpha(alpha);
            canvas.drawRect(bounds, overlay);
            return;
        }

        // Draw the exact same wallpaper crop & dim as the window's WallpaperDrawable so the bar blends seamlessly
        // into the wallpaper while occluding list items scrolling underneath the title.
        canvas.save();
        canvas.clipRect(bounds);
        float scale = Math.max(screenWidth / (float) bitmap.getWidth(), screenHeight / (float) bitmap.getHeight());
        canvas.translate(-offsetX + (screenWidth - bitmap.getWidth() * scale) / 2f,
                -offsetY + (screenHeight - bitmap.getHeight() * scale) / 2f);
        canvas.scale(scale, scale);
        dimFilter(WallpaperStore.dim());
        paint.setAlpha(alpha);
        canvas.drawBitmap(bitmap, 0, 0, paint);
        canvas.restore();
    }

    private void drawGlass(Canvas canvas, Rect bounds, int screenWidth, int screenHeight, int offsetX, int offsetY) {
        canvas.save();
        canvas.clipRect(bounds);
        Bitmap strip = TopBarLook.glassStrip();
        if (strip != null) {
            BitmapShader shader = new BitmapShader(strip, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix matrix = TopBarLook.stripMatrix(strip, screenWidth, screenHeight);
            matrix.postTranslate(-offsetX, -offsetY);
            shader.setLocalMatrix(matrix);
            overlay.setShader(shader);
            overlay.setAlpha(alpha);
            canvas.drawRect(bounds, overlay);
            overlay.setShader(null);
        }
        int tint = TopBarLook.glassTint(surface);
        overlay.setColor(tint);
        overlay.setAlpha(Math.round(((tint >>> 24) * alpha) / 255f));
        canvas.drawRect(bounds, overlay);

        overlay.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom,
                new int[]{0x1AFFFFFF, 0x08FFFFFF, 0x03FFFFFF},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        overlay.setAlpha(alpha);
        canvas.drawRect(bounds, overlay);
        overlay.setShader(null);

        overlay.setColor(0x3DFFFFFF);
        overlay.setAlpha(Math.round((0x3D * alpha) / 255f));
        canvas.drawRect(bounds.left, bounds.bottom - Math.max(1f, density), bounds.right, bounds.bottom, overlay);
        canvas.restore();
    }

    private void dimFilter(int dim) {
        if (dim == filterDim) return;
        filterDim = dim;
        if (dim == 0) {
            paint.setColorFilter(null);
            return;
        }
        float part = dim / 100f;
        float keep = 1f - part;
        ColorMatrix matrix = new ColorMatrix(new float[]{
                keep, 0, 0, 0, ((surface >> 16) & 0xFF) * part,
                0, keep, 0, 0, ((surface >> 8) & 0xFF) * part,
                0, 0, keep, 0, (surface & 0xFF) * part,
                0, 0, 0, 1, 0});
        paint.setColorFilter(new ColorMatrixColorFilter(matrix));
    }

    @Override
    public void setAlpha(int alpha) {
        if (this.alpha == alpha) return;
        this.alpha = alpha;
        invalidateSelf();
    }

    @Override
    public int getAlpha() {
        return alpha;
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
