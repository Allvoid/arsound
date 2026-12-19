package app.arsound.patches.soundcloud.misc.theme

import app.arsound.util.registersUsed
import app.revanced.com.android.tools.smali.dexlib2.mutable.MutableMethod
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.patch.PatchException
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction

private const val THEME = "Lapp/revanced/extension/soundcloud/theme/ArsoundTheme;"

/** The library switched to Compose. Use the row's stable test tag, independent of the language of its title. */
internal fun MutableMethod.addLibraryRowIcons() {
    val code = implementation!!.instructions.toList()
    val rows = code.indices.filter {
        code[it].opcode == Opcode.INVOKE_STATIC_RANGE && code[it].methodReference?.definingClass ==
            "Lcom/soundcloud/android/ui/components/compose/actionlists/ActionListItemKt;"
    }
    if (rows.size != 3) throw PatchException("Expected download, collection and regular library rows")
    for (row in rows.reversed()) {
        val call = code[row] as RegisterRangeInstruction
        val params = call.methodReference!!.parameterTypes.map { it.toString() }
        if (call.registerCount != 14 || params[5] != "Ljava/lang/Integer;" || params.last() != "I") {
            throw PatchException("Unexpected ActionListItem arguments")
        }
        val icon = call.startRegister + 5
        val mask = call.startRegister + call.registerCount - 1
        val tag = (row - 1 downTo 0).first { code[it].methodReference?.name == "testTag" }
        val label = (code[tag] as FiveRegisterInstruction).registerD
        // Hold the tag in the mask register until the arguments are ready. The only other use of
        // this register before the call must be the constant we relocate below.
        val init = (tag until row).single { mask in code[it].registersUsed }
        if (code[init].opcode != Opcode.CONST_16 || (code[init] as OneRegisterInstruction).registerA != mask) {
            throw PatchException("Library row mask is not a constant")
        }
        val defaults = (code[init] as NarrowLiteralInstruction).narrowLiteral
        if (defaults and 0x20 == 0) throw PatchException("Library row already has a leading icon")
        addInstructions(
            row,
            """
                invoke-static/range { v$mask .. v$mask }, $THEME->libraryRowIcon(Ljava/lang/String;)Ljava/lang/Integer;
                move-result-object v$icon
                const/16 v$mask, ${defaults and 0x20.inv()}
            """,
        )
        replaceInstruction(init, "nop")
        addInstructions(tag, "move-object/from16 v$mask, v$label")
    }
}
