package app.arsound.patches.soundcloud.misc.account

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.extension.sharedExtensionPatch
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.fieldReference
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.instructions
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.firstClassDef
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.instructions
import app.revanced.patcher.method
import app.revanced.patcher.name
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val SIGN_IN_ACCOUNT = "Lapp/revanced/extension/soundcloud/login/SignInAccount;"
private const val ACCOUNT_MANAGER = "Landroid/accounts/AccountManager;"
private const val CONTENT_RESOLVER = "Landroid/content/ContentResolver;"
private const val SC_ACCOUNT_MANAGER = "Lcom/soundcloud/android/onboardingaccounts/ScAccountManager;"
private const val ACCOUNT_OPERATIONS = "Lcom/soundcloud/android/onboardingaccounts/AccountOperations;"
private const val SESSION_TERMINATOR = "Lcom/soundcloud/android/listeners/navigation/DefaultSessionTerminator;"

/** SoundCloud's sign-in: puts the account it got a token for into Android's account manager. */
private val BytecodePatchContext.addAccountMethod by gettingFirstMethodDeclaratively {
    definingClass(ACCOUNT_OPERATIONS)
    returnType("Z")
    instructions(
        method { definingClass == ACCOUNT_MANAGER && name == "addAccountExplicitly" },
    )
}

/** SoundCloud's {@code AccountOperations} constructor, so fallback logout can reach {@code UserDataPurger}. */
private val BytecodePatchContext.accountOperationsConstructor by gettingFirstMethodDeclaratively {
    definingClass(ACCOUNT_OPERATIONS)
    name("<init>")
}

private val ACCOUNT_MANAGER_WRAPPERS = mapOf(
    "getAccountsByType(Ljava/lang/String;)[Landroid/accounts/Account;" to
        "getAccountsByType(${ACCOUNT_MANAGER}Ljava/lang/String;)[Landroid/accounts/Account;",
    "setUserData(Landroid/accounts/Account;Ljava/lang/String;Ljava/lang/String;)V" to
        "setUserData(${ACCOUNT_MANAGER}Landroid/accounts/Account;Ljava/lang/String;Ljava/lang/String;)V",
    "getUserData(Landroid/accounts/Account;Ljava/lang/String;)Ljava/lang/String;" to
        "getUserData(${ACCOUNT_MANAGER}Landroid/accounts/Account;Ljava/lang/String;)Ljava/lang/String;",
    "setAuthToken(Landroid/accounts/Account;Ljava/lang/String;Ljava/lang/String;)V" to
        "setAuthToken(${ACCOUNT_MANAGER}Landroid/accounts/Account;Ljava/lang/String;Ljava/lang/String;)V",
    "peekAuthToken(Landroid/accounts/Account;Ljava/lang/String;)Ljava/lang/String;" to
        "peekAuthToken(${ACCOUNT_MANAGER}Landroid/accounts/Account;Ljava/lang/String;)Ljava/lang/String;",
    "removeAccountExplicitly(Landroid/accounts/Account;)Z" to
        "removeAccountExplicitly(${ACCOUNT_MANAGER}Landroid/accounts/Account;)Z",
    "removeAccount(Landroid/accounts/Account;Landroid/accounts/AccountManagerCallback;Landroid/os/Handler;)Landroid/accounts/AccountManagerFuture;" to
        "removeAccount(${ACCOUNT_MANAGER}Landroid/accounts/Account;Landroid/accounts/AccountManagerCallback;Landroid/os/Handler;)Landroid/accounts/AccountManagerFuture;",
)

private val SYNC_WRAPPERS = setOf(
    "setIsSyncable(Landroid/accounts/Account;Ljava/lang/String;I)V",
    "setSyncAutomatically(Landroid/accounts/Account;Ljava/lang/String;Z)V",
    "addPeriodicSync(Landroid/accounts/Account;Ljava/lang/String;Landroid/os/Bundle;J)V",
)

private fun MethodReference.signature(): String =
    "$name(${parameterTypes.joinToString("")})$returnType"

private fun invokeStaticLike(instruction: Instruction, target: String): String = when (instruction) {
    is FiveRegisterInstruction -> {
        val regs = listOf(
            instruction.registerC,
            instruction.registerD,
            instruction.registerE,
            instruction.registerF,
            instruction.registerG,
        ).take(instruction.registerCount).joinToString(", ") { "v$it" }
        "invoke-static { $regs }, $target"
    }
    is RegisterRangeInstruction -> {
        val start = instruction.startRegister
        val end = start + instruction.registerCount - 1
        "invoke-static/range { v$start .. v$end }, $target"
    }
    else -> error("Unexpected invoke instruction ${instruction.opcode}")
}

/**
 * An account Android refuses at sign-in: SoundCloud's `addAccountExplicitly` goes through `login.SignInAccount`, which
 * tries other names when Android keeps a hidden account under the usual one, and if Android refuses every name (such as
 * on Xiaomi HyperOS / MIUI or >100 accounts), stores the account in Arsound's private `FallbackAccountStore` and routes
 * SoundCloud's `AccountManager` operations through `SignInAccount` so sign-in and session persistence succeed anyway.
 * Part of the "Arsound" patch, not shown on its own.
 */
val signInAccountPatch = bytecodePatch {
    dependsOn(sharedExtensionPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        // Remember AccountOperations so removing a fallback account can still trigger UserDataPurger.
        accountOperationsConstructor.apply {
            val retIndex = indexOfFirstInstructionOrThrow { opcode == Opcode.RETURN_VOID }
            addInstruction(
                retIndex,
                "invoke-static/range { p0 .. p0 }, $SIGN_IN_ACCOUNT->onAccountOperationsCreated(Ljava/lang/Object;)V",
            )
        }

        addAccountMethod.apply {
            val add = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.let {
                    it.definingClass == ACCOUNT_MANAGER && it.name == "addAccountExplicitly"
                } == true
            }
            val call = getInstruction<FiveRegisterInstruction>(add)
            val result = getInstruction(add + 1)
            check(result.opcode == Opcode.MOVE_RESULT) { "The sign-in does not read the answer of addAccountExplicitly" }
            val added = (result as OneRegisterInstruction).registerA
            val manager = call.registerC
            val account = call.registerD
            val password = call.registerE
            val extras = call.registerF

            // The account register takes the account that went in (another name, fallback, or null): SoundCloud
            // goes on with it, sets its user data and token, and on null clears it itself.
            replaceInstruction(
                add,
                "invoke-static { v$manager, v$account, v$password, v$extras }, $SIGN_IN_ACCOUNT->add(" +
                    "${ACCOUNT_MANAGER}Landroid/accounts/Account;Ljava/lang/String;Landroid/os/Bundle;)" +
                    "Landroid/accounts/Account;",
            )
            replaceInstruction(add + 1, "move-result-object v$account")
            addInstructions(
                add + 2,
                """
                    invoke-static { v$account }, $SIGN_IN_ACCOUNT->added(Ljava/lang/Object;)Z
                    move-result v$added
                """,
            )

            // Guard ContentResolver sync calls so Android's SyncManager is not called for a local fallback account.
            instructions.withIndex().forEach { (idx, insn) ->
                if (insn.opcode == Opcode.INVOKE_STATIC || insn.opcode == Opcode.INVOKE_STATIC_RANGE) {
                    val ref = insn.methodReference ?: return@forEach
                    if (ref.definingClass == CONTENT_RESOLVER) {
                        val sig = ref.signature()
                        if (sig in SYNC_WRAPPERS) {
                            replaceInstruction(idx, invokeStaticLike(insn, "$SIGN_IN_ACCOUNT->$sig"))
                        }
                    }
                }
            }
        }

        // Route all SoundCloud AccountManager reads, writes and removals through SignInAccount so fallback accounts
        // work transparently everywhere (including obfuscated lambdas that read ScAccountManager.a).
        var redirected = 0
        val targets = mutableListOf<Pair<String, Triple<String, List<CharSequence>, String>>>()
        for (classDef in classDefs) {
            val inAccountPackage = classDef.type.startsWith("Lcom/soundcloud/android/onboardingaccounts/") ||
                classDef.type == SESSION_TERMINATOR
            for (methodDef in classDef.methods) {
                val impl = methodDef.implementation ?: continue
                val insns = impl.instructions
                val touchesAccountManager = insns.any {
                    (it.opcode == Opcode.INVOKE_VIRTUAL || it.opcode == Opcode.INVOKE_VIRTUAL_RANGE) &&
                        it.methodReference?.definingClass == ACCOUNT_MANAGER &&
                        it.methodReference?.signature() in ACCOUNT_MANAGER_WRAPPERS
                }
                if (!touchesAccountManager) continue
                val readsScAccountManager = inAccountPackage || insns.any {
                    it.fieldReference?.let { f ->
                        f.definingClass == SC_ACCOUNT_MANAGER && f.type == ACCOUNT_MANAGER
                    } == true
                }
                if (!readsScAccountManager) continue
                targets.add(classDef.type to Triple(methodDef.name, methodDef.parameterTypes.toList(), methodDef.returnType))
            }
        }
        for ((classType, sig) in targets) {
            val (mName, mParams, mRet) = sig
            val mutableMethod = firstClassDef(classType).methods.first {
                it.name == mName &&
                    it.parameterTypes == mParams &&
                    it.returnType == mRet
            }
            mutableMethod.instructions.withIndex().forEach { (idx, insn) ->
                if (insn.opcode == Opcode.INVOKE_VIRTUAL || insn.opcode == Opcode.INVOKE_VIRTUAL_RANGE) {
                    val ref = insn.methodReference ?: return@forEach
                    if (ref.definingClass != ACCOUNT_MANAGER) return@forEach
                    val wrapper = ACCOUNT_MANAGER_WRAPPERS[ref.signature()] ?: return@forEach
                    mutableMethod.replaceInstruction(idx, invokeStaticLike(insn, "$SIGN_IN_ACCOUNT->$wrapper"))
                    redirected++
                }
            }
        }
        check(redirected >= 14) { "Expected at least 14 AccountManager calls redirected, found $redirected" }
    }
}
