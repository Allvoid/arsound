package app.arsound.patches.soundcloud.misc.account

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.extension.sharedExtensionPatch
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType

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

/**
 * The stages of a sign-in in the log (the plan of 23.11.2026, tickets #120, #119 and #104): the app was opened by the
 * browser's answer, and SoundCloud's answer was a token, a refused sign-in or no network, with the name of SoundCloud's
 * own error when it has one. A report of "could not sign in" then says where it stopped instead of showing only the
 * dialog. No code, token or address of the user is written: see `login/SignInStages.java`.
 * Part of the "Arsound" patch, not shown on its own.
 */
val signInStagesPatch = bytecodePatch {
    dependsOn(sharedExtensionPatch)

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
    }
}
