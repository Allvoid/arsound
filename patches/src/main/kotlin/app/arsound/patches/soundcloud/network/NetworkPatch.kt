package app.arsound.patches.soundcloud.network

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.hooks.wrapEveryReturn
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/network/NetworkPatch;"

/**
 * Every OkHttpClient of the app (including copies made with newBuilder()) is constructed here
 * from its Builder, even when Builder.build() is inlined by R8.
 */
private val BytecodePatchContext.okHttpBuildMethod by gettingFirstMethodDeclaratively {
    name("<init>")
    definingClass("Lokhttp3/OkHttpClient;")
    parameterTypes("Lokhttp3/OkHttpClient\$Builder;")
}

/** SoundCloud's own "is the network connected" check, used for offline mode, sync and retries. */
private val BytecodePatchContext.networkConnectedMethod by gettingFirstMethodDeclaratively {
    name("d")
    definingClass("Lcom/soundcloud/android/utilities/android/network/NetworkConnectionHelper;")
    returnType("Z")
}

/** Opens DataDome's check screen from the SDK: {@code co.datadome.sdk.l.run()}. */
private val BytecodePatchContext.dataDomeChallengeStartMethod by gettingFirstMethodDeclaratively("captcha_url", "co.datadome.sdk.CAPTCHA_RESULT") {
    name("run")
    definingClass("Lco/datadome/sdk/l;")
}

/** Network: Adds network options to the app HTTP clients, including a developer option that simulates a slow connection. Part of the "Arsound" patch, not shown on its own. */
val networkPatch = bytecodePatch {
    dependsOn(settingsPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        // Ask before the bot protection check screen opens over the app.
        dataDomeChallengeStartMethod.apply {
            val startIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.name == "startActivity"
            }
            val call = getInstruction<FiveRegisterInstruction>(startIndex)
            replaceInstruction(
                startIndex,
                "invoke-static { v${call.registerC}, v${call.registerD} }, " +
                    "Lapp/revanced/extension/soundcloud/network/DataDomePrompt;->start(Landroid/content/Context;Landroid/content/Intent;)V",
            )
        }

        okHttpBuildMethod.addInstructions(
            0,
            "invoke-static { p1 }, $EXTENSION_CLASS_DESCRIPTOR->onBuild(Ljava/lang/Object;)V",
        )

        // Every "return pN" of the method passes the result through the region guard first.
        networkConnectedMethod.wrapEveryReturn(
            Opcode.RETURN,
            "Lapp/revanced/extension/soundcloud/network/RegionGuard;->isConnected(Z)Z",
        )
    }
}
