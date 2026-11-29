package app.revanced.extension.soundcloud.wallpaper;

import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;

import app.revanced.extension.soundcloud.shared.ClearBackground;

/**
 * Clears the opaque base layers of a screen's views, so that the wallpaper in the window shows through.
 * <p>
 * Only the structure is walked: the containers from the screen's root down, a few levels deep. The rows of lists and
 * Compose content are never entered, so cards and cells keep their colours.
 */
final class ScreenBackgrounds {
    /** SoundCloud's screens are a few containers deep before the list or the Compose host begins. */
    private static final int MAX_DEPTH = 10;

    private ScreenBackgrounds() {
    }

    /** Takes the opaque surface fill off the view and the structure below it, top bars included. */
    static void relax(View root, SurfaceColours surfaces) {
        relax(root, surfaces, 0);
    }

    private static void relax(View view, SurfaceColours surfaces, int depth) {
        ViewKind kind = ViewKind.of(view);
        Drawable background = view.getBackground();
        if (background != null && kind.isBaseLayer(background, surfaces)) {
            if (hasAlphaBehavior(view)) {
                WallpaperBarDrawable bar = new WallpaperBarDrawable(view);
                bar.setAlpha(background.getAlpha());
                view.setBackground(bar);
            } else {
                ClearBackground.on(view);
            }
        }
        if (!kind.walkedInside() || depth >= MAX_DEPTH || !(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            relax(group.getChildAt(i), surfaces, depth + 1);
        }
    }

    /**
     * Toolbars with SoundCloud's {@code ToolbarAlphaBehavior} (e.g. TrackPageFragment) already start at alpha 0 over
     * the wallpaper and fade their background in together with their title as the list scrolls. Replacing their fill
     * with {@code Color.TRANSPARENT} keeps the bar invisible even at alpha 255, so the title overlaps scrolling text.
     * {@code CoordinatorLayout.LayoutParams.getBehavior()} is obfuscated by R8, so we inspect its object fields.
     */
    private static boolean hasAlphaBehavior(View view) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null) return false;
        for (Class<?> type = params.getClass(); type != null && type != ViewGroup.LayoutParams.class; type = type.getSuperclass()) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (field.getType().isPrimitive()) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(params);
                    if (value != null && value.getClass().getName().endsWith(".ToolbarAlphaBehavior")) return true;
                } catch (Exception ignored) {
                }
            }
        }
        return false;
    }
}
