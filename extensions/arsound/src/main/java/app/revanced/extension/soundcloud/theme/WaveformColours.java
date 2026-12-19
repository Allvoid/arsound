package app.revanced.extension.soundcloud.theme;

import android.content.Context;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.shared.Colors;

/** Overrides only the played waveform colours when a custom theme is active. */
@SuppressWarnings("unused")
public final class WaveformColours {
    private WaveformColours() {
    }

    public static int above(Context context, int original) {
        return themed(context, original, false);
    }

    public static int below(Context context, int original) {
        return themed(context, original, true);
    }

    private static int themed(Context context, int original, boolean below) {
        try {
            int[] colours = ArsoundTheme.darkColors(context);
            if (colours == null) return original;
            return below ? Colors.blend(colours[1], 0xFFFFFFFF, 0.55f) : colours[1];
        } catch (Throwable ex) {
            Logger.printException(() -> "Could not recolour the waveform", ex);
            return original;
        }
    }
}
