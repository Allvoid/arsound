package app.arsound.patches.soundcloud.local

import app.arsound.util.indexOfFirstInstructionOrThrow
import app.arsound.util.indexOfFirstInstructionReversedOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction

private const val COVERS_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/local/LocalCovers;"
private const val ADDITIONS_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/local/LocalAdditions;"

/** Reads a local file for the player: title, artist, duration and the picture embedded in it. */
private val BytecodePatchContext.localTrackMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/data/track/LocalFileAwareTrackRepository${'$'}track${'$'}2;")
}

/** The playlist picture: the header of the playlist screen and the library cards load it by this address. */
private val BytecodePatchContext.playlistArtworkMethod by gettingFirstMethodDeclaratively {
    name("getArtworkImageUrl")
    definingClass("Lcom/soundcloud/android/foundation/domain/playlists/Playlist;")
}

/** Covers: the stored cover of an imported file, and a picture from the gallery for a playlist. */
internal val localCoversPatch = bytecodePatch {
    apply {
        // All local tracks use the stored cover URL (one file per album).
        // Each read also gets its own MediaMetadataRetriever (SoundCloud shares one unsynchronized singleton,
        // causing concurrent reads to mix titles/durations/covers between adjacent tracks, #242) and caches the
        // built Track into LocalTrackLoader.
        localTrackMethod.apply {
            val retrieverCheckIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.CHECK_CAST &&
                    (this as ReferenceInstruction).reference.toString() == "Landroid/media/MediaMetadataRetriever;"
            }
            val retrieverRegister = getInstruction<OneRegisterInstruction>(retrieverCheckIndex).registerA

            val pictureIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    (this as ReferenceInstruction).reference.toString().endsWith("->getEmbeddedPicture()[B")
            }
            val pictureRegister = getInstruction<OneRegisterInstruction>(pictureIndex + 1).registerA

            if (getInstruction(pictureIndex + 2).opcode != Opcode.IF_EQZ ||
                getInstruction<OneRegisterInstruction>(pictureIndex + 2).registerA != pictureRegister
            ) {
                throw PatchException("Expected a null check before constructing EmbeddedTrackImage")
            }

            val fileIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    (this as ReferenceInstruction).reference.toString().endsWith("LocalTrackUrn;->getFile()Ljava/io/File;")
            }
            val fileRegister = getInstruction<OneRegisterInstruction>(fileIndex + 1).registerA

            val lastExtractIndex = indexOfFirstInstructionReversedOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    (this as ReferenceInstruction).reference.toString() ==
                    "Landroid/media/MediaMetadataRetriever;->extractMetadata(I)Ljava/lang/String;"
            }
            if (getInstruction(lastExtractIndex + 1).opcode != Opcode.MOVE_RESULT_OBJECT) {
                throw PatchException("Unexpected instruction after last extractMetadata in $definingClass")
            }

            // Track lists load artwork by URL, so the track also gets the address of its cover file.
            val trackIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_DIRECT_RANGE &&
                    (this as ReferenceInstruction).reference.toString().startsWith("Lcom/soundcloud/android/foundation/domain/tracks/Track;-><init>")
            }
            val trackRegister = getInstruction<RegisterRangeInstruction>(trackIndex).startRegister

            // Insert from highest index to lowest so earlier indices stay valid.
            addInstructions(
                trackIndex + 1,
                """
                    invoke-static/range { v$trackRegister .. v$trackRegister }, $COVERS_DESCRIPTOR->addCoverUrl(Ljava/lang/Object;)V
                    invoke-static/range { v$trackRegister .. v$trackRegister }, $ADDITIONS_DESCRIPTOR->cacheLocalTrack(Ljava/lang/Object;)V
                """,
            )
            addInstruction(
                lastExtractIndex + 2,
                "invoke-static/range { v$retrieverRegister .. v$retrieverRegister }, $ADDITIONS_DESCRIPTOR->releaseLocalMetadataRetriever(Landroid/media/MediaMetadataRetriever;)V",
            )
            // Take the original no-image branch. Keeping the array in EmbeddedTrackImage
            // would defeat the byte limit on LocalCovers' memory cache.
            addInstructions(
                pictureIndex + 2,
                """
                    invoke-static { v$pictureRegister, v$fileRegister }, $COVERS_DESCRIPTOR->storeEmbedded([BLjava/io/File;)V
                    const/4 v$pictureRegister, 0x0
                """,
            )
            addInstructions(
                retrieverCheckIndex + 1,
                """
                    invoke-static {}, $ADDITIONS_DESCRIPTOR->newLocalMetadataRetriever()Landroid/media/MediaMetadataRetriever;
                    move-result-object v$retrieverRegister
                """,
            )
        }

        // A playlist without SoundCloud tracks can get a picture from the gallery, on this device only.
        // The getter has no spare register, so it is replaced; the extension reads the original field.
        playlistArtworkMethod.addInstructions(
            0,
            """
                invoke-static { p0 }, $COVERS_DESCRIPTOR->playlistArtwork(Ljava/lang/Object;)Ljava/lang/String;
                move-result-object p0
                return-object p0
            """,
        )
    }
}
