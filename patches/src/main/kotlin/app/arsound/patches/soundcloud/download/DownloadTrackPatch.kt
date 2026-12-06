package app.arsound.patches.soundcloud.download

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.fieldReference
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.definingClass
import app.revanced.patcher.patch.resourcePatch
import app.arsound.util.getNode
import app.arsound.patches.soundcloud.misc.manifest.addApplicationComponent
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.arsound.util.indexOfFirstInstructionReversedOrThrow
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/download/DownloadTrackPatch;"

private val downloadPermissionPatch = resourcePatch {
    apply {
        document("AndroidManifest.xml").use { document ->
            for (permission in listOf("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "WAKE_LOCK")) {
                document.getNode("manifest").appendChild(
                    document.createElement("uses-permission").apply {
                        setAttribute("android:name", "android.permission.$permission")
                    },
                )
            }
            document.addApplicationComponent(
                "service",
                "android:name" to "app.revanced.extension.soundcloud.download.OwnDownloadService",
                "android:exported" to "false",
                "android:foregroundServiceType" to "dataSync",
            )
            // Allows downloads without a system notification.
            document.getNode("manifest").appendChild(
                document.createElement("uses-permission").apply {
                    setAttribute("android:name", "android.permission.DOWNLOAD_WITHOUT_NOTIFICATION")
                },
            )
            // Reads tracks downloaded before a reinstall, which no longer belong to the app.
            document.getNode("manifest").appendChild(
                document.createElement("uses-permission").apply {
                    setAttribute("android:name", "android.permission.READ_MEDIA_AUDIO")
                },
            )
            document.getNode("manifest").appendChild(
                document.createElement("uses-permission").apply {
                    setAttribute("android:name", "android.permission.READ_EXTERNAL_STORAGE")
                    setAttribute("android:maxSdkVersion", "32")
                },
            )
            // Before Android 10 a file is written into Music by its path, which needs this permission. Newer
            // systems write through the media store and ask for nothing.
            document.getNode("manifest").appendChild(
                document.createElement("uses-permission").apply {
                    setAttribute("android:name", "android.permission.WRITE_EXTERNAL_STORAGE")
                    setAttribute("android:maxSdkVersion", "28")
                },
            )
            // The screenless activity that opens Android's own question before the files of an earlier install are removed.
            document.addApplicationComponent(
                "activity",
                "android:name" to "app.revanced.extension.soundcloud.download.DeleteConsentActivity",
                "android:exported" to "false",
                "android:theme" to "@android:style/Theme.Translucent.NoTitleBar",
                "android:excludeFromRecents" to "true",
            )
        }
    }
}

private const val PLAYLIST_EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/download/DownloadPlaylistPatch;"

/** Download tracks: Adds a "Download file" button to the track menu and a download check to the playlist menu, for tracks whose artist enabled free downloads. Part of the "Arsound" patch, not shown on its own. */
/** The step of the Downloads screen that keeps only downloaded tracks and playlists. */
private val BytecodePatchContext.downloadsFilterMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/features/library/downloads/DownloadsDataSource${'$'}loadTracksAndPlaylists${'$'}2;")
}

/**
 * The same step on the new Downloads screen (a Compose one, behind an experiment): joins the lists of what is kept
 * offline and keeps those whose offline state is not "not offline" / "unavailable".
 */
private val BytecodePatchContext.downloadsV2FilterMethod by gettingFirstMethodDeclaratively {
    name("invokeSuspend")
    definingClass("Lcom/soundcloud/android/features/library/downloadsv2/DownloadsV2DataSource${'$'}loadContent${'$'}offlineCollectablesFlow${'$'}1;")
}

/** Holds the offline states the Downloads screen listens to. */
private val BytecodePatchContext.offlinePropertiesProviderConstructorMethod by gettingFirstMethodDeclaratively {
    name("<init>")
    definingClass("Lcom/soundcloud/android/offline/DefaultOfflinePropertiesProvider;")
}

val downloadTrackPatch = bytecodePatch {
    dependsOn(settingsPatch, downloadPermissionPatch, downloadsSearchPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        // Legacy Downloads screen (removed in SoundCloud 2026.12 in favour of DownloadsV2).
        if (classDefs.any { it.type == "Lcom/soundcloud/android/features/library/downloads/DownloadsDataSource\$loadTracksAndPlaylists\$2;" }) {
            downloadsFilterMethod.apply {
                val stateIndex = indexOfFirstInstructionOrThrow {
                    opcode == Opcode.INVOKE_VIRTUAL &&
                        (this as com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction)
                            .reference.toString().endsWith("->toOfflineState(Lcom/soundcloud/android/foundation/domain/Urn;)Lcom/soundcloud/android/foundation/domain/offline/OfflineState;")
                }
                val urnRegister = getInstruction<com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction>(stateIndex).registerD
                val stateRegister = getInstruction<OneRegisterInstruction>(stateIndex + 1).registerA
                addInstructions(
                    stateIndex + 2,
                    """
                        invoke-static { v$stateRegister }, Lapp/revanced/extension/soundcloud/download/DownloadsScreen;->stateOnScreen(Ljava/lang/Object;)Ljava/lang/Object;
                        move-result-object v$stateRegister
                        check-cast v$stateRegister, Lcom/soundcloud/android/foundation/domain/offline/OfflineState;
                    """,
                )
                // The urn register receives the state, so the urn is kept before the call.
                addInstruction(stateIndex, "invoke-static { v$urnRegister }, Lapp/revanced/extension/soundcloud/download/DownloadsScreen;->beforeState(Ljava/lang/Object;)V")
                addInstruction(0, "invoke-static { p1 }, Lapp/revanced/extension/soundcloud/download/DownloadsScreen;->addArsoundTracks(Ljava/lang/Object;)V")
            }
        }
        // The new Downloads screen: the same, tracks and playlists downloaded by Arsound join its lists and count as downloaded.
        downloadsV2FilterMethod.apply {
            val stateIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    (this as com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction)
                        .reference.toString().endsWith("->toOfflineState(Lcom/soundcloud/android/foundation/domain/Urn;)Lcom/soundcloud/android/foundation/domain/offline/OfflineState;")
            }
            val urnRegister = getInstruction<com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction>(stateIndex).registerD
            val stateRegister = getInstruction<OneRegisterInstruction>(stateIndex + 1).registerA
            addInstructions(
                stateIndex + 2,
                """
                    invoke-static { v$stateRegister }, Lapp/revanced/extension/soundcloud/download/DownloadsScreen;->stateOnScreen(Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v$stateRegister
                    check-cast v$stateRegister, Lcom/soundcloud/android/foundation/domain/offline/OfflineState;
                """,
            )
            addInstruction(stateIndex, "invoke-static { v$urnRegister }, Lapp/revanced/extension/soundcloud/download/DownloadsScreen;->beforeState(Ljava/lang/Object;)V")
            // The first list (v0 holds it after the checks of the arguments) gets the Arsound tracks and playlists.
            val startIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC && methodReference?.let {
                    it.definingClass == "Lkotlin/ResultKt;" &&
                        it.returnType == "V" &&
                        it.parameterTypes.map(CharSequence::toString) == listOf("Ljava/lang/Object;")
                } == true
            }
            addInstructions(
                startIndex + 1,
                """
                    invoke-static { v0 }, Lapp/revanced/extension/soundcloud/download/DownloadsScreen;->withArsoundTracks(Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v0
                    check-cast v0, Ljava/util/List;
                """,
            )
        }
        // Kept so the Downloads screen can be told to filter its list again after Arsound downloads change.
        offlinePropertiesProviderConstructorMethod.apply {
            addInstruction(
                indexOfFirstInstructionReversedOrThrow(Opcode.RETURN_VOID),
                "invoke-static { p0 }, Lapp/revanced/extension/soundcloud/download/DownloadsScreen;->setOfflinePropertiesProvider(Ljava/lang/Object;)V",
            )
        }
        // Keep the OAuth helper to authorize the download request.
        oAuthConstructorMethod.apply {
            val returnIndex = indexOfFirstInstructionReversedOrThrow(Opcode.RETURN_VOID)
            addInstruction(returnIndex, "invoke-static { p0 }, $EXTENSION_CLASS_DESCRIPTOR->setOAuth(Ljava/lang/Object;)V")
        }

        trackMenuDataConsumerMethod.apply {
            val dialogIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET_OBJECT && fieldReference?.type == "Landroid/app/Dialog;"
            }
            val dialogRegister = getInstruction<TwoRegisterInstruction>(dialogIndex).registerA

            val parseTrackIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.name == "parseTrack"
            }
            val trackUrnRegister = getInstruction<OneRegisterInstruction>(parseTrackIndex + 1).registerA

            addInstruction(
                parseTrackIndex + 2,
                "invoke-static { v$dialogRegister, v$trackUrnRegister }, " +
                    "$EXTENSION_CLASS_DESCRIPTOR->onTrackMenu(Landroid/app/Dialog;Ljava/lang/Object;)V",
            )
            // The sleep timer row, only in the menu of the full screen player. The consumer (it holds the menu
            // fragment) is passed at the start: its register is reused for other values further on.
            addInstruction(
                parseTrackIndex + 2,
                "invoke-static { v$dialogRegister }, " +
                    "Lapp/revanced/extension/soundcloud/player/SleepTimer;->onTrackMenu(Landroid/app/Dialog;)V",
            )
            addInstruction(
                0,
                "invoke-static { p0 }, " +
                    "Lapp/revanced/extension/soundcloud/player/SleepTimer;->setMenuConsumer(Ljava/lang/Object;)V",
            )
        }

        playlistMenuDataConsumerMethod.apply {
            val dialogIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET_OBJECT && fieldReference?.type == "Landroid/app/Dialog;"
            }
            val dialogRegister = getInstruction<TwoRegisterInstruction>(dialogIndex).registerA
            // When the method has >15 locals, p1 is copied into a low register via move-object/from16 at the start.
            val p1Reg = implementation!!.registerCount - 1
            val dataArg = if (p1Reg <= 15) {
                "p1"
            } else {
                val moveIndex = indexOfFirstInstructionOrThrow {
                    opcode == Opcode.MOVE_OBJECT_FROM16 &&
                        (this as TwoRegisterInstruction).registerB == p1Reg
                }
                "v${getInstruction<TwoRegisterInstruction>(moveIndex).registerA}"
            }

            addInstruction(
                dialogIndex + 1,
                "invoke-static { v$dialogRegister, $dataArg }, " +
                    "$PLAYLIST_EXTENSION_CLASS_DESCRIPTOR->onPlaylistMenu(Landroid/app/Dialog;Ljava/lang/Object;)V",
            )
        }

        // Playlist cells: the spinning download icon while tracks started from the playlist are downloading.
        playlistMetaLabelMethod.apply {
            val offlineIconIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC && methodReference?.definingClass?.endsWith("/OfflineStatesKt;") == true
            }
            val iconRegister = getInstruction<OneRegisterInstruction>(offlineIconIndex + 1).registerA
            addInstructions(
                offlineIconIndex + 2,
                """
                    invoke-static { v$iconRegister, p0 }, $EXTENSION_CLASS_DESCRIPTOR->getPlaylistDownloadIcon(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v$iconRegister
                    check-cast v$iconRegister, Lcom/soundcloud/android/ui/components/labels/icons/DownloadIcon${'$'}ViewState;
                """,
            )
        }

        // Show SoundCloud's "downloaded" icon in the track cells of tracks downloaded with this patch.
        trackMetaLabelMethod.apply {
            // The method has many registers, so the track item is passed with a range invoke at the start,
            // since "p0" cannot be used in a regular invoke next to the icon register.
            addInstruction(0, "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS_DESCRIPTOR->setCurrentTrackItem(Ljava/lang/Object;)V")

            val offlineIconIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC && methodReference?.definingClass?.endsWith("/OfflineStatesKt;") == true
            }
            val iconRegister = getInstruction<OneRegisterInstruction>(offlineIconIndex + 1).registerA

            addInstructions(
                offlineIconIndex + 2,
                """
                    invoke-static { v$iconRegister }, $EXTENSION_CLASS_DESCRIPTOR->getDownloadIcon(Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v$iconRegister
                    check-cast v$iconRegister, Lcom/soundcloud/android/ui/components/labels/icons/DownloadIcon${'$'}ViewState;
                """,
            )
        }
    }
}
