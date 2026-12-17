package app.arsound.patches.soundcloud.misc.theme

import app.arsound.util.findInstructionIndicesReversed
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.fieldReference
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.firstClassDef
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import app.revanced.com.android.tools.smali.dexlib2.mutable.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction

private const val SURFACES = "Lapp/revanced/extension/soundcloud/wallpaper/WallpaperSurfaces;"
private const val COLORS = "Lcom/soundcloud/android/ui/components/compose/Colors;"

/** A small track cell of a Compose list (the likes, a playlist): {@code CellSmallTrackKt.b}. */
private val BytecodePatchContext.composeSmallTrackCellMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/ui/components/compose/listviews/track/CellSmallTrackKt;")
    name("b")
    returnType("V")
}

/** The first parameters of the content lambda the Compose cell makes: status, click, height, end content. */
private val CELL_CONTENT_PARAMETERS = listOf(
    "Lcom/soundcloud/android/ui/components/compose/listviews/track/CellTrackStatus;",
    "Lkotlin/jvm/functions/Function0;",
    "F",
    "Lkotlin/jvm/functions/Function3;",
)

/** SoundCloud's top bar (back button, "Search in …", the filter): its band is the screen's colour by default. */
private const val TOP_APP_BAR = "Lcom/soundcloud/android/ui/components/compose/toolbars/TopAppBarKt;"

/**
 * The backdrop of the home screen's content wall (genre filters over a grid of tracks): a tinted picture, a fill and an
 * inner shadow in the screen's colour. The server-driven home draws it here; the older sections home draws the same in a
 * lambda among [SECTIONS_VIEW_HOLDERS].
 */
private const val CONTENT_WALL_BACKDROP =
    "Lcom/soundcloud/android/sdui/components/composables/contentwall/ContentWallBackgroundKt;"
private const val SECTIONS_VIEW_HOLDERS = "Lcom/soundcloud/android/sections/ui/viewholder/"

/**
 * Other bands of the main screens in the screen's colour: the fades at the ends of horizontal lists, the rows of tabs and
 * the screen shown while a page loads.
 */
private val SURFACE_BANDS = listOf(
    "Lcom/soundcloud/android/ui/components/compose/listviews/EdgeShadowKt;",
    "Lcom/soundcloud/android/ui/components/compose/tabs/AdjustableTabRowKt;",
    "Lcom/soundcloud/android/ui/components/compose/progress/LoadingKt;",
    // The strip over the chips of the Feed's "Following": a band in the screen's colour over the wallpaper.
    "Lcom/soundcloud/android/features/feed/ui/components/following/FeedForegroundTopKt;",
)

/** The list item of a list that loads, is empty or failed: a view of empty_container_layout, filled in the surface colour. */
private val BytecodePatchContext.emptyItemCreateMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/uniflow/android/EmptyAdapter;")
    returnType("Landroidx/recyclerview/widget/RecyclerView\$ViewHolder;")
    parameterTypes("Landroid/view/ViewGroup;", "I")
}

/** Coil's {@code AsyncImage}: the picture of the content wall's backdrop. */
private const val ASYNC_IMAGE = "Lcoil/compose/SingletonAsyncImageKt;"

/** Material's top bar, which SoundCloud's top bar is drawn with. */
private const val MATERIAL_APP_BAR = "Landroidx/compose/material/AppBarKt;"

/** The view states of the track cells that may be highlighted: they pick the cell's background drawable. */
private val TRACK_CELL_STATES = listOf("CellSmallTrack", "CellMicroTrack", "CellSlideTrack")
    .map { "Lcom/soundcloud/android/ui/components/listviews/track/$it\$ViewState;" }

/** The end of a fragment's view being made: {@code Fragment.performViewCreated()}, which calls {@code onViewCreated}. */
private val BytecodePatchContext.fragmentViewCreatedMethod by gettingFirstMethodDeclaratively {
    name("performViewCreated")
    definingClass("Landroidx/fragment/app/Fragment;")
    returnType("V")
}

/** The Compose theme every SoundCloud screen is wrapped in: its default colour fills the screen. */
private val BytecodePatchContext.composeThemeMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/ui/components/compose/ThemeKt;")
    returnType("V")
    parameterTypes("J", "Lkotlin/jvm/functions/Function2;", "Landroidx/compose/runtime/Composer;", "I", "I")
}

/** SoundCloud's own scaffold, which fills a screen with the same colour. */
private val BytecodePatchContext.composeScaffoldMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/ui/components/compose/ScaffoldKt;")
    returnType("V")
    parameterTypes(
        "Landroidx/compose/ui/Modifier;",
        "Lkotlin/jvm/functions/Function2;",
        "Landroidx/compose/runtime/internal/ComposableLambdaImpl;",
        "Landroidx/compose/runtime/Composer;",
        "I",
        "I",
    )
}

/**
 * The title bar that folds away over a list, with a picture behind the title ("Your likes", the purchases page). Its
 * default colour, the screen's, is where the picture fades to at the bottom.
 */
private val BytecodePatchContext.collapsableAppBarMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/ui/components/compose/toolbars/CollapsableAppBarKt;")
    returnType("V")
    parameterTypes(
        "Ljava/lang/String;",
        "Lcom/soundcloud/android/ui/components/compose/toolbars/CollapsableAppBarBackground;",
        "F",
        "Landroidx/compose/ui/Modifier;",
        "Lkotlin/jvm/functions/Function3;",
        "Lkotlin/jvm/functions/Function3;",
        "Lkotlin/jvm/functions/Function3;",
        "Landroidx/compose/ui/text/TextStyle;",
        "Landroidx/compose/ui/text/TextStyle;",
        "J",
        "J",
        "Z",
        "Landroidx/compose/runtime/Composer;",
        "I",
        "I",
        "I",
    )
}

/** The cover blurred behind the title of a playlist or a profile: {@code a(changed, composer, modifier, url)}. */
private val BytecodePatchContext.blurredHeaderMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/ui/components/compose/toolbars/BlurredHeaderBackgroundKt;")
    returnType("V")
    parameterTypes("I", "Landroidx/compose/runtime/Composer;", "Landroidx/compose/ui/Modifier;", "Ljava/lang/String;")
}

/** The header of a playlist: its cover, drawn blurred behind the title, and fades into the screen's colour. */
private val BytecodePatchContext.playlistHeaderMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/ui/components/compose/headers/PlaylistDetailsSmallerArtworkHeaderKt;")
    returnType("V")
    parameterTypes(
        "Ljava/lang/String;",
        "Ljava/lang/String;",
        "Ljava/lang/String;",
        "Ljava/lang/String;",
        "Ljava/lang/String;",
        "Lcom/soundcloud/android/ui/components/compose/headers/ArtworkHeaderPlayingState;",
        "Z",
        "Lkotlin/jvm/functions/Function0;",
        "Lkotlin/jvm/functions/Function0;",
        "Landroidx/compose/ui/Modifier;",
        "Z",
        "Landroidx/compose/runtime/Composer;",
        "I",
        "I",
    )
}

/** A method that draws a backdrop with an inner shadow (the content wall's). */
private fun MutableMethod.drawsInnerShadow() = implementation?.instructions?.any {
    it.opcode == Opcode.INVOKE_STATIC && it.methodReference?.let { reference ->
        reference.definingClass == "Landroidx/compose/ui/draw/ShadowKt;" && reference.name == "innerShadow"
    } == true
} == true

/** Every call of the surface colour in the method answered by the extension's {@code screenSurface}. */
private fun MutableMethod.replaceSurfaceColours(surfaceName: String): Int {
    val indices = findInstructionIndicesReversed { isColourCall(surfaceName) }
    indices.forEach { replaceSurfaceColourAt(it) }
    return indices.size
}

/** A call of a colour of SoundCloud's palette: {@code Colors.<name>(Composer)}, a packed colour. */
private fun Instruction.isColourCall(name: String? = null) =
    opcode == Opcode.INVOKE_STATIC && methodReference?.let {
        it.definingClass == COLORS && it.returnType == "J" && (name == null || it.name == name)
    } == true

/**
 * Takes SoundCloud's surface colour of a Compose screen ({@code Colors.j(Composer)}, the colour resource
 * {@code dark_surface}) from the extension instead: same argument, same register for the result, and the extension
 * answers with the original or, on a main screen with a wallpaper, with transparent. Only the default colour of the
 * theme and the scaffold is touched; a caller that passes its own colour keeps it.
 */
private fun MutableMethod.replaceSurfaceColour() {
    replaceSurfaceColourAt(indexOfFirstInstructionOrThrow { isColourCall() })
}

private fun MutableMethod.replaceSurfaceColourAt(index: Int) {
    val composer = getInstruction<FiveRegisterInstruction>(index).registerC
    replaceInstruction(index, "invoke-static { v$composer }, $SURFACES->screenSurface(Landroidx/compose/runtime/Composer;)J")
}

/**
 * The wallpaper behind SoundCloud's main screens (wallpaper/WallpaperSurfaces): the screens of fragments get their
 * opaque fills taken off when their view is made, and the Compose screens get a transparent base colour. The window
 * itself carries the picture; it is set from the theme's activity callbacks. The title bars of Compose pages fade into
 * the same transparent colour, and the blurred cover behind a playlist's title is left out. Part of the theme patch.
 */
val wallpaperSurfacesPatch = bytecodePatch {
    compatibleWith("com.soundcloud.android")

    apply {
        fragmentViewCreatedMethod.apply {
            // Right after the fragment's own onViewCreated(view, state).
            // Since Fragment 1.8+/SoundCloud 2026.12, performViewCreated runs onViewCreated inside
            // FragmentTracer.a("Fragment#onViewCreated", runnable); mView holds the created view.
            val tracerCall = implementation!!.instructions.indexOfFirst {
                it.opcode == Opcode.INVOKE_VIRTUAL &&
                    it.methodReference?.definingClass == "Landroidx/fragment/app/FragmentTracer;"
            }
            if (tracerCall >= 0) {
                addInstructions(
                    tracerCall + 1,
                    """
                        iget-object v0, p0, Landroidx/fragment/app/Fragment;->mView:Landroid/view/View;
                        invoke-static { v0 }, $SURFACES->onFragmentViewCreated(Landroid/view/View;)V
                    """,
                )
            } else {
                val call = indexOfFirstInstructionOrThrow {
                    opcode == Opcode.INVOKE_VIRTUAL && methodReference?.name == "onViewCreated"
                }
                val view = getInstruction<FiveRegisterInstruction>(call).registerD
                addInstruction(call + 1, "invoke-static { v$view }, $SURFACES->onFragmentViewCreated(Landroid/view/View;)V")
            }
        }
        // The name of the surface colour: the first colour the theme asks for. The palette's other colours (texts,
        // accents) are its neighbours in the same class and must stay.
        val surfaceName = composeThemeMethod.let { method ->
            method.getInstruction<Instruction>(method.indexOfFirstInstructionOrThrow { isColourCall() }).methodReference!!.name
        }
        composeThemeMethod.replaceSurfaceColour()
        composeScaffoldMethod.replaceSurfaceColour()
        collapsableAppBarMethod.replaceSurfaceColour()
        playlistHeaderMethod.apply {
            // The screen's colour in the header: the fades at the top and the bottom and the tint of the blur. The texts
            // have colours of their own.
            val colours = implementation!!.instructions.withIndex().filter { it.value.isColourCall(surfaceName) }
                .map { it.index }
            colours.forEach { replaceSurfaceColourAt(it) }
            // The cover under the blur, made clear: the modifier that marks it as what the blur shows.
            val haze = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC && methodReference?.definingClass == "Ldev/chrisbanes/haze/HazeKt;"
            }
            val modifier = getInstruction<OneRegisterInstruction>(haze + 1).registerA
            val firstColour = colours.firstOrNull()
                ?: throw PatchException("$SURFACES: the playlist header has no surface colour call any more")
            val composer = getInstruction<FiveRegisterInstruction>(firstColour).registerC
            // R8 may spill `composer` (v14) into a high register (e.g. v18) before HazeKt.a while building the
            // invoke-static/range arguments for ArtworkWithFallbackKt.b.
            val spilledComposer = (haze - 1 downTo maxOf(0, haze - 10)).firstNotNullOfOrNull { idx ->
                val inst = getInstruction(idx)
                if (inst.opcode == Opcode.MOVE_OBJECT_FROM16 && (inst as TwoRegisterInstruction).registerB == composer) {
                    inst.registerA
                } else {
                    null
                }
            }
            if (modifier <= 15 && composer <= 15) {
                addInstructions(
                    haze + 2,
                    """
                        invoke-static { v$modifier, v$composer }, $SURFACES->headerBackdrop(Landroidx/compose/ui/Modifier;Landroidx/compose/runtime/Composer;)Landroidx/compose/ui/Modifier;
                        move-result-object v$modifier
                    """,
                )
            } else {
                // First argument of HazeKt.a is dead right after the call and guaranteed <= 15.
                val tmpMod = getInstruction<FiveRegisterInstruction>(haze).registerC
                // invoke-static (35c) takes v0..v15 only: the composer must be low or spilled into a low register.
                if (composer <= 15) {
                    addInstructions(
                        haze + 2,
                        """
                            move-object/from16 v$tmpMod, v$modifier
                            invoke-static { v$tmpMod, v$composer }, $SURFACES->headerBackdrop(Landroidx/compose/ui/Modifier;Landroidx/compose/runtime/Composer;)Landroidx/compose/ui/Modifier;
                            move-result-object v$modifier
                        """,
                    )
                } else {
                    if (spilledComposer == null) {
                        // A bare "vnull" would only fail later, with a message about smali.
                        throw PatchException("$SURFACES: the composer v$composer is above v15 and no low register holds it")
                    }
                    // Find the range call right after HazeKt.a; its second arg register (v15) is overwritten from p0
                    // right before the call and is dead at haze + 2.
                    val tmpComp = (haze + 2 until minOf(implementation!!.instructions.size, haze + 40)).firstNotNullOf { idx ->
                        val inst = getInstruction(idx)
                        if (inst.opcode == Opcode.MOVE_OBJECT_FROM16) {
                            val reg = (inst as TwoRegisterInstruction).registerA
                            if (reg <= 15 && reg != tmpMod) reg else null
                        } else {
                            null
                        }
                    }
                    addInstructions(
                        haze + 2,
                        """
                            move-object/from16 v$tmpMod, v$modifier
                            move-object/from16 v$tmpComp, v$spilledComposer
                            invoke-static { v$tmpMod, v$tmpComp }, $SURFACES->headerBackdrop(Landroidx/compose/ui/Modifier;Landroidx/compose/runtime/Composer;)Landroidx/compose/ui/Modifier;
                            move-result-object v$modifier
                        """,
                    )
                }
            }
            // The blur over the header with its dark tint: left out over the wallpaper.
            val blur = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC && methodReference?.definingClass == "Ldev/chrisbanes/haze/HazeChildKt;"
            }
            val blurCall = getInstruction<FiveRegisterInstruction>(blur)
            val plain = blurCall.registerC
            val blurred = getInstruction<OneRegisterInstruction>(blur + 1).registerA
            if (blurred <= 15 && composer <= 15) {
                addInstructions(
                    blur + 2,
                    """
                        invoke-static { v$blurred, v$plain, v$composer }, $SURFACES->headerHaze(Landroidx/compose/ui/Modifier;Landroidx/compose/ui/Modifier;Landroidx/compose/runtime/Composer;)Landroidx/compose/ui/Modifier;
                        move-result-object v$blurred
                    """,
                )
            } else {
                if (composer > 15) {
                    throw PatchException("$SURFACES headerHaze: the composer v$composer is above v15")
                }
                // Third argument (HazeStyle) of HazeChildKt.a is dead right after the call and guaranteed <= 15.
                val tmp = blurCall.registerE
                addInstructions(
                    blur + 2,
                    """
                        move-object/from16 v$tmp, v$blurred
                        invoke-static { v$tmp, v$plain, v$composer }, $SURFACES->headerHaze(Landroidx/compose/ui/Modifier;Landroidx/compose/ui/Modifier;Landroidx/compose/runtime/Composer;)Landroidx/compose/ui/Modifier;
                        move-result-object v$blurred
                    """,
                )
            }
            // The fade into the screen's colour: a soft shade over the wallpaper.
            val fade = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC_RANGE && methodReference?.let {
                    it.definingClass == "Landroidx/compose/ui/graphics/Brush\$Companion;" && it.name.startsWith("verticalGradient")
                } == true
            }
            val brush = getInstruction<OneRegisterInstruction>(fade + 1).registerA
            if (brush <= 15 && composer <= 15) {
                addInstructions(
                    fade + 2,
                    """
                        invoke-static { v$brush, v$composer }, $SURFACES->headerShade(Ljava/lang/Object;Landroidx/compose/runtime/Composer;)Ljava/lang/Object;
                        move-result-object v$brush
                        check-cast v$brush, Landroidx/compose/ui/graphics/Brush;
                    """,
                )
            } else {
                if (composer > 15) {
                    throw PatchException("$SURFACES headerShade: the composer v$composer is above v15")
                }
                // v0/v1 are dead right after verticalGradient (immediately overwritten by BackgroundKt.background$default result).
                val tmp = if (composer != 0) 0 else 1
                addInstructions(
                    fade + 2,
                    """
                        move-object/from16 v$tmp, v$brush
                        invoke-static { v$tmp, v$composer }, $SURFACES->headerShade(Ljava/lang/Object;Landroidx/compose/runtime/Composer;)Ljava/lang/Object;
                        move-result-object v$brush
                        check-cast v$brush, Landroidx/compose/ui/graphics/Brush;
                    """,
                )
            }
        }
        blurredHeaderMethod.apply {
            // The first look at the address ("did it change?") comes right after the restart group starts, with the
            // group's composer: from there on the method works with the address the extension gives.
            val index = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_INTERFACE && methodReference?.let {
                    it.definingClass == "Landroidx/compose/runtime/Composer;" && it.returnType == "Z" &&
                        it.parameterTypes.map(CharSequence::toString) == listOf("Ljava/lang/Object;")
                } == true
            }
            val call = getInstruction<FiveRegisterInstruction>(index)
            addInstructions(
                index,
                """
                    invoke-static { v${call.registerD}, v${call.registerC} }, $SURFACES->headerPicture(Ljava/lang/String;Landroidx/compose/runtime/Composer;)Ljava/lang/String;
                    move-result-object v${call.registerD}
                """,
            )
        }
        // The band of the top bar over the wallpaper follows the style chosen in Appearance: its default colour comes
        // from the extension, and the fade or the glass goes under the bar through its modifier.
        var bands = 0
        var bars = 0
        firstClassDef(TOP_APP_BAR).methods.forEach { method ->
            method.findInstructionIndicesReversed { isColourCall(surfaceName) }.forEach { index ->
                val composer = method.getInstruction<FiveRegisterInstruction>(index).registerC
                method.replaceInstruction(
                    index,
                    "invoke-static { v$composer }, $SURFACES->topBarColour(Landroidx/compose/runtime/Composer;)J",
                )
                bands++
            }
            method.findInstructionIndicesReversed {
                opcode == Opcode.INVOKE_STATIC_RANGE && methodReference?.let {
                    it.definingClass == MATERIAL_APP_BAR && it.name == "b"
                } == true
            }.forEach { index ->
                val call = method.getInstruction<RegisterRangeInstruction>(index)
                val parameters = call.methodReference!!.parameterTypes.map(CharSequence::toString)
                val modifierAt = parameters.indexOf("Landroidx/compose/ui/Modifier;")
                if (modifierAt < 0) throw PatchException("$MATERIAL_APP_BAR b has no modifier any more")
                val register = call.startRegister + parameters.take(modifierAt).sumOf { if (it == "J" || it == "D") 2 else 1 }
                method.addInstructions(
                    index,
                    """
                        invoke-static/range { v$register .. v$register }, $SURFACES->topBarModifier(Landroidx/compose/ui/Modifier;)Landroidx/compose/ui/Modifier;
                        move-result-object v$register
                    """,
                )
                bars++
            }
        }
        if (bands == 0 || bars == 0) throw PatchException("$TOP_APP_BAR: band $bands, bars $bars")

        // A track that plays only as a preview (Go+) gets a highlight fill in the Compose cell's content: clear over a
        // wallpaper. The content is a lambda class made by the cell; its fill is the palette colour d.
        val cellContent = composeSmallTrackCellMethod.implementation!!.instructions.firstNotNullOf { instruction ->
            instruction.methodReference?.takeIf {
                it.name == "<init>" && it.parameterTypes.map(CharSequence::toString).take(CELL_CONTENT_PARAMETERS.size) == CELL_CONTENT_PARAMETERS
            }?.definingClass
        }
        var fills = 0
        firstClassDef(cellContent).methods.forEach { method ->
            method.findInstructionIndicesReversed { isColourCall("d") }.forEach { index ->
                val composer = method.getInstruction<FiveRegisterInstruction>(index).registerC
                method.replaceInstruction(
                    index,
                    "invoke-static { v$composer }, $SURFACES->previewCellFill(Landroidx/compose/runtime/Composer;)J",
                )
                fills++
            }
        }
        if (fills == 0) throw PatchException("The Compose track cell $cellContent has no highlight fill any more")

        // A highlighted track cell (a Go+ preview) reads its background from the extension: plain over a wallpaper.
        TRACK_CELL_STATES.forEach { type ->
            val constructors = firstClassDef(type).methods.filter { it.name == "<init>" }
            var found = false
            constructors.forEach { constructor ->
                constructor.findInstructionIndicesReversed {
                    opcode == Opcode.SGET && fieldReference?.name == "ripple_cell_highlight_drawable"
                }.forEach { index ->
                    val register = constructor.getInstruction<OneRegisterInstruction>(index).registerA
                    constructor.addInstructions(
                        index + 1,
                        """
                            invoke-static/range { v$register .. v$register }, $SURFACES->trackCellBackground(I)I
                            move-result v$register
                        """,
                    )
                    found = true
                }
            }
            if (!found) throw PatchException("$type does not pick ripple_cell_highlight_drawable any more")
        }

        // The content wall of the home screen lies on a backdrop of its own, a band over the wallpaper: its fill and
        // shadow take the transparent colour and its picture is left out.
        val backdrops = (listOf(CONTENT_WALL_BACKDROP) + classDefs.map { it.type }.filter { it.startsWith(SECTIONS_VIEW_HOLDERS) })
            .flatMap { type -> firstClassDef(type).methods.filter { it.drawsInnerShadow() } }
        if (backdrops.isEmpty()) throw PatchException("No content wall backdrop with an inner shadow any more")
        backdrops.forEach { method ->
            // The shade is a gradient SoundCloud makes from the screen's colour with alphas of its own: even a
            // transparent colour comes out dark, so it is not drawn at all.
            val colourAt = method.indexOfFirstInstructionOrThrow { isColourCall(surfaceName) }
            val surfaceComposer = method.getInstruction<FiveRegisterInstruction>(colourAt).registerC
            method.findInstructionIndicesReversed {
                opcode == Opcode.INVOKE_STATIC && methodReference?.let {
                    it.definingClass == "Landroidx/compose/ui/draw/DrawModifierKt;" && it.name == "drawWithContent"
                } == true
            }.forEach { index ->
                val call = method.getInstruction<FiveRegisterInstruction>(index)
                method.replaceInstruction(
                    index,
                    "invoke-static { v${call.registerC}, v${call.registerD}, v$surfaceComposer }, $SURFACES->backdropShade(" +
                        "Landroidx/compose/ui/Modifier;Lkotlin/jvm/functions/Function1;Landroidx/compose/runtime/Composer;)" +
                        "Landroidx/compose/ui/Modifier;",
                )
            }
            if (method.replaceSurfaceColours(surfaceName) == 0) throw PatchException("${method.definingClass} has no surface colour")
            method.findInstructionIndicesReversed {
                opcode == Opcode.INVOKE_STATIC_RANGE && methodReference?.let { it.definingClass == ASYNC_IMAGE && it.name == "b" } == true
            }.forEach { index ->
                val call = method.getInstruction<RegisterRangeInstruction>(index)
                val parameters = call.methodReference!!.parameterTypes.map(CharSequence::toString)
                val composerAt = parameters.indexOf("Landroidx/compose/runtime/Composer;")
                if (composerAt < 0) throw PatchException("$ASYNC_IMAGE b has no composer any more")
                val model = call.startRegister
                val composer = call.startRegister + parameters.take(composerAt).sumOf { if (it == "J" || it == "D") 2 else 1 }
                if (model > 15 || composer > 15) throw PatchException("$ASYNC_IMAGE b in ${method.definingClass}: registers out of reach")
                method.addInstructions(
                    index,
                    """
                        invoke-static { v$model, v$composer }, $SURFACES->backdropPicture(Ljava/lang/Object;Landroidx/compose/runtime/Composer;)Ljava/lang/Object;
                        move-result-object v$model
                    """,
                )
            }
        }
        // The item a list shows while it loads (the search spinner), when it is empty or failed: made long after the
        // screen, inside the list, it filled the whole list in the surface colour. Taken off as it is made.
        emptyItemCreateMethod.apply {
            val inflate = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.let {
                    it.definingClass == "Landroid/view/LayoutInflater;" && it.name == "inflate"
                } == true
            }
            val item = getInstruction<OneRegisterInstruction>(inflate + 1).registerA
            val parent = getInstruction<FiveRegisterInstruction>(inflate).registerE
            addInstruction(inflate + 2,
                "invoke-static { v$item, v$parent }, $SURFACES->onEmptyItem(Landroid/view/View;Landroid/view/ViewGroup;)V")
        }
        SURFACE_BANDS.forEach { type ->
            val replaced = firstClassDef(type).methods.sumOf { it.replaceSurfaceColours(surfaceName) }
            if (replaced == 0) throw PatchException("$type has no surface colour any more")
        }

        // Fan Leaderboard card container (opaque ExtendedPalette.e) and its "Top / First" PillTabRow (solid Color.Black).
        listOf(
            "Lcom/soundcloud/android/topfans/ui/FansLeaderboardFanViewKt;",
            "Lcom/soundcloud/android/topfans/ui/FansLeaderboardArtistViewKt;",
        ).forEach { type ->
            val replaced = firstClassDef(type).methods.sumOf { method ->
                val indices = method.findInstructionIndicesReversed {
                    opcode == Opcode.INVOKE_STATIC && methodReference?.let {
                        it.definingClass == "Lcom/soundcloud/android/ui/components/compose/ExtendedPalette;" &&
                            it.name == "e" && it.returnType == "J"
                    } == true
                }
                indices.forEach { index ->
                    val composer = method.getInstruction<FiveRegisterInstruction>(index).registerC
                    method.replaceInstruction(
                        index,
                        "invoke-static { v$composer }, $SURFACES->cardSurface(Landroidx/compose/runtime/Composer;)J",
                    )
                }
                indices.size
            }
            if (replaced == 0) throw PatchException("$type has no ExtendedPalette.e card surface any more")
        }

        val pillTrackReplaced = firstClassDef("Lcom/soundcloud/android/ui/components/compose/tabs/PillTabRowKt;").methods.sumOf { method ->
            val indices = method.findInstructionIndicesReversed {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.let {
                    it.definingClass == "Landroidx/compose/ui/graphics/Color\$Companion;" &&
                        it.name == "getBlack-0d7_KjU" && it.returnType == "J"
                } == true
            }
            indices.forEach { index ->
                method.replaceInstruction(index, "invoke-static {}, $SURFACES->pillTabTrackColour()J")
            }
            indices.size
        }
        if (pillTrackReplaced == 0) throw PatchException("PillTabRowKt has no Color.Black track fill any more")

        // User Profile screen's top bar computes Colors.j(composer).copy(alpha = scrollProgress) and passes it to
        // TopAppBarKt.c, bypassing TopAppBarKt's default colour hook. Zeroing scrollProgress over a wallpaper removes
        // the dark top band while keeping the list cleanly below it.
        var profileBars = 0
        firstClassDef("Lcom/soundcloud/android/profile/ProfileScreenKt;").methods.forEach { method ->
            method.findInstructionIndicesReversed { isColourCall(surfaceName) }.forEach { colourIdx ->
                val composer = method.getInstruction<FiveRegisterInstruction>(colourIdx).registerC
                val copyIdx = (colourIdx + 1 until minOf(colourIdx + 20, method.implementation!!.instructions.size))
                    .firstOrNull { idx ->
                        val insn = method.getInstruction(idx)
                        insn.opcode == Opcode.INVOKE_STATIC_RANGE && insn.methodReference?.let {
                            it.definingClass == "Landroidx/compose/ui/graphics/Color;" && it.name.startsWith("copy-")
                        } == true
                    } ?: return@forEach
                val copyCall = method.getInstruction<RegisterRangeInstruction>(copyIdx)
                // copy-wmQWz5c$default(J color, F alpha, F red, F green, F blue, I mask, Object) -> alpha is at +2.
                val alphaReg = copyCall.startRegister + 2
                if (alphaReg <= 15 && composer <= 15) {
                    method.addInstructions(
                        copyIdx,
                        """
                            invoke-static { v$alphaReg, v$composer }, $SURFACES->profileTopBarAlpha(FLandroidx/compose/runtime/Composer;)F
                            move-result v$alphaReg
                        """,
                    )
                } else {
                    // Range call uses high registers (>15); intercept the low register just before move/from16 copies it.
                    val moveIdx = (copyIdx - 1 downTo colourIdx + 1).firstOrNull { idx ->
                        val insn = method.getInstruction(idx)
                        insn.opcode == Opcode.MOVE_FROM16 &&
                            (insn as com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction).registerA == alphaReg
                    } ?: throw PatchException("ProfileScreenKt: cannot reach alpha register v$alphaReg")
                    val lowAlpha = (method.getInstruction(moveIdx) as com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction).registerB
                    method.addInstructions(
                        moveIdx,
                        """
                            invoke-static { v$lowAlpha, v$composer }, $SURFACES->profileTopBarAlpha(FLandroidx/compose/runtime/Composer;)F
                            move-result v$lowAlpha
                        """,
                    )
                }
                profileBars++
            }
        }
        if (profileBars == 0) throw PatchException("ProfileScreenKt has no top bar Colors.j.copy any more")
    }
}
