package app.arsound.patches.soundcloud.local

import app.arsound.patches.soundcloud.misc.hooks.GuardExit
import app.arsound.patches.soundcloud.misc.hooks.hookConstructorEnd
import app.arsound.patches.soundcloud.misc.hooks.insertGuard
import app.arsound.patches.soundcloud.playlist.playlistScreenMethod
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.arsound.util.registersUsed
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

private const val LOCAL_MUSIC_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/local/LocalMusic;"
private const val ADDITIONS_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/local/LocalAdditions;"

/** Reads the track urns for the playlist screen. */
private val BytecodePatchContext.playlistScreenTracksMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/playlists/DataSourceProvider\$liveTracksForPlaylist\$3\$1;")
}

/** Reads the track urns when a whole playlist is played or shuffled. */
private val BytecodePatchContext.trackUrnsForPlaybackMethod by gettingFirstMethodDeclaratively {
    name("trackUrnsForPlayback")
    definingClass("Lcom/soundcloud/android/playlists/DefaultPlaylistOperations;")
}

/** Shuffle-plays a playlist via PlaylistWithTracksRepository (bypasses trackUrnsForPlayback). */
private val BytecodePatchContext.playlistShufflePlayMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/libs/engagements/DefaultPlaylistEngagements\$shufflePlay\$1;")
}

/** Plays a playlist via PlaylistWithTracksRepository (bypasses trackUrnsForPlayback). */
private val BytecodePatchContext.playlistPlayAllMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/libs/engagements/DefaultPlaylistEngagements\$playAll\$1;")
}

/** Plays a track in a playlist context via PlaylistWithTracksRepository. */
private val BytecodePatchContext.playlistPlayTrackMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/libs/engagements/DefaultPlaylistEngagements\$playTrack\$1;")
}

/** Resolves sorted playlist tracks for "Play next" / "Add to queue" via PlaylistWithTracksRepository. */
private val BytecodePatchContext.playlistSortedTracksMethod by gettingFirstMethodDeclaratively {
    name("a")
    definingClass("Lcom/soundcloud/android/libs/engagements/DefaultPlaylistEngagements;")
    parameterTypes(
        "Lcom/soundcloud/android/foundation/actions/models/AddToPlayQueueParams;",
        "Lkotlin/coroutines/jvm/internal/ContinuationImpl;",
    )
}

/**
 * Converts a GenericUrn (such as a PlayQueueItem restored from Room) into a TrackUrn.
 * Stock code hardcodes the "soundcloud" namespace, turning "sc-local:tracks:local_..." into
 * "soundcloud:tracks:local_..." and breaking player page & mini-player URN matching.
 */
private val BytecodePatchContext.urnToTrackMethod by gettingFirstMethodDeclaratively {
    name("toTrack")
    definingClass("Lcom/soundcloud/android/foundation/domain/UrnKt;")
    parameterTypes("Lcom/soundcloud/android/foundation/domain/Urn;")
}

/** Nullable counterpart of UrnKt.toTrack, with the same hardcoded "soundcloud" namespace bug. */
private val BytecodePatchContext.urnToNullableTrackMethod by gettingFirstMethodDeclaratively {
    name("toNullableTrack")
    definingClass("Lcom/soundcloud/android/foundation/domain/UrnKt;")
    parameterTypes("Lcom/soundcloud/android/foundation/domain/Urn;")
}

/** Saves the edited track list of an own playlist to the server. */
private val BytecodePatchContext.editPlaylistTracksMethod by gettingFirstMethodDeclaratively {
    name("editPlaylistTracks")
    definingClass("Lcom/soundcloud/android/playlists/DefaultPlaylistOperations;")
}

/** Track lists; drops urns of local files. */
private val BytecodePatchContext.localFileAwareTracksMethod by gettingFirstMethodDeclaratively {
    name("tracks")
    definingClass("Lcom/soundcloud/android/data/track/LocalFileAwareTrackRepository;")
}

/** Single-track lookup; re-reads tags from disk on every player/miniplayer/notification call unless cached. */
private val BytecodePatchContext.localFileAwareTrackMethod by gettingFirstMethodDeclaratively {
    name("track")
    definingClass("Lcom/soundcloud/android/data/track/LocalFileAwareTrackRepository;")
}

/** StreamPreloader's queue-item filter: tries to HTTP-preload sc-local: files if not filtered out (#242). */
private val BytecodePatchContext.streamPreloaderTrackFilterMethod by gettingFirstMethodDeclaratively {
    name("test")
    definingClass("Lcom/soundcloud/android/playback/StreamPreloader\$subscribe\$6;")
}

/** The native "Remove from playlist" action of the track menu. */
private val BytecodePatchContext.removeFromPlaylistMethod by gettingFirstMethodDeclaratively {
    name("removeFromPlaylist")
    definingClass("Lcom/soundcloud/android/libs/engagements/DefaultTrackEngagements;")
}

/** Resolves which of the user's playlists contain a track when opening "Add to playlist". */
private val BytecodePatchContext.myPlaylistsToAddTrackMapperMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/playlists/DefaultPlaylistOperations\$myPlaylistsToAddTrack\$1\$1\$1;")
}

/** Persists a track add/remove from the native "Add to playlist" bottom sheet. */
private val BytecodePatchContext.addToPlaylistUpdateMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/playlists/actions/AddToPlaylistFragmentPresenter\$storeTrackAndSyncUpdatedPlaylists\$1;")
}

/**
 * The single entry point that turns a list of tracks into a play queue and starts it.
 */
private val BytecodePatchContext.playbackInitiatorConstructorMethod by gettingFirstMethodDeclaratively {
    name("<init>")
    definingClass("Lcom/soundcloud/android/playback/session/PlaybackInitiator;")
}

/**
 * SoundCloud's periodic database cleanup: deletes every stored track that no playlist, like or history of the server
 * names. The tracks added on this phone are named by none of them.
 */
private val BytecodePatchContext.databaseCleanupMethod by gettingFirstMethodDeclaratively {
    name("doWork")
    definingClass("Lcom/soundcloud/android/periodic/DatabaseCleanupWorker;")
}

/** Local files and tracks added from other places inside the track lists of playlists, and in playback. */
internal val playlistTracksPatch = bytecodePatch {
    apply {
        playbackInitiatorConstructorMethod.hookConstructorEnd(
            "$LOCAL_MUSIC_DESCRIPTOR->setPlaybackInitiator(Ljava/lang/Object;)V",
        )

        // Only the playlist screen and playback get the additions; editors keep the server track list.
        // Tracks deleted on SoundCloud are kept on the screen, but left out of playback.
        listOf(
            playlistScreenTracksMethod to "appendToTrackUrns",
            trackUrnsForPlaybackMethod to "appendToPlaybackTrackUrns",
        ).forEach { (method, hook) ->
            method.apply {
                val callIndex = indexOfFirstInstructionOrThrow {
                    (this as? ReferenceInstruction)?.reference?.toString()?.contains("->playlistTrackUrns(") == true
                }
                val urnRegister = getInstruction<FiveRegisterInstruction>(callIndex).registerD
                val resultRegister = getInstruction<OneRegisterInstruction>(callIndex + 1).registerA
                addInstructions(
                    callIndex + 2,
                    """
                        invoke-static { v$resultRegister, v$urnRegister }, $ADDITIONS_DESCRIPTOR->$hook(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                        move-result-object v$resultRegister
                        check-cast v$resultRegister, Lio/reactivex/rxjava3/core/Single;
                    """,
                )
            }
        }

        // Preserve LocalTrackUrn (sc-local: namespace) when converting restored GenericUrns or legacy corrupted TrackUrns.
        listOf(urnToTrackMethod, urnToNullableTrackMethod).forEach { method ->
            method.addInstructions(
                0,
                """
                    invoke-static { p0 }, Lcom/soundcloud/android/foundation/domain/UrnKt;->isLocalFile(Lcom/soundcloud/android/foundation/domain/Urn;)Z
                    move-result v0
                    if-eqz v0, :arsound_not_local_track
                    instance-of v0, p0, Lcom/soundcloud/android/foundation/domain/LocalTrackUrn;
                    if-eqz v0, :arsound_decode_local
                    check-cast p0, Lcom/soundcloud/android/foundation/domain/LocalTrackUrn;
                    return-object p0
                    :arsound_decode_local
                    invoke-static { p0 }, $ADDITIONS_DESCRIPTOR->toLocalTrack(Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v0
                    if-eqz v0, :arsound_not_local_track
                    check-cast v0, Lcom/soundcloud/android/foundation/domain/TrackUrn;
                    return-object v0
                    :arsound_not_local_track
                """,
            )
        }

        // DefaultPlaylistEngagements reads PlaylistWithTracks.getTracks() directly for shuffle/play/queue actions.
        // Replace that call with LocalAdditions.playbackTracksOf(playlistWithTracks) so local playlists and local
        // additions are included while playlist editors keep seeing only the server tracks.
        listOf(
            playlistShufflePlayMethod,
            playlistPlayAllMethod,
            playlistPlayTrackMethod,
            playlistSortedTracksMethod,
        ).forEach { method ->
            method.apply {
                val getTracksIndex = indexOfFirstInstructionOrThrow {
                    opcode == Opcode.INVOKE_VIRTUAL &&
                        methodReference?.toString() ==
                        "Lcom/soundcloud/android/foundation/domain/playlists/PlaylistWithTracks;->getTracks()Ljava/util/List;"
                }
                val receiverReg = getInstruction<FiveRegisterInstruction>(getTracksIndex).registerC
                replaceInstruction(
                    getTracksIndex,
                    "invoke-static { v$receiverReg }, $ADDITIONS_DESCRIPTOR->playbackTracksOf(Ljava/lang/Object;)Ljava/util/List;",
                )
                if (this === playlistShufflePlayMethod) {
                    // PlaybackInitiator.playTracksShuffled throws IllegalStateException on an empty list.
                    val tracksReg = getInstruction<OneRegisterInstruction>(getTracksIndex + 1).registerA
                    addInstructions(
                        getTracksIndex + 2,
                        """
                            invoke-interface { v$tracksReg }, Ljava/util/List;->isEmpty()Z
                            move-result v0
                            if-eqz v0, :arsound_has_shuffle_tracks
                            sget-object v0, Lcom/soundcloud/android/foundation/actions/EngagementResult${'$'}Failure;->INSTANCE:Lcom/soundcloud/android/foundation/actions/EngagementResult${'$'}Failure;
                            invoke-static { v0 }, Lio/reactivex/rxjava3/core/Single;->n(Ljava/lang/Object;)Lio/reactivex/rxjava3/internal/operators/single/SingleJust;
                            move-result-object v0
                            return-object v0
                            :arsound_has_shuffle_tracks
                        """,
                    )
                }
            }
        }

        editPlaylistTracksMethod.addInstructions(
            0,
            """
                invoke-static { p1, p2 }, $ADDITIONS_DESCRIPTOR->withoutLocalAdditions(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object p2
                check-cast p2, Ljava/util/Set;
            """,
        )

        localFileAwareTracksMethod.insertGuard(
            "invoke-static { p0, p1, p2 }, $ADDITIONS_DESCRIPTOR->tracksWithLocalFiles(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
            GuardExit.ReturnAnswer(castTo = "Lio/reactivex/rxjava3/core/Observable;"),
        )

        localFileAwareTrackMethod.insertGuard(
            "invoke-static { p1 }, $ADDITIONS_DESCRIPTOR->trackForLocalFile(Ljava/lang/Object;)Ljava/lang/Object;",
            GuardExit.ReturnAnswer(castTo = "Lio/reactivex/rxjava3/core/Observable;"),
        )

        streamPreloaderTrackFilterMethod.insertGuard(
            "invoke-static { p1 }, $ADDITIONS_DESCRIPTOR->shouldSkipPreload(Ljava/lang/Object;)Z",
            GuardExit.ReturnFalse,
        )

        removeFromPlaylistMethod.insertGuard(
            "invoke-static { p1, p2 }, $ADDITIONS_DESCRIPTOR->removeFromPlaylist(Ljava/lang/Object;Ljava/lang/Object;)Z",
            GuardExit.ReturnVoid,
        )

        myPlaylistsToAddTrackMapperMethod.apply {
            val castIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.CHECK_CAST &&
                    (this as ReferenceInstruction).reference.toString() == "Ljava/util/Set;"
            }
            val setRegister = getInstruction<OneRegisterInstruction>(castIndex).registerA
            val bLoadIndex = indexOfFirstInstructionOrThrow(castIndex + 1) {
                opcode == Opcode.IGET_OBJECT
            }
            val scratch = getInstruction<com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction>(bLoadIndex).registerA
            if (scratch == setRegister) {
                throw PatchException("Register collision in $name: scratch v$scratch equals setRegister")
            }
            val holderClass = definingClass
            addInstructions(
                bLoadIndex,
                """
                    iget-object v$scratch, p0, $holderClass->a:Lcom/soundcloud/android/foundation/domain/Urn;
                    invoke-static { v$setRegister, v$scratch }, $ADDITIONS_DESCRIPTOR->withLocalPlaylistsContaining(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v$setRegister
                    check-cast v$setRegister, Ljava/util/Set;
                """,
            )
        }

        addToPlaylistUpdateMethod.apply {
            val minusIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC && methodReference?.let {
                    it.definingClass == "Lkotlin/collections/CollectionsKt;" &&
                        (it.returnType == "Ljava/util/List;" || it.returnType == "Ljava/util/ArrayList;") &&
                        it.parameterTypes.map(CharSequence::toString) == listOf("Ljava/lang/Iterable;", "Ljava/lang/Object;")
                } == true
            }
            val minusInstr = getInstruction<FiveRegisterInstruction>(minusIndex)
            val listRegister = minusInstr.registerC
            val trackRegister = minusInstr.registerD
            val scratchIndex = indexOfFirstInstructionOrThrow(minusIndex + 2) {
                opcode == Opcode.IGET_OBJECT
            }
            val scratch = getInstruction<com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction>(scratchIndex).registerA
            if (scratch == listRegister || scratch == trackRegister) {
                throw PatchException("Register collision in $name: scratch v$scratch overlaps minus arguments v$listRegister/v$trackRegister")
            }
            // The scratch is written again by the iget-object at scratchIndex: nothing in between may read it,
            // or the value written here would be lost (or its old value used).
            for (i in minusIndex + 1 until scratchIndex) {
                if (getInstruction(i).registersUsed.contains(scratch)) {
                    throw PatchException("Register collision in $name: scratch v$scratch is read before it is written again")
                }
            }
            val holderClass = definingClass
            addInstructions(
                minusIndex,
                """
                    iget-object v$scratch, p0, $holderClass->d:Lcom/soundcloud/android/foundation/domain/Urn;
                    invoke-static { v$scratch, v$trackRegister }, $ADDITIONS_DESCRIPTOR->removeFromPlaylist(Ljava/lang/Object;Ljava/lang/Object;)Z
                """,
            )
        }

        // The tracks kept for the playlists of the library get the tracks added on this phone: without them the
        // cleanup deleted their titles and covers, and offline a playlist showed only its tracks stored elsewhere.
        databaseCleanupMethod.apply {
            val callIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_INTERFACE &&
                    (this as ReferenceInstruction).reference.toString().startsWith(
                        "Lcom/soundcloud/android/data/playlist/PlaylistWithTracksStorage;->",
                    ) && reference.toString().endsWith("(Ljava/util/List;)Ljava/util/ArrayList;")
            }
            val keptRegister = getInstruction<OneRegisterInstruction>(callIndex + 1).registerA
            addInstruction(
                callIndex + 2,
                "invoke-static { v$keptRegister }, $ADDITIONS_DESCRIPTOR->keepInCleanup(Ljava/util/List;)V",
            )
        }

        playlistScreenMethod.apply {
            val itemIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.CHECK_CAST &&
                    (this as ReferenceInstruction).reference.toString() ==
                    "Lcom/soundcloud/android/foundation/domain/playlists/PlaylistItem;"
            }
            val itemRegister = getInstruction<OneRegisterInstruction>(itemIndex).registerA
            addInstruction(
                itemIndex + 1,
                "invoke-static { v$itemRegister }, $ADDITIONS_DESCRIPTOR->onPlaylistOpened(Ljava/lang/Object;)V",
            )
        }
    }
}
