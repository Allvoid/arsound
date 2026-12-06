package app.arsound.patches.soundcloud.download

import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.fieldReference
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction

private const val DOWNLOADS_PACKAGE = "Lcom/soundcloud/android/features/library/downloadsv2/"
private const val VIEW_MODEL = "${DOWNLOADS_PACKAGE}DownloadsV2ViewModel"
private const val UI_STATE = "${DOWNLOADS_PACKAGE}model/DownloadsV2UiState"
private const val STATE_FLOW = "Lkotlinx/coroutines/flow/MutableStateFlow;"

private val BytecodePatchContext.downloadsIntentMethod by gettingFirstMethodDeclaratively {
    definingClass("$VIEW_MODEL;")
    parameterTypes("$VIEW_MODEL\$Intent;")
}

private val BytecodePatchContext.downloadsContentUpdateMethod by gettingFirstMethodDeclaratively {
    definingClass("$VIEW_MODEL\$updateContent\$2;")
    name("invokeSuspend")
}

/** Publishes the Downloads search text immediately while the existing flow filters the list. */
internal val downloadsSearchPatch = bytecodePatch {
    apply {
        val (stateField, copyState) = downloadsContentUpdateMethod.run {
            val stateRead = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET_OBJECT && fieldReference?.let {
                    it.definingClass == "$VIEW_MODEL;" && it.type == STATE_FLOW
                } == true
            }
            val copy = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC_RANGE && methodReference?.definingClass == "$UI_STATE;"
            }
            // The async result updates the list and filters, preserving the text already in UI state.
            val call = getInstruction<RegisterRangeInstruction>(copy)
            val mask = call.startRegister + call.registerCount - 1
            val copyState = getInstruction(copy).methodReference.toString()
            addInstructions(copy, "or-int/lit8 v$mask, v$mask, 0x1")
            getInstruction(stateRead).fieldReference.toString() to copyState
        }

        downloadsIntentMethod.apply {
            val queryRead = indexOfFirstInstructionOrThrow {
                opcode == Opcode.IGET_OBJECT && fieldReference?.definingClass ==
                    "$VIEW_MODEL\$Intent\$SearchQueryChanged;"
            }
            val viewModel = getInstruction<TwoRegisterInstruction>(queryRead + 1).registerB
            val query = getInstruction<TwoRegisterInstruction>(queryRead).registerA
            // The search branch uses only the ViewModel and query registers before sending the query and returning.
            // Compose needs the new value in the next frame, even when filtering the list takes longer.
            addInstructions(
                queryRead + 1,
                """
                    iget-object v11, v$viewModel, $stateField
                    :copy_query
                    invoke-interface {v11}, $STATE_FLOW->getValue()Ljava/lang/Object;
                    move-result-object v12
                    move-object v2, v12
                    check-cast v2, $UI_STATE;
                    move-object v3, v$query
                    const/4 v4, 0x0
                    const/4 v5, 0x0
                    const/4 v6, 0x0
                    const/4 v7, 0x0
                    const/4 v8, 0x0
                    const/4 v9, 0x0
                    const/16 v10, 0x7e
                    invoke-static/range {v2 .. v10}, $copyState
                    move-result-object v2
                    invoke-interface {v11, v12, v2}, $STATE_FLOW->c(Ljava/lang/Object;Ljava/lang/Object;)Z
                    move-result v2
                    if-eqz v2, :copy_query
                """,
            )
        }
    }
}
