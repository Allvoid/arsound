package app.arsound.patches.soundcloud.player

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.hooks.GuardExit
import app.arsound.patches.soundcloud.misc.hooks.insertGuard
import app.arsound.util.findFreeRegister
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.arsound.util.p0Register
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.ExternalLabel
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.addInstructionsWithLabels
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.instructions
import app.revanced.patcher.method
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import app.revanced.patcher.string
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

private const val SWIPE_GUARD_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/player/TrackSwipeGuard;"

private const val TRACK_PLAYER_PRESENTER =
    "Lcom/soundcloud/android/playback/visual/ui/TrackPlayerPresenter;"

private const val TRACK_PLAYER_PAGER_PRESENTER =
    "Lcom/soundcloud/android/playback/visual/ui/TrackPlayerPagerPresenter;"

private val BytecodePatchContext.scrollToPage by gettingFirstMethodDeclaratively {
    definingClass("Landroidx/viewpager/widget/ViewPager;")
    name("x")
    parameterTypes("I", "I", "Z", "Z")
    returnType("V")
}

private val BytecodePatchContext.pagerScrollStateMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/playback/ui/PlayerPagerScrollListener;")
    parameterTypes("I")
    returnType("V")
    instructions(
        method { definingClass == "Lio/reactivex/rxjava3/subjects/ReplaySubject;" && name == "onNext" },
    )
}

private val BytecodePatchContext.setFullQueueMethod by gettingFirstMethodDeclaratively {
    definingClass(TRACK_PLAYER_PRESENTER)
    parameterTypes()
    returnType("V")
    instructions(
        string("SetFullQueue should be called on main thread"),
    )
}

private val BytecodePatchContext.syncPagerToCurrentTrackMethod by gettingFirstMethodDeclaratively {
    definingClass(TRACK_PLAYER_PRESENTER)
    name("d")
    parameterTypes()
    returnType("V")
    instructions(
        method { definingClass == "Lcom/soundcloud/android/foundation/playqueue/PlayQueueItemKt;" && name == "indexOfUnique" },
    )
}

private val BytecodePatchContext.changeTracksHandleMessageMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/playback/visual/ui/TrackPlayerPresenter\$ChangeTracksHandler;")
    name("handleMessage")
    parameterTypes("Landroid/os/Message;")
    returnType("V")
}

private val BytecodePatchContext.trackSwipeDebounceMethod by gettingFirstMethodDeclaratively {
    name("accept")
    parameterTypes("Ljava/lang/Object;")
    returnType("V")
    instructions(
        method { definingClass == TRACK_PLAYER_PRESENTER && returnType == "Lcom/soundcloud/android/foundation/playqueue/PlayQueueItem;" },
        method { definingClass == "Landroid/os/Handler;" && name == "sendEmptyMessageDelayed" },
    )
}

// PlayerPagerScrollListener commits the selection only when ViewPager becomes idle, and SoundCloud then waits
// another 350 ms in ChangeTracksHandler while PlayQueueEvent/CurrentPlayQueueItemEvent snap the pager back (#217).
// Shorten the settle and debounce, defer ChangeTracksHandler while dragging, and keep queue/item updates from
// snapping the pager back during active or pending swipes.
val trackSwipePatch = bytecodePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))
    apply {
        scrollToPage.apply {
            val insns = implementation!!.instructions.toList()
            val index = insns.indexOfFirst { it.methodReference?.name == "startScroll" }
            val call = insns.getOrNull(index) as? RegisterRangeInstruction
            if (call == null || call.startRegister != 3 || call.registerCount != 6) {
                throw PatchException("Unexpected ViewPager scroller registers")
            }
            // v8 is the duration. The scratch register is written before it is read from here on,
            // so clobbering it is safe; the registers of the call itself are never chosen.
            val scratch = findFreeRegister(index, *IntArray(call.registerCount) { call.startRegister + it })
            // instance-of (22c) and if-le (22t) use four bits per register.
            if (p0Register > 0xF || scratch > 0xF) {
                throw PatchException("ViewPager scroller registers do not fit the short form")
            }
            addInstructionsWithLabels(
                index,
                """
                    instance-of v$scratch, p0, Lcom/soundcloud/android/player/ui/PlayerTrackPager;
                    if-eqz v$scratch, :scroll
                    const/16 v$scratch, 0x64
                    if-le v8, v$scratch, :scroll
                    move/16 v8, v$scratch
                """,
                ExternalLabel("scroll", insns[index]),
            )
        }

        val resumedField = changeTracksHandleMessageMethod.run {
            val readIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET_BOOLEAN &&
                    ((this as ReferenceInstruction).reference as? FieldReference)?.definingClass == TRACK_PLAYER_PRESENTER
            }
            (getInstruction<ReferenceInstruction>(readIndex).reference as FieldReference).name
        }
        if (resumedField != "r") {
            throw PatchException("TrackPlayerPresenter resumed field renamed from r to $resumedField")
        }

        pagerScrollStateMethod.addInstruction(
            0,
            "invoke-static { p0, p1 }, $SWIPE_GUARD_DESCRIPTOR->onScrollStateChanged(Ljava/lang/Object;I)V",
        )

        syncPagerToCurrentTrackMethod.apply {
            val setCurrentItemIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    methodReference?.let {
                        it.definingClass == "Landroidx/viewpager/widget/ViewPager;" &&
                            it.name == "y" &&
                            it.parameterTypes.map(CharSequence::toString) == listOf("I", "I", "Z", "Z")
                    } == true
            }
            val smoothReg = getInstruction<FiveRegisterInstruction>(setCurrentItemIndex).registerF
            if (smoothReg > 0xF) {
                throw PatchException("TrackPlayerPresenter.d smoothScroll register v$smoothReg exceeds 4-bit range")
            }
            // Add after-call first, then before-call, then entry guard so earlier indices remain valid.
            addInstruction(
                setCurrentItemIndex + 1,
                "invoke-static {}, $SWIPE_GUARD_DESCRIPTOR->finishProgrammaticSync()V",
            )
            addInstructions(
                setCurrentItemIndex,
                """
                    invoke-static { v$smoothReg }, $SWIPE_GUARD_DESCRIPTOR->prepareProgrammaticSync(Z)Z
                    move-result v$smoothReg
                """,
            )
            insertGuard(
                prelude = "iget-boolean v0, p0, $TRACK_PLAYER_PRESENTER->$resumedField:Z",
                call = "invoke-static { p0, v0 }, $SWIPE_GUARD_DESCRIPTOR->shouldSkipPagerSync(Ljava/lang/Object;Z)Z",
                exit = GuardExit.ReturnVoid,
            )
        }

        setFullQueueMethod.apply {
            val targetIndexPut = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IPUT &&
                    ((this as ReferenceInstruction).reference as? FieldReference)?.let {
                        it.definingClass == TRACK_PLAYER_PAGER_PRESENTER && it.type == "I"
                    } == true
            }
            val listPut = getInstruction(targetIndexPut + 1)
            val listField = (listPut as? ReferenceInstruction)?.reference as? FieldReference
            if (listPut.opcode != Opcode.IPUT_OBJECT ||
                listField?.definingClass != TRACK_PLAYER_PAGER_PRESENTER ||
                listField.type != "Ljava/util/List;"
            ) {
                throw PatchException("Unexpected TrackPlayerPagerPresenter fields in SetFullQueue")
            }
            val indexInsn = getInstruction<TwoRegisterInstruction>(targetIndexPut)
            val listInsn = listPut as TwoRegisterInstruction
            val indexReg = indexInsn.registerA
            val pagerPresenterReg = indexInsn.registerB
            val newListReg = listInsn.registerA
            if (p0Register > 0xF || pagerPresenterReg > 0xF || newListReg > 0xF || indexReg > 0xF) {
                throw PatchException("SetFullQueue registers do not fit invoke-static")
            }
            addInstructions(
                targetIndexPut,
                """
                    invoke-static { p0, v$pagerPresenterReg, v$newListReg, v$indexReg }, $SWIPE_GUARD_DESCRIPTOR->targetIndexForQueueUpdate(Ljava/lang/Object;Ljava/lang/Object;Ljava/util/List;I)I
                    move-result v$indexReg
                """,
            )
        }

        changeTracksHandleMessageMethod.apply {
            // .locals 0: p0 (v0) is read immediately, while p1 (Message) is unused and overwritten before read.
            if (implementation!!.registerCount < 2) {
                throw PatchException("Unexpected register count in ChangeTracksHandler.handleMessage")
            }
            addInstructionsWithLabels(
                0,
                """
                    invoke-static { p0 }, $SWIPE_GUARD_DESCRIPTOR->deferIfScrolling(Landroid/os/Handler;)Z
                    move-result p1
                    if-eqz p1, :original
                    return-void
                """,
                ExternalLabel("original", getInstruction(0)),
            )
        }

        trackSwipeDebounceMethod.apply {
            val sendIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    methodReference?.definingClass == "Landroid/os/Handler;" &&
                    methodReference?.name == "sendEmptyMessageDelayed"
            }
            val delayConstIndex = (sendIndex - 1 downTo maxOf(0, sendIndex - 4)).firstOrNull { i ->
                val insn = getInstruction(i)
                insn.opcode == Opcode.CONST_WIDE_16 && (insn as WideLiteralInstruction).wideLiteral == 0x15eL
            } ?: throw PatchException("350 ms ChangeTracksHandler delay not found before sendEmptyMessageDelayed")
            val delayReg = getInstruction<OneRegisterInstruction>(delayConstIndex).registerA
            // Reduce the post-settle debounce from 350 ms (0x15e) to 80 ms (0x50).
            replaceInstruction(delayConstIndex, "const-wide/16 v$delayReg, 0x50")
        }
    }
}
