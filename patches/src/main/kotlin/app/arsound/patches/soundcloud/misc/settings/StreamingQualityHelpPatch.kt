package app.arsound.patches.soundcloud.misc.settings

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode

/** {@code StreamingQualitySettingsFragment.w0(LiveAndDie)} — attaches the presenter and populates the picker. */
private val BytecodePatchContext.streamingQualityAttachMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/settings/stream/quality/StreamingQualitySettingsFragment;")
    name("w0")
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
            val pickerRender = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.let {
                    it.definingClass == "Lcom/soundcloud/android/settings/ui/SettingsListPicker;" && it.name == "w0"
                } == true
            }
            // Here p0 is still the fragment and p1 has been cast to the presenter.
            addInstruction(
                pickerRender + 1,
                "invoke-static { p0, p1 }, Lapp/revanced/extension/soundcloud/settings/StreamingQualityHelp;->attach(Ljava/lang/Object;Ljava/lang/Object;)V",
            )
        }
    }
}
