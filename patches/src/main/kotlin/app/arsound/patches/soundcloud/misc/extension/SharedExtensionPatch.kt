package app.arsound.patches.soundcloud.misc.extension

import app.arsound.patches.shared.misc.extension.sharedExtensionPatch
import app.arsound.patches.soundcloud.misc.applicationOnCreateMethod
import app.arsound.patches.soundcloud.misc.hooks.GuardExit
import app.arsound.patches.soundcloud.misc.hooks.insertGuard
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructionsWithLabels
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.extensions.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode

private const val APP = "Lcom/soundcloud/android/SoundCloudApplication;"
private const val RECOVERY = "Lapp/revanced/extension/soundcloud/debug/RecoveryStartup;"
private val BytecodePatchContext.attachMethod by gettingFirstMethodDeclaratively {
    definingClass(APP)
    name("attachBaseContext")
    parameterTypes("Landroid/content/Context;")
}

private val BytecodePatchContext.trimMethod by gettingFirstMethodDeclaratively {
    definingClass(APP)
    name("onTrimMemory")
    parameterTypes("I")
}

val sharedExtensionPatch = bytecodePatch {
    dependsOn(sharedExtensionPatch("arsound"))

    apply {
        attachMethod.apply {
            val next = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_SUPER && methodReference?.name == "attachBaseContext"
            } + 1
            // No locals here. SoundCloud overwrites p1 immediately after attaching the base context.
            check(getInstruction(next).opcode == Opcode.CONST_STRING)
            addInstructionsWithLabels(
                next,
                """
                    invoke-static { p0 }, $RECOVERY->attach(Landroid/content/Context;)Z
                    move-result p1
                    if-eqz p1, :normal
                    return-void
                """,
                ExternalLabel("normal", getInstruction(next)),
            )
        }
        trimMethod.insertGuard("invoke-static {}, $RECOVERY->isDiagnostics()Z", GuardExit.ReturnVoid)
    }

    afterDependents {
        applicationOnCreateMethod.apply {
            addInstruction(0, "invoke-static { p0 }, Lapp/revanced/extension/shared/Utils;->setContext(Landroid/content/Context;)V")
            // Before all extension hooks and SoundCloud's own onCreate in the diagnostic process.
            insertGuard("invoke-static {}, $RECOVERY->isDiagnostics()Z", GuardExit.ReturnVoid)
        }
    }
}
