package app.arsound.patches.soundcloud.misc.theme

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.fieldReference
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private val BytecodePatchContext.waveformConstructor by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/player/progress/waveform/WaveformView;")
    name("<init>")
    parameterTypes("Landroid/content/Context;", "Landroid/util/AttributeSet;")
}

/** Read the played colours by style attribute, independent of the obfuscated Paint fields. */
val waveformColourPatch = bytecodePatch {
    dependsOn(settingsPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        waveformConstructor.apply {
            for ((attribute, hook) in listOf("progressAbove" to "above", "progressBelow" to "below")) {
                val start = indexOfFirstInstructionOrThrow {
                    opcode == Opcode.SGET && fieldReference?.name == "WaveformView_$attribute"
                }
                val read = indexOfFirstInstructionOrThrow(start) {
                    opcode == Opcode.INVOKE_STATIC &&
                        methodReference?.definingClass == "Lcom/soundcloud/android/player/progress/waveform/WaveformViewKt;"
                }
                val call = getInstruction<FiveRegisterInstruction>(read)
                check(read <= start + 2 && call.methodReference?.parameterTypes?.getOrNull(2)?.toString() == "Landroid/content/Context;")
                val result = getInstruction<OneRegisterInstruction>(read + 1)
                check(result.opcode == Opcode.MOVE_RESULT)
                val color = result.registerA
                addInstructions(
                    read + 2,
                    """
                        invoke-static { v${call.registerE}, v$color }, Lapp/revanced/extension/soundcloud/theme/WaveformColours;->$hook(Landroid/content/Context;I)I
                        move-result v$color
                    """.trimIndent(),
                )
            }
        }
    }
}
