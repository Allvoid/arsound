package app.arsound.patches.soundcloud.misc.settings

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.util.indexOfFirstInstructionReversedOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode

/** {@code StreamingQualitySettingsFragment.v0(LiveAndDie)} — attaches the presenter and populates the picker. */
private val BytecodePatchContext.streamingQualityAttachMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/settings/stream/quality/StreamingQualitySettingsFragment;")
    parameterTypes("Lcom/soundcloud/android/uniflow/LiveAndDie;")
    returnType("V")
}

/**
 * Adds a "?" help badge to the Streaming Quality screen when SoundCloud Go+ high-quality audio is not
 * enabled for the account, explaining why the "High quality" option cannot be selected.
 */
val streamingQualityHelpPatch = bytecodePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        streamingQualityAttachMethod.apply {
            val ret = indexOfFirstInstructionReversedOrThrow(Opcode.RETURN_VOID)
            addInstruction(
                ret,
                "invoke-static { p0, p1 }, Lapp/revanced/extension/soundcloud/settings/StreamingQualityHelp;->attach(Ljava/lang/Object;Ljava/lang/Object;)V",
            )
        }
    }
}
