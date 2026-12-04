package app.arsound.patches.soundcloud.recommendations

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.hooks.hookConstructorEnd
import app.revanced.patcher.definingClass
import app.revanced.patcher.firstClassDef
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.util.findInstructionIndicesReversed
import app.arsound.util.indexOfFirstInstructionOrThrow
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import app.revanced.patcher.extensions.getInstruction

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/recommendations/DuplicateFilter;"

private const val AUTOPLAY_QUEUE_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/recommendations/AutoplayQueue;"

private const val QUEUE_MANAGER_DESCRIPTOR = "Lcom/soundcloud/android/features/playqueue/PlayQueueManager;"

private const val REMOVE_RECOMMENDATIONS = "Lcom/soundcloud/android/foundation/playqueue/PlayQueue;->removeRecommendations()V"

private const val EXPLICIT_CONTEXT = "Lcom/soundcloud/android/foundation/playqueue/PlaybackContext\$Explicit;"

private const val EXTENDER_OPERATIONS =
    "Lcom/soundcloud/android/features/playqueue/extender/PlayQueueExtenderOperations;"

private const val LOAD_REMOTE_RELATED =
    "$EXTENDER_OPERATIONS->a(Lcom/soundcloud/android/foundation/domain/Urn;Ljava/lang/String;)" +
        "Lio/reactivex/rxjava3/internal/operators/single/SingleMap;"

private const val AUTOPLAY_DESCRIPTOR =
    "Lcom/soundcloud/android/features/playqueue/extender/PlayQueueExtenderOperations\$loadRelatedForRemoteTrack\$1;"

/**
 * Builds the items of all home screen sections (server-driven). Shelves, carousels and galleries
 * read their ordered entity list from a field right before mapping it to items.
 */
private val BytecodePatchContext.sectionItemsMethod by gettingFirstMethodDeclaratively {
    name("e")
    definingClass("Lcom/soundcloud/android/sections/ui/models/SectionsViewStateKt;")
    returnType("Ljava/util/ArrayList;")
}

/** Turns related tracks of the finished track into play queue items for autoplay. */
private val BytecodePatchContext.autoplayItemsMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass(AUTOPLAY_DESCRIPTOR)
}

/** Chooses the local or remote recommendation loader. */
private val BytecodePatchContext.loadRelatedMethod by gettingFirstMethodDeclaratively {
    name("b")
    definingClass(EXTENDER_OPERATIONS)
    returnType("Lio/reactivex/rxjava3/core/Single;")
}

/** SoundCloud's play queue holder, a single instance. */
private val BytecodePatchContext.queueManagerConstructorMethod by gettingFirstMethodDeclaratively {
    definingClass(QUEUE_MANAGER_DESCRIPTOR)
    name("<init>")
}

/** Carries what was added to the old queue by hand into a new one, right after the track that was tapped. */
private val BytecodePatchContext.reapplyAddedItemsMethod by gettingFirstMethodDeclaratively {
    name("apply")
    definingClass("Lcom/soundcloud/android/features/playqueue/PlayQueueFactory\$reapplyAnyItemsExplicitlyAdded\$1;")
}

/** Server-driven home screen views that hold lists of items. */
private val HOME_LIST_VIEWS = listOf(
    "Carousel", "Gallery", "Suggestions", "ListPreview", "ContentWall", "Pair", "RepostsCarousel", "UpdateCarousel",
).map { "Lcom/soundcloud/android/sdui/components/SDUIView\$$it;" }

/** Hide duplicate recommendations: Adds an option to hide re-uploads of the same song in home sections and autoplay. Part of the "Arsound" patch, not shown on its own. */
val duplicateFilterPatch = bytecodePatch {
    dependsOn(settingsPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        // Home screen (server-driven UI): every item list is filtered in place before the view object keeps it.
        HOME_LIST_VIEWS.forEach { type ->
            firstClassDef(type).methods.filter { it.name == "<init>" }.forEach { constructor ->
                // p1 is the first parameter; long and double take two registers.
                var register = 1
                constructor.parameterTypes.forEach { parameter ->
                    val name = parameter.toString()
                    if (name == "Ljava/util/ArrayList;") {
                        // Range calls reach registers above v15 in constructors with many locals.
                        constructor.addInstructions(
                            0,
                            "invoke-static/range { p$register .. p$register }, $EXTENSION_CLASS_DESCRIPTOR->filterHomeViews(Ljava/util/ArrayList;)V",
                        )
                    }
                    register += if (name == "J" || name == "D") 2 else 1
                }
            }
        }

        // Every read of a section's entity list is filtered in place, from the end so earlier indexes stay valid.
        sectionItemsMethod.apply {
            findInstructionIndicesReversed {
                opcode == Opcode.IGET_OBJECT &&
                    (this as ReferenceInstruction).reference.toString().let {
                        it.startsWith("Lcom/soundcloud/android/sections/domain/Section$") && it.endsWith(":Ljava/util/List;")
                    }
            }.forEach { index ->
                val register = getInstruction<TwoRegisterInstruction>(index).registerA
                addInstructions(
                    index + 1,
                    """
                        invoke-static { v$register }, $EXTENSION_CLASS_DESCRIPTOR->filterSectionEntities(Ljava/util/List;)Ljava/util/List;
                        move-result-object v$register
                    """,
                )
            }
        }

        // Adding recommendations first removed all of them, the played and the playing one too, while the manager
        // kept the place of the playing track: the player showed another track. Only the waiting ones go now.
        queueManagerConstructorMethod.hookConstructorEnd("$AUTOPLAY_QUEUE_DESCRIPTOR->setQueueManager(Ljava/lang/Object;)V")
        var replaced = 0
        firstClassDef(QUEUE_MANAGER_DESCRIPTOR).methods.forEach { method ->
            method.findInstructionIndicesReversed {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.toString() == REMOVE_RECOMMENDATIONS
            }.forEach { index ->
                method.replaceInstruction(
                    index,
                    "invoke-static { p0 }, $AUTOPLAY_QUEUE_DESCRIPTOR->removeUpcomingRecommendations(Ljava/lang/Object;)V",
                )
                replaced++
            }
        }
        if (replaced == 0) throw PatchException("$REMOVE_RECOMMENDATIONS is not called by the queue manager any more")

        // The tracks of a wave that is over are not carried into the next queue, what the person added is.
        reapplyAddedItemsMethod.apply {
            val index = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INSTANCE_OF && (this as ReferenceInstruction).reference.toString() == EXPLICIT_CONTEXT
            }
            val instruction = getInstruction<TwoRegisterInstruction>(index)
            val result = instruction.registerA
            replaceInstruction(
                index,
                "invoke-static { v${instruction.registerB} }, $AUTOPLAY_QUEUE_DESCRIPTOR->keepsInNewQueue(Ljava/lang/Object;)Z",
            )
            addInstructions(index + 1, "move-result v$result")
        }

        autoplayItemsMethod.apply {
            // invoke-interface {v1}, Iterable;->iterator(); move-result-object v17
            val iteratorIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_INTERFACE &&
                    (this as ReferenceInstruction).reference.toString() == "Ljava/lang/Iterable;->iterator()Ljava/util/Iterator;"
            }
            addInstructions(
                iteratorIndex + 2,
                """
                    iget-object v4, v0, $AUTOPLAY_DESCRIPTOR->a:Lcom/soundcloud/android/foundation/domain/Urn;
                    invoke-static { v1, v4 }, $EXTENSION_CLASS_DESCRIPTOR->filterAutoplay(Ljava/lang/Iterable;Ljava/lang/Object;)Ljava/util/Iterator;
                    move-result-object v17
                """,
            )
        }

        loadRelatedMethod.apply {
            val remoteCall = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.toString() == LOAD_REMOTE_RELATED
            }
            // Keep the receiver through the remote branch so the fallback can call the same loader.
            replaceInstruction(remoteCall + 1, "move-result-object v0")
            addInstructions(
                remoteCall + 2,
                """
                    invoke-static { p0, p1, p2, v0 }, $AUTOPLAY_QUEUE_DESCRIPTOR->retryEmptyRelated(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object p0
                    check-cast p0, Lio/reactivex/rxjava3/core/Single;
                """,
            )
        }
    }
}
