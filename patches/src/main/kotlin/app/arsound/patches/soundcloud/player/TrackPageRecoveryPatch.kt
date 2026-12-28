package app.arsound.patches.soundcloud.player

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val RECOVERY_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/player/PlayerPageRecovery;"

/**
 * Loads and caches the hot {@code TrackItem} stream for a player page in an {@code LruCache<TrackUrn, BehaviorSubject>}.
 */
private val BytecodePatchContext.playerPageDataSourceMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/playback/ui/TrackPlayerPageDataSource;")
    name("a")
    parameterTypes("Lcom/soundcloud/android/foundation/playqueue/PlayQueueItem\$Playable\$Track;", "Z")
    returnType("Lio/reactivex/rxjava3/core/Observable;")
}

/**
 * Prevents the mini-player and full-screen player from getting stuck on "Unavailable" while a track is playing:
 * 1. Evicts already-completed/errored {@code BehaviorSubject} entries from {@code TrackPlayerPageDataSource}'s cache.
 * 2. Keeps {@code TrackItemRepository.hotTrack()} subscribed across transient {@code NotFound} emissions so the page
 *    populates automatically once the track finishes syncing into Room.
 */
val trackPageRecoveryPatch = bytecodePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        playerPageDataSourceMethod.apply {
            val lruGetIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    methodReference?.toString() == "Landroid/util/LruCache;->get(Ljava/lang/Object;)Ljava/lang/Object;"
            }
            if (getInstruction(lruGetIndex + 1).opcode != Opcode.MOVE_RESULT_OBJECT ||
                getInstruction(lruGetIndex + 2).opcode != Opcode.CHECK_CAST
            ) {
                throw PatchException("Unexpected instructions after LruCache.get in $definingClass")
            }
            val subjectRegister = getInstruction<OneRegisterInstruction>(lruGetIndex + 1).registerA

            val hotTrackIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_INTERFACE &&
                    methodReference?.toString() ==
                    "Lcom/soundcloud/android/foundation/domain/tracks/TrackItemRepository;->hotTrack(Lcom/soundcloud/android/foundation/domain/Urn;)Lio/reactivex/rxjava3/core/Observable;"
            }
            if (getInstruction(hotTrackIndex + 1).opcode != Opcode.MOVE_RESULT_OBJECT) {
                throw PatchException("Unexpected instruction after hotTrack in $definingClass")
            }
            val urnRegister = getInstruction<FiveRegisterInstruction>(hotTrackIndex).registerD
            val hotTrackRegister = getInstruction<OneRegisterInstruction>(hotTrackIndex + 1).registerA

            // Insert at the higher index first so the earlier index stays valid.
            addInstructions(
                hotTrackIndex + 2,
                """
                    invoke-static { v$hotTrackRegister, v$urnRegister }, $RECOVERY_DESCRIPTOR->keepHotTrackAlive(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v$hotTrackRegister
                    check-cast v$hotTrackRegister, Lio/reactivex/rxjava3/core/Observable;
                """,
            )
            addInstructions(
                lruGetIndex + 3,
                """
                    invoke-static { v$subjectRegister }, $RECOVERY_DESCRIPTOR->aliveSubject(Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v$subjectRegister
                    check-cast v$subjectRegister, Lio/reactivex/rxjava3/subjects/BehaviorSubject;
                """,
            )
        }
    }
}
