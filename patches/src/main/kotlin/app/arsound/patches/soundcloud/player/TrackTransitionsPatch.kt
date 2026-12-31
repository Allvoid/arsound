package app.arsound.patches.soundcloud.player

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.hooks.GuardExit
import app.arsound.patches.soundcloud.misc.hooks.insertGuard
import app.arsound.patches.soundcloud.misc.hooks.requireResolved
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.fieldReference
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction

private const val EXTENSION_CLASS_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/player/PlaybackEvents;"
private const val FOREGROUND_GUARD_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/player/MediaForegroundGuard;"

private const val PROGRESS_EVENT = "Lcom/soundcloud/android/playback/core/event/ProgressChangeEvent;"
private const val MEDIA_NOTIFICATION_MANAGER = "Lcom/soundcloud/android/playback/players/MediaNotificationManager;"
private const val MEDIA_SERVICE = "Lcom/soundcloud/android/playback/players/MediaService;"
private const val MEDIA_CONTROLLER = "Landroid/support/v4/media/session/MediaControllerCompat;"
private const val ANDROID_SERVICE = "Landroid/app/Service;"

/** Hands the player's position report on to the session: about twice a second while a track plays. */
private val BytecodePatchContext.progressChangedMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/playback/players/playback/local/LocalPlayback;")
    returnType("V")
    parameterTypes(PROGRESS_EVENT)
}

/** Sets the volume of the player; the extension calls it by name for the fades. */
private val BytecodePatchContext.playerSetVolumeMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/exoplayer/BaseExoPlayer;")
    name("setVolume")
    returnType("V")
    parameterTypes("F")
}

/** Reads the player's actual volume; the extension checks it to recover from a silent player (ticket #167). */
private val BytecodePatchContext.playerGetVolumeMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/exoplayer/BaseExoPlayer;")
    name("getVolume")
    returnType("F")
    parameterTypes()
}

/** Decides whether playback state changes call startNotification (startForeground) or updateNotification (notify). */
private val BytecodePatchContext.notificationStateChangedMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/playback/players/MediaNotificationManager\$mediaControllerCallback\$1;")
    returnType("V")
    parameterTypes("Landroid/support/v4/media/session/PlaybackStateCompat;")
}

/** Called when MediaMetadataCompat updates; promotes to foreground if startNotification was deferred while null. */
private val BytecodePatchContext.notificationMetadataChangedMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/playback/players/MediaNotificationManager\$mediaControllerCallback\$1;")
    returnType("V")
    parameterTypes("Landroid/support/v4/media/MediaMetadataCompat;")
}

private val BytecodePatchContext.startNotificationMethod by gettingFirstMethodDeclaratively {
    definingClass(MEDIA_NOTIFICATION_MANAGER)
    name("b")
    returnType("V")
    parameterTypes()
}

private val BytecodePatchContext.updateNotificationMethod by gettingFirstMethodDeclaratively {
    definingClass(MEDIA_NOTIFICATION_MANAGER)
    name("d")
    returnType("V")
    parameterTypes()
}

/** Looked up so a rename of MediaControllerCompat.getMetadata() fails the patch instead of runtime reflection. */
private val BytecodePatchContext.controllerGetMetadataMethod by gettingFirstMethodDeclaratively {
    definingClass(MEDIA_CONTROLLER)
    name("b")
    returnType("Landroid/support/v4/media/MediaMetadataCompat;")
    parameterTypes()
}

private val BytecodePatchContext.notificationControllerSetupMethod by gettingFirstMethodDeclaratively {
    definingClass(MEDIA_NOTIFICATION_MANAGER)
    name("e")
    returnType("V")
    parameterTypes()
}

private val BytecodePatchContext.pinMediaServiceMethod by gettingFirstMethodDeclaratively {
    definingClass(MEDIA_SERVICE)
    name("r")
    returnType("V")
    parameterTypes("I", "Landroid/app/Notification;")
}

private val BytecodePatchContext.unpinMediaServiceMethod by gettingFirstMethodDeclaratively {
    definingClass(MEDIA_SERVICE)
    name("u")
    returnType("V")
    parameterTypes("Z")
}

/** Fires when ExoPlayer's playback state changes (e.g. STATE_BUFFERING -> STATE_READY). */
private val BytecodePatchContext.exoPlayerStateChangedMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/exoplayer/BaseExoPlayer\$exoPlayerEventListener\$1;")
    name("onPlayerStateChanged")
    returnType("V")
    parameterTypes("Z", "I")
}

/**
 * Track transitions: the end of a track fades out and the next one fades in (off by default), and the next streamed
 * track of the queue is loaded whole while the current one plays. Part of the "Arsound" patch, not shown on its own.
 */
val trackTransitionsPatch = bytecodePatch {
    dependsOn(settingsPatch, playModePatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        // Looked up only so that a renamed method fails the patch, not the fades or metadata guard in the app.
        requireResolved(playerSetVolumeMethod, playerGetVolumeMethod, controllerGetMetadataMethod)

        // Prevent MissingMetadataDescriptionException when playback starts before MediaMetadataCompat is populated.
        listOf(startNotificationMethod, updateNotificationMethod).forEach { method ->
            method.insertGuard(
                "invoke-static { p0 }, $FOREGROUND_GUARD_DESCRIPTOR->shouldSkipNotificationWithoutMetadata(Ljava/lang/Object;)Z",
                GuardExit.ReturnVoid,
            )
        }

        // When metadata arrives while already PLAYING/BUFFERING, promote via startNotification() if not yet foreground.
        notificationMetadataChangedMethod.apply {
            val stateReadIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET &&
                    fieldReference?.definingClass == "Landroid/support/v4/media/session/PlaybackStateCompat;" &&
                    fieldReference?.type == "I"
            }
            val stateReg = getInstruction<TwoRegisterInstruction>(stateReadIndex).registerA
            val updateCallIndex = indexOfFirstInstructionOrThrow(stateReadIndex + 1) {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    methodReference?.definingClass == MEDIA_NOTIFICATION_MANAGER &&
                    methodReference?.name == "d" &&
                    methodReference?.parameterTypes?.isEmpty() == true
            }
            val mgrReg = getInstruction<FiveRegisterInstruction>(updateCallIndex).registerC
            if (mgrReg > 15 || stateReg > 15) {
                throw PatchException("MediaNotificationManager onMetadataChanged registers exceed 4-bit range")
            }
            replaceInstruction(
                updateCallIndex,
                "invoke-static { v$mgrReg, v$stateReg }, $FOREGROUND_GUARD_DESCRIPTOR->onMetadataReadyForNotification(Ljava/lang/Object;I)V",
            )
        }

        // /range: p0 and p1 may lie above v15 in a method with many registers, and the plain form takes only 4-bit registers.
        playerPlayMethod.addInstruction(0, "invoke-static/range { p0 .. p1 }, $EXTENSION_CLASS_DESCRIPTOR->onPlay(Ljava/lang/Object;Ljava/lang/Object;)V")
        exoPlayerStateChangedMethod.addInstruction(
            0,
            "invoke-static/range { p1 .. p2 }, $EXTENSION_CLASS_DESCRIPTOR->onPlayerStateChanged(ZI)V",
        )
        // Register early so a play request can promote the service before media preparation and before Home/lock.
        notificationControllerSetupMethod.apply {
            val serviceReadIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET_OBJECT && fieldReference?.type == MEDIA_SERVICE
            }
            val serviceRegister = getInstruction<TwoRegisterInstruction>(serviceReadIndex).registerA
            val registerCallbackIndex = indexOfFirstInstructionOrThrow(serviceReadIndex + 1) {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.definingClass == MEDIA_CONTROLLER &&
                    methodReference?.name == "f"
            }
            if (serviceRegister > 15) {
                throw PatchException("MediaController callback: the service register v$serviceRegister exceeds the 4-bit range")
            }
            addInstruction(registerCallbackIndex + 1,
                "invoke-static { p0, v$serviceRegister }, $FOREGROUND_GUARD_DESCRIPTOR->onNotificationControllerReady(Ljava/lang/Object;$ANDROID_SERVICE)V")
        }
        pinMediaServiceMethod.apply {
            val promotedIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.definingClass == ANDROID_SERVICE &&
                    methodReference?.name == "startForeground" && methodReference?.parameterTypes?.size == 3
            }
            addInstruction(promotedIndex + 1,
                "invoke-static/range { p0 .. p0 }, $FOREGROUND_GUARD_DESCRIPTOR->onPromoted($ANDROID_SERVICE)V")
        }
        unpinMediaServiceMethod.addInstruction(0,
            "invoke-static/range { p0 .. p0 }, $FOREGROUND_GUARD_DESCRIPTOR->onDemoted($ANDROID_SERVICE)V")

        // Recheck the platform state when SoundCloud would otherwise only update the notification.
        notificationStateChangedMethod.apply {
            val flagReadIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET_BOOLEAN && fieldReference?.definingClass == MEDIA_SERVICE
            }
            val flagRead = getInstruction<TwoRegisterInstruction>(flagReadIndex)
            if (flagRead.fieldReference?.name != "N0") {
                throw PatchException("MediaService in-foreground field renamed from N0 to ${flagRead.fieldReference?.name}")
            }
            val startCallIndex = indexOfFirstInstructionOrThrow(flagReadIndex + 1) {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    methodReference?.definingClass == MEDIA_NOTIFICATION_MANAGER &&
                    methodReference?.name == "b" &&
                    methodReference?.parameterTypes?.isEmpty() == true
            }
            val mgrReg = getInstruction<FiveRegisterInstruction>(startCallIndex).registerC
            val serviceReg = flagRead.registerB
            val flagReg = flagRead.registerA
            if (mgrReg > 15 || serviceReg > 15 || flagReg > 15) {
                throw PatchException("MediaNotificationManager foreground guard registers exceed 4-bit range")
            }
            addInstructions(
                flagReadIndex + 1,
                """
                    invoke-static { v$mgrReg, v$serviceReg, v$flagReg }, $FOREGROUND_GUARD_DESCRIPTOR->isActuallyInForeground(Ljava/lang/Object;Landroid/app/Service;Z)Z
                    move-result v$flagReg
                """,
            )
        }
        // b is the position and c the length, in milliseconds: SoundCloud's own fade of previews reads them so.
        // The method has >= 14 locals (17 in 2026.12), still unset at its start; p1 can exceed v15 so copy it first.
        progressChangedMethod.addInstructions(
            0,
            """
                move-object/from16 v4, p1
                iget-wide v0, v4, $PROGRESS_EVENT->b:J
                iget-wide v2, v4, $PROGRESS_EVENT->c:J
                invoke-static/range { v0 .. v3 }, $EXTENSION_CLASS_DESCRIPTOR->onProgress(JJ)V
            """,
        )
    }
}
