package app.arsound.patches.soundcloud.player

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.util.findFreeRegister
import app.arsound.util.p0Register
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.ExternalLabel
import app.revanced.patcher.extensions.addInstructionsWithLabels
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction

private val BytecodePatchContext.scrollToPage by gettingFirstMethodDeclaratively {
    definingClass("Landroidx/viewpager/widget/ViewPager;")
    name("x")
    parameterTypes("I", "I", "Z", "Z")
    returnType("V")
}

// PlayerPagerScrollListener commits the selection only when ViewPager becomes idle.
// Keep that ordering and the native velocity calculation, but shorten the final settle.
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
            // instance-of and if-le address registers in one byte: no silent truncation.
            if (p0Register > 0xFF || scratch > 0xFF) {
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
    }
}
