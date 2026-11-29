package app.arsound.patches.soundcloud.power

import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.returnType
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.instructions
import app.revanced.patcher.method
import app.revanced.patcher.name
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.patches.soundcloud.player.playerPlayMethod
import app.arsound.util.indexOfFirstInstructionOrThrow
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/power/PowerSavingPatch;"

/** Starts the 30 second unread messages polling of the title bar. */
private val BytecodePatchContext.inboxPollingMethod by gettingFirstMethodDeclaratively {
    name("onStateChanged")
    definingClass("Lcom/soundcloud/android/messages/inbox/titlebar/TitleBarInboxController\$attach\$1;")
}

/**
 * FCM token registration: always fails with FIS_AUTH_ERROR on a renamed/re-signed package,
 * waking GMS IPC and the network radio repeatedly during playback.
 */
private val BytecodePatchContext.fcmRegisterTokenMethod by gettingFirstMethodDeclaratively {
    name("registerToken")
    definingClass("Lcom/soundcloud/android/fcm/DefaultFcmRegistrationController;")
    parameterTypes("Lkotlin/coroutines/Continuation;")
    returnType("Ljava/lang/Object;")
}

private val BytecodePatchContext.fcmRegisterTokenIfNeededMethod by gettingFirstMethodDeclaratively {
    name("registerTokenIfNeeded")
    definingClass("Lcom/soundcloud/android/fcm/DefaultFcmRegistrationController;")
    parameterTypes("Lkotlin/coroutines/Continuation;")
    returnType("Ljava/lang/Object;")
}

/**
 * AppsFlyer SDK startup: always fails with HTTP 404 on a renamed package and retries in the background.
 */
private val BytecodePatchContext.appsFlyerStartMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/analytics/appsflyer/CatchingAppsFlyerLibWrapper;")
    parameterTypes(
        "Landroid/content/Context;",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/coroutines/jvm/internal/ContinuationImpl;",
    )
    returnType("Ljava/lang/Object;")
}

/**
 * Updates the wake and Wi-Fi locks from the playback state: {@code ExoPlayerImpl.R()}. The only method
 * without parameters that calls the Wi-Fi lock; its obfuscated name changes between versions.
 */
private val BytecodePatchContext.updateWakeAndWifiLockMethod by gettingFirstMethodDeclaratively {
    definingClass("Landroidx/media3/exoplayer/ExoPlayerImpl;")
    returnType("V")
    parameterTypes()
    instructions(
        method { definingClass == "Landroidx/media3/common/util/WifiLockManager;" },
    )
}

/** Power saving: Adds an option to reduce background network polling. Part of the "Arsound" patch, not shown on its own. */
val powerSavingPatch = bytecodePatch {
    dependsOn(settingsPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        playerPlayMethod.addInstruction(
            0,
            "invoke-static { p0, p1 }, Lapp/revanced/extension/soundcloud/power/PowerSavingPatch;->onPlaybackItem(Ljava/lang/Object;Ljava/lang/Object;)V",
        )
        updateWakeAndWifiLockMethod.apply {
            // The Wi-Fi lock call that takes the "playing" flag, not the constant "off".
            val wifiLockIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.definingClass == "Landroidx/media3/common/util/WifiLockManager;"
            }
            val register = getInstruction<FiveRegisterInstruction>(wifiLockIndex).registerD
            addInstructions(
                wifiLockIndex,
                """
                    invoke-static { v$register }, Lapp/revanced/extension/soundcloud/power/PowerSavingPatch;->keepWifiAwake(Z)Z
                    move-result v$register
                """,
            )
        }

        inboxPollingMethod.apply {
            // const-wide/16 v0, 0x1e; move-wide v2, v0 -- the same value is the initial delay and the period.
            val periodIndex = indexOfFirstInstructionOrThrow(Opcode.CONST_WIDE_16)
            val register = getInstruction<OneRegisterInstruction>(periodIndex).registerA
            addInstructions(
                periodIndex + 1,
                """
                    invoke-static { v$register, v${register + 1} }, $EXTENSION_CLASS_DESCRIPTOR->inboxPollSeconds(J)J
                    move-result-wide v$register
                """,
            )
        }

        // Skip futile FCM registration & AppsFlyer startup on re-signed/renamed packages.
        fcmRegisterTokenMethod.addInstructions(
            0,
            """
                const/4 p0, 0x0
                return-object p0
            """,
        )
        fcmRegisterTokenIfNeededMethod.addInstructions(
            0,
            """
                const/4 p0, 0x0
                return-object p0
            """,
        )
        appsFlyerStartMethod.addInstructions(
            0,
            """
                sget-object p0, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;
                return-object p0
            """,
        )
    }
}
