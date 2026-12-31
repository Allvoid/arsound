package app.arsound.patches.soundcloud.player

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.hooks.insertBeforeLastReturnVoid
import app.arsound.patches.soundcloud.misc.hooks.requireResolved
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.fieldReference
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.firstClassDef
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction

private const val EXTENSION_CLASS_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/player/QueueSwipe;"
private const val STABLE_IDS_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/player/PlayQueueStableIds;"
private const val QUEUE_MANAGER = "Lcom/soundcloud/android/features/playqueue/PlayQueueManager;"
private const val PLAY_QUEUE = "Lcom/soundcloud/android/foundation/playqueue/PlayQueue;"
private const val PLAY_QUEUE_UI_ITEM = "Lcom/soundcloud/android/nextup/PlayQueueUIItem;"
private const val HEADER_PLAY_QUEUE_UI_ITEM = "Lcom/soundcloud/android/nextup/HeaderPlayQueueUIItem;"

/** Binds one track row of the play queue screen to its item: title, artist, cover, tap. */
private val BytecodePatchContext.queueRowBindMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/nextup/TrackPlayQueueItemRenderer\$TrackPlayQueueItemViewHolder;")
    name("bindItem")
    parameterTypes("Ljava/lang/Object;")
}

/** Builds the list of PlayQueueUIItems (headers + tracks) shown by DefaultPlayQueueAdapter. */
private val BytecodePatchContext.playQueueUIItemMapperMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/nextup/PlayQueueUIItemMapper;")
    name("a")
    returnType("Ljava/util/ArrayList;")
}

/** Stable ID getter called reflectively by PlayQueueStableIds; fails patch if renamed. */
private val BytecodePatchContext.playQueueUIItemIdMethod by gettingFirstMethodDeclaratively {
    definingClass(PLAY_QUEUE_UI_ITEM)
    name("b")
    returnType("J")
    parameterTypes()
}

/** Methods the extension calls by reflection: the patch fails here if an update renames them. */
private val queueMethods = listOf(
    Triple(QUEUE_MANAGER, "p", listOf("Ljava/lang/String;", "[Lcom/soundcloud/android/foundation/domain/TrackUrn;")),
    Triple(QUEUE_MANAGER, "z", listOf("Lcom/soundcloud/android/foundation/playqueue/PlayQueueEvent;")),
    Triple(QUEUE_MANAGER, "i", emptyList()),
    Triple(QUEUE_MANAGER, "k", emptyList()),
    Triple(PLAY_QUEUE, "getEntries", emptyList()),
    Triple(PLAY_QUEUE, "items", emptyList()),
    Triple(PLAY_QUEUE, "indexOfPlayQueueItem", listOf("Lcom/soundcloud/android/foundation/playqueue/PlayQueueItem;")),
)

/**
 * Gestures on the rows of the play queue: a swipe to the left plays the track next (a short swipe) or saves the whole
 * queue as a playlist on the phone (a long one). The swipe to the right stays SoundCloud's (remove from the queue).
 * Part of the "Arsound" patch, not shown on its own.
 */
val queueSwipePatch = bytecodePatch {
    dependsOn(settingsPatch, playModePatch, playNextPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        queueMethods.forEach { (type, name, parameters) ->
            val found = firstClassDef(type).methods.any { method ->
                method.name == name && method.parameterTypes.map { it.toString() } == parameters
            }
            if (!found) throw PatchException("$type->$name$parameters not found: the queue swipe would not work")
        }
        firstClassDef("Lcom/soundcloud/android/foundation/playqueue/PlayQueueEvent\$QueueReordered;")

        // The method has many registers: p0 and p1 are high ones, so they are passed as a range.
        queueRowBindMethod.insertBeforeLastReturnVoid(
            "invoke-static/range { p0 .. p1 }, $EXTENSION_CLASS_DESCRIPTOR->onBind(Ljava/lang/Object;Ljava/lang/Object;)V",
        )

        // Prevent RecyclerView "Two different ViewHolders have the same stable ID" when a split PlaybackContext
        // produces two HeaderPlayQueueUIItems with the same System.identityHashCode(playbackContext).
        requireResolved(playQueueUIItemIdMethod)
        playQueueUIItemMapperMethod.apply {
            val listReadIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET_OBJECT &&
                    fieldReference?.definingClass == "Lcom/soundcloud/android/nextup/PlayQueueUIItemMapper\$Mapper;" &&
                    fieldReference?.type == "Ljava/util/ArrayList;"
            }
            val listReg = getInstruction<TwoRegisterInstruction>(listReadIndex).registerA
            val newHeaderIndex = indexOfFirstInstructionOrThrow(listReadIndex + 1) {
                opcode == Opcode.NEW_INSTANCE &&
                    (this as ReferenceInstruction).reference.toString() == HEADER_PLAY_QUEUE_UI_ITEM
            }
            val idConvInsn = getInstruction(newHeaderIndex - 1)
            if (idConvInsn.opcode != Opcode.INT_TO_LONG) {
                throw PatchException("Expected int-to-long for HeaderPlayQueueUIItem stable ID before new-instance")
            }
            val idReg = (idConvInsn as TwoRegisterInstruction).registerA
            if (listReg > 0xF || idReg + 1 > 0xF) {
                throw PatchException("PlayQueueUIItemMapper stable ID registers exceed 4-bit range")
            }
            addInstructions(
                newHeaderIndex,
                """
                    invoke-static { v$listReg, v$idReg, v${idReg + 1} }, $STABLE_IDS_DESCRIPTOR->uniqueHeaderId(Ljava/util/List;J)J
                    move-result-wide v$idReg
                """,
            )
        }
    }
}
