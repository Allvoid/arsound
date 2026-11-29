package app.arsound.patches.soundcloud.library

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.hooks.GuardExit
import app.arsound.patches.soundcloud.misc.hooks.insertGuard
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.revanced.patcher.definingClass
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/transfer/MusicApiAuthWebView;"

/**
 * Launches the MusicAPI OAuth flow for SoundCloud's built-in playlist transfer (Spotify, Apple Music, etc.).
 * By default it delegates to TwaLauncher (external browser), which breaks under per-app VPN and can lose the
 * soundcloud://musicapi/auth callback when the original SoundCloud app is also installed.
 */
private val BytecodePatchContext.playlistImportWebAuthMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/playlistimport/activity/PlaylistImportActivity;")
    name("E")
    returnType("V")
    parameterTypes("Ljava/lang/String;")
}

/** Opens SoundCloud's built-in MusicAPI playlist transfer auth inside an in-app WebView. */
internal val musicApiAuthPatch = bytecodePatch {
    dependsOn(settingsPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        playlistImportWebAuthMethod.insertGuard(
            "invoke-static { p0, p1 }, $EXTENSION_CLASS_DESCRIPTOR->open(Landroid/app/Activity;Ljava/lang/String;)Z",
            GuardExit.ReturnVoid,
        )
    }
}
