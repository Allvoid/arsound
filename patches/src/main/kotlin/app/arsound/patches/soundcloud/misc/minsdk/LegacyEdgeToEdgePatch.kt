package app.arsound.patches.soundcloud.misc.minsdk

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType

/** {@code WindowCompat.setDecorFitsSystemWindows(Window, boolean)}. */
private val BytecodePatchContext.setDecorFitsSystemWindowsMethod by gettingFirstMethodDeclaratively {
    definingClass("Landroidx/core/view/WindowCompat;")
    parameterTypes("Landroid/view/Window;", "Z")
    returnType("V")
}

/**
 * Prevents SoundCloud from forcing legacy edge-to-edge flags ({@code 0x700}) on Activity windows on Android 8–10
 * (API &lt; 30), where its bottom navigation bar and full-screen player otherwise overlap the system status and
 * navigation bars. No-op on Android 11+.
 */
val legacyEdgeToEdgePatch = bytecodePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        setDecorFitsSystemWindowsMethod.addInstructions(
            0,
            """
                invoke-static { p0, p1 }, Lapp/revanced/extension/soundcloud/shared/LegacyEdgeToEdge;->shouldSkip(Landroid/view/Window;Z)Z
                move-result v0
                if-eqz v0, :arsound_keep_decor_fits
                return-void
                :arsound_keep_decor_fits
                nop
            """,
        )
    }
}
