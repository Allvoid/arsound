package app.arsound.patches.soundcloud.misc.playservices

import app.arsound.util.findInstructionIndicesReversed
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.removeInstruction
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

/** Checks Google Play services when the main screen starts; logs "This device is not supported." without them. */
private val BytecodePatchContext.playServicesCheckMethod by gettingFirstMethodDeclaratively("This device is not supported.") {
    name("invoke")
}

/**
 * No Google Play services dialog: Without Google Play services (Huawei phones with HarmonyOS, other phones without
 * Google) SoundCloud showed "Device not compatible" on every start of the main screen, though everything works
 * without them. The check stays, the dialog is not shown. Part of the "Arsound" patch, not shown on its own.
 */
val playServicesDialogPatch = bytecodePatch {
    apply {
        playServicesCheckMethod.apply {
            val calls = findInstructionIndicesReversed {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    (this as ReferenceInstruction).reference.toString()
                        .endsWith("GoogleApiAvailability;->showErrorDialogFragment(Landroid/app/Activity;II)Z")
            }
            check(calls.isNotEmpty()) { "No Google Play services dialog found" }
            // Last first: indices stay. A call whose result is used cannot simply go: the move-result left
            // behind would not verify (a new version of the app could use it).
            for (index in calls) {
                if (index + 1 < implementation!!.instructions.size &&
                    getInstruction(index + 1).opcode.name.startsWith("MOVE_RESULT")) {
                    throw PatchException("The result of the Play services dialog call is used: not removing it")
                }
                removeInstruction(index)
            }
        }
    }
}
