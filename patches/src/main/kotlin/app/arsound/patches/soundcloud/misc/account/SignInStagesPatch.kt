package app.arsound.patches.soundcloud.misc.account

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.extension.sharedExtensionPatch
import app.arsound.patches.soundcloud.misc.manifest.getOrCreateElement
import app.arsound.util.indexOfFirstInstructionOrThrow
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.methodReference
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.patch.resourcePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val SIGN_IN_STAGES = "Lapp/revanced/extension/soundcloud/login/SignInStages;"
private const val WEB_AUTH_RESULT = "Lcom/soundcloud/android/onboarding/auth/AuthenticationViewModel\$WebAuthResult;"
private const val CONTINUATION_IMPL = "Lkotlin/coroutines/jvm/internal/ContinuationImpl;"

/**
 * The method of SoundCloud's sign-in that takes the answer of the browser (a token, a refused sign-in, no network) and
 * acts on it. Found by the shape of that answer: its name is one letter and changes between versions.
 */
private val BytecodePatchContext.webAuthResultMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/onboarding/auth/AuthenticationViewModel;")
    parameterTypes(WEB_AUTH_RESULT, CONTINUATION_IMPL)
    returnType("Ljava/lang/Object;")
}

/** The sign-in screen being opened by the address the sign-in page returns to. */
private val BytecodePatchContext.authNewIntentMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/onboarding/auth/AuthenticationActivity;")
    name("onNewIntent")
    parameterTypes("Landroid/content/Intent;")
}

/** The sign-in screen coming back (from the browser, or from anywhere). */
private val BytecodePatchContext.authenticationResumeMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/onboarding/auth/AuthenticationActivity;")
    name("onResume")
    parameterTypes()
    returnType("V")
}

/** Opens a custom tab for an address: here the browser package and the address are both at hand. */
private val BytecodePatchContext.customTabOpenMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/listeners/navigation/RealNavigationResolver;")
    name("z")
    parameterTypes("Lcom/soundcloud/android/navigation/NavigationLinks;", "Landroid/net/Uri;")
    returnType("Lio/reactivex/rxjava3/internal/operators/single/SingleDoOnSuccess;")
}

/**
 * Lets the sign-in help see whether the official SoundCloud is installed (`login/SignInHelp.java`): from Android 11 an
 * app sees another one only when its manifest names it, and SoundCloud's manifest has no `queries` at all, so the
 * check always answered "not installed". The package rename leaves a `queries` entry alone.
 */
private val officialSoundCloudVisibilityPatch = resourcePatch {
    apply {
        document("AndroidManifest.xml").use { document ->
            document.getOrCreateElement("manifest", "queries").appendChild(
                document.createElement("package").apply {
                    setAttribute("android:name", "com.soundcloud.android")
                },
            )
        }
    }
}

/**
 * The stages of a sign-in in the log (the plan of 23.11.2026, tickets #120, #119 and #104): the app was opened by the
 * browser's answer, and SoundCloud's answer was a token, a refused sign-in or no network, with the name of SoundCloud's
 * own error when it has one. A report of "could not sign in" then says where it stopped instead of showing only the
 * dialog. No code, token or address of the user is written: see `login/SignInStages.java`.
 * Part of the "Arsound" patch, not shown on its own.
 */
val signInStagesPatch = bytecodePatch {
    dependsOn(sharedExtensionPatch, officialSoundCloudVisibilityPatch)

    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        webAuthResultMethod.apply {
            addInstructions(
                0,
                """
                    invoke-static/range { p1 .. p1 }, $SIGN_IN_STAGES->onWebAuthResult(Ljava/lang/Object;)V
                """,
            )
        }
        authNewIntentMethod.apply {
            addInstructions(
                0,
                """
                    invoke-static/range { p1 .. p1 }, $SIGN_IN_STAGES->onAuthIntent(Landroid/content/Intent;)V
                """,
            )
        }
        authenticationResumeMethod.addInstructions(
            0,
            "invoke-static {}, $SIGN_IN_STAGES->onAuthenticationResumed()V",
        )
        customTabOpenMethod.apply {
            // vN = CustomTabsHelper.a() (the browser package), p2 = the address it opens.
            val packageIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL && methodReference?.name == "a" &&
                    methodReference?.definingClass == "Lcom/soundcloud/android/customtabs/CustomTabsHelper;"
            }
            val packageRegister = getInstruction<OneRegisterInstruction>(packageIndex + 1).registerA
            addInstructions(
                packageIndex + 2,
                "invoke-static { v$packageRegister, p2 }, $SIGN_IN_STAGES->onBrowserStart(Ljava/lang/String;Landroid/net/Uri;)V",
            )
        }
    }
}
