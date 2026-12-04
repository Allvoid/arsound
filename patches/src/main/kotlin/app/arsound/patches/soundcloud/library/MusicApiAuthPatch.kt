package app.arsound.patches.soundcloud.library

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.extensions.ExternalLabel
import app.revanced.patcher.extensions.addInstructionsWithLabels
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/transfer/MusicApiAuthWebView;"

private const val MUSICAPI_RETURN_SUFFIX = "/auth?returnUrl=soundcloud://musicapi/auth"

/**
 * Launches the MusicAPI OAuth flow for SoundCloud's built-in playlist transfer (Spotify, Apple Music, etc.).
 * By default it delegates to TwaLauncher (external browser), which breaks under per-app VPN and can lose the
 * soundcloud://musicapi/auth callback when the original SoundCloud app is also installed.
 *
 * Found by the MusicAPI auth return URL suffix so it survives R8 inlining into a synthetic runnable.
 */
private val BytecodePatchContext.playlistImportWebAuthMethod by gettingFirstMethodDeclaratively(MUSICAPI_RETURN_SUFFIX) {
    // Any method (PlaylistImportActivity or inlined synthetic Runnable) that builds the MusicAPI auth URL and launches TwaLauncher.
}

/** Opens SoundCloud's built-in MusicAPI playlist transfer auth inside an in-app WebView. */
internal val musicApiAuthPatch = bytecodePatch {
    dependsOn(settingsPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        playlistImportWebAuthMethod.apply {
            val suffixIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.CONST_STRING &&
                    (this as ReferenceInstruction).reference.toString() == MUSICAPI_RETURN_SUFFIX
            }
            val parseIndex = indexOfFirstInstructionOrThrow(suffixIndex) {
                opcode == Opcode.INVOKE_STATIC && methodReference?.let {
                    it.definingClass == "Landroid/net/Uri;" && it.name == "parse"
                } == true
            }
            val twaInitIndex = indexOfFirstInstructionOrThrow(parseIndex) {
                opcode == Opcode.INVOKE_DIRECT && methodReference?.let {
                    it.definingClass == "Lcom/google/androidbrowserhelper/trusted/TwaLauncher;" && it.name == "<init>"
                } == true
            }
            val urlReg = getInstruction<FiveRegisterInstruction>(parseIndex).registerC
            val activityReg = getInstruction<FiveRegisterInstruction>(twaInitIndex).registerD
            // The StringBuilder register just produced urlReg via toString() and is dead at parseIndex.
            val scratchIndex = indexOfFirstInstructionOrThrow(suffixIndex) {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.let {
                    it.definingClass == "Ljava/lang/StringBuilder;" && it.name == "toString"
                } == true
            }
            val scratchReg = getInstruction<FiveRegisterInstruction>(scratchIndex).registerC
            addInstructionsWithLabels(
                parseIndex,
                """
                    invoke-static { v$activityReg, v$urlReg }, $EXTENSION_CLASS_DESCRIPTOR->open(Landroid/app/Activity;Ljava/lang/String;)Z
                    move-result v$scratchReg
                    if-eqz v$scratchReg, :twa
                    return-void
                """,
                ExternalLabel("twa", getInstruction(parseIndex)),
            )
        }
    }
}
