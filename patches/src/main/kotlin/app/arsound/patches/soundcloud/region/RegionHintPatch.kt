package app.arsound.patches.soundcloud.region

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.hooks.wrapEveryReturn
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.instructions
import app.revanced.patcher.method
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import app.revanced.com.android.tools.smali.dexlib2.mutable.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/region/RegionHint;"

private const val META_LABEL_UTILS_CLASS = "Lcom/soundcloud/android/ui/utils/MetaLabelUtilsKt;"

private const val COLLECTIONS_CLASS = "Lkotlin/collections/CollectionsKt;"

/**
 * Draws the line of labels under a track title (Compose): "Not available in your country", likes, duration and so
 * on. The labels are turned into a list of pieces that is laid out in a flow row.
 */
private val BytecodePatchContext.composeMetaLabelMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/ui/components/compose/labels/MetaLabelKt;")
    name("a")
    returnType("V")
    parameterTypes(
        "Lcom/soundcloud/android/ui/components/labels/MetaLabel\$ViewState;",
        "Landroidx/compose/ui/Modifier;",
        "Z",
        "Lkotlin/jvm/functions/Function0;",
        "Landroidx/compose/runtime/Composer;",
        "I",
        "I",
    )
}

/** The same line as a View (the cells made from XML layouts): the labels are set with a list of label types. */
private val BytecodePatchContext.viewMetaLabelMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/ui/components/labels/MetaLabel;")
    name("n")
    returnType("V")
    parameterTypes("Ljava/util/List;")
}

/** The banner "This track is not available in your country" at the top of a track page. */
private val BytecodePatchContext.geoBlockedBannerMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/trackpage/renderers/GeoBlockedBannerRendererKt;")
    name("a")
    returnType("V")
    parameterTypes("Landroidx/compose/runtime/Composer;", "I")
}

/** Builds a track's MetaLabel.ViewState in lists (10 params: TrackAccess is p2). */
private val BytecodePatchContext.trackMetaLabelsFullMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/uievo/statemappers/MetaLabelsKt;")
    parameterTypes(
        "Lcom/soundcloud/android/foundation/domain/tracks/TrackItem;",
        "Z", "Lcom/soundcloud/android/foundation/domain/tracks/TrackAccess;",
        "Z", "Z", "Z", "Z", "Z", "Lcom/soundcloud/android/image/ImageUrlBuilder;", "I",
    )
    returnType("Lcom/soundcloud/android/ui/components/labels/MetaLabel\$ViewState;")
    instructions(
        method { name == "getOfflineState" && definingClass.endsWith("/TrackItem;") },
    )
}

/** Builds a track's MetaLabel.ViewState in compact lists (3 params: TrackAccess is p1). */
private val BytecodePatchContext.trackMetaLabelsCompactMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/uievo/statemappers/MetaLabelsKt;")
    parameterTypes(
        "Lcom/soundcloud/android/foundation/domain/tracks/TrackItem;",
        "Lcom/soundcloud/android/foundation/domain/tracks/TrackAccess;",
        "Lcom/soundcloud/android/image/ImageUrlBuilder;",
    )
    returnType("Lcom/soundcloud/android/ui/components/labels/MetaLabel\$ViewState;")
}

/** Converts MetaLabel.ViewState into the list of MetaLabelType items for both Compose and XML views. */
private val BytecodePatchContext.buildMetaLabelsMethod by gettingFirstMethodDeclaratively {
    definingClass(META_LABEL_UTILS_CLASS)
    name("a")
    parameterTypes(
        "Lcom/soundcloud/android/ui/components/labels/MetaLabelBuilder;",
        "Lcom/soundcloud/android/ui/components/labels/MetaLabel\$ViewState;",
        "Landroid/content/Context;",
    )
    returnType("Ljava/util/List;")
}

/** Binds a track row in Search Autocomplete, where SoundCloud always passes null MetaLabel.ViewState. */
private val BytecodePatchContext.trackSuggestionBindMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/search/suggestions/TrackSuggestionItemRenderer\$ViewHolder;")
    name("bindItem")
    parameterTypes("Lcom/soundcloud/android/search/suggestions/SuggestionItem\$SearchSuggestionItem\$Track;")
    returnType("V")
}

/** The register of the value a call returns, from the `move-result-object` right after the call. */
private fun MutableMethod.resultRegister(callIndex: Int): Int {
    val register = getInstruction<OneRegisterInstruction>(callIndex + 1).registerA
    // invoke-static with a list of registers can only name the first sixteen.
    require(register < 16) { "The result of the call at $callIndex is in v$register" }
    return register
}

private fun MutableMethod.indexOfDropCall() = indexOfFirstInstructionOrThrow {
    opcode == Opcode.INVOKE_STATIC && methodReference?.let {
        it.definingClass == COLLECTIONS_CLASS &&
            it.returnType == "Ljava/util/List;" &&
            it.parameterTypes.map(CharSequence::toString) == listOf("Ljava/lang/Iterable;", "I")
    } == true
}

/**
 * Region hint: a wiggling "?" after the label "Not available in your country" on tracks, which opens an
 * explanation of the label with what helps. Part of the "Network" patch group, not shown on its own.
 *
 * Both ways SoundCloud draws the label line get the same two calls: one that tells the extension which labels the
 * line has, and one, right before the line is laid out, that adds the badge to its end if the lock label is among
 * them. The banner of the track page gets the badge after its text.
 */
val regionHintPatch = bytecodePatch {
    dependsOn(settingsPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        composeMetaLabelMethod.apply {
            val labelsIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC && methodReference?.let {
                    it.definingClass == META_LABEL_UTILS_CLASS && it.name == "a"
                } == true
            }
            val dropIndex = indexOfDropCall()
            val labelsRegister = resultRegister(labelsIndex)
            val piecesRegister = resultRegister(dropIndex)

            // The later edit first, so the earlier index stays where it was found.
            addInstructions(
                dropIndex + 2,
                """
                    invoke-static { v$piecesRegister }, $EXTENSION_CLASS_DESCRIPTOR->appendBadge(Ljava/util/List;)Ljava/util/List;
                    move-result-object v$piecesRegister
                """,
            )
            addInstructions(
                labelsIndex + 2,
                "invoke-static { v$labelsRegister }, $EXTENSION_CLASS_DESCRIPTOR->noteLabels(Ljava/util/List;)V",
            )
        }

        viewMetaLabelMethod.apply {
            val dropIndex = indexOfDropCall()
            val viewsRegister = resultRegister(dropIndex)

            addInstructions(
                dropIndex + 2,
                """
                    invoke-static { v$viewsRegister }, $EXTENSION_CLASS_DESCRIPTOR->appendBadgeView(Ljava/util/List;)Ljava/util/List;
                    move-result-object v$viewsRegister
                """,
            )
            // The label types are the parameter, which is out of reach of a plain invoke.
            addInstructions(
                0,
                "invoke-static/range { p1 .. p1 }, $EXTENSION_CLASS_DESCRIPTOR->noteLabels(Ljava/util/List;)V",
            )
        }

        geoBlockedBannerMethod.apply {
            val endRowIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_INTERFACE && methodReference?.let {
                    it.definingClass == "Landroidx/compose/runtime/Composer;" && it.name == "h"
                } == true
            }
            val composerRegister = getInstruction<FiveRegisterInstruction>(endRowIndex).registerC
            addInstructions(
                endRowIndex,
                "invoke-static { v$composerRegister }, $EXTENSION_CLASS_DESCRIPTOR->bannerBadge(Landroidx/compose/runtime/Composer;)V",
            )
        }

        // Remember Go+ (UPSELLABLE) and greyed-out unavailable (BLOCKED / NOT_FOR_SALE) tracks even when
        // SoundCloud does not emit the "Not available in your country" lock label.
        trackMetaLabelsFullMethod.apply {
            addInstructions(
                0,
                """
                    invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS_DESCRIPTOR->onTrackItem(Ljava/lang/Object;)V
                    invoke-static/range { p2 .. p2 }, $EXTENSION_CLASS_DESCRIPTOR->onTrackAccess(Ljava/lang/Object;)V
                """,
            )
            wrapEveryReturn(
                Opcode.RETURN_OBJECT,
                "$EXTENSION_CLASS_DESCRIPTOR->rememberTrackAccess(Ljava/lang/Object;)Ljava/lang/Object;",
                castTo = "Lcom/soundcloud/android/ui/components/labels/MetaLabel\$ViewState;",
                useRange = true,
            )
        }
        trackMetaLabelsCompactMethod.apply {
            addInstructions(
                0,
                """
                    invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS_DESCRIPTOR->onTrackItem(Ljava/lang/Object;)V
                    invoke-static/range { p1 .. p1 }, $EXTENSION_CLASS_DESCRIPTOR->onTrackAccess(Ljava/lang/Object;)V
                """,
            )
            wrapEveryReturn(
                Opcode.RETURN_OBJECT,
                "$EXTENSION_CLASS_DESCRIPTOR->rememberTrackAccess(Ljava/lang/Object;)Ljava/lang/Object;",
                castTo = "Lcom/soundcloud/android/ui/components/labels/MetaLabel\$ViewState;",
                useRange = true,
            )
        }
        buildMetaLabelsMethod.apply {
            addInstructions(0, "invoke-static/range { p1 .. p1 }, $EXTENSION_CLASS_DESCRIPTOR->onBuildLabelsStart(Ljava/lang/Object;)V")
            wrapEveryReturn(
                Opcode.RETURN_OBJECT,
                "$EXTENSION_CLASS_DESCRIPTOR->onBuildLabelsEnd(Ljava/lang/Object;)Ljava/lang/Object;",
                castTo = "Ljava/util/List;",
                useRange = true,
            )
        }

        // Show the restriction label and "?" badge in Search Autocomplete too (SoundCloud sets MetaLabel to null there).
        trackSuggestionBindMethod.apply {
            val bindCellIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.let {
                    it.definingClass == "Lcom/soundcloud/android/ui/components/listviews/track/CellMicroTrack;" &&
                        it.name == "n"
                } == true
            }
            val cellRegister = getInstruction<FiveRegisterInstruction>(bindCellIndex).registerC
            addInstructions(
                bindCellIndex + 1,
                "invoke-static { v$cellRegister, p1 }, $EXTENSION_CLASS_DESCRIPTOR->bindSuggestion(Landroid/view/View;Ljava/lang/Object;)V",
            )
        }
    }
}
