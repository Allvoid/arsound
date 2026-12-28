package app.arsound.patches.soundcloud.misc.account

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/shared/FileProviderAuthority;"

private val BytecodePatchContext.fileProviderGetUriForFileMethod by gettingFirstMethodDeclaratively {
    definingClass("Landroidx/core/content/FileProvider;")
    name("getUriForFile")
    returnType("Landroid/net/Uri;")
    parameterTypes("Landroid/content/Context;", "Ljava/lang/String;", "Ljava/io/File;")
}

/**
 * Rewrites SoundCloud's hardcoded FileProvider authority to the renamed package's authority so profile photo
 * picking and other file-sharing callers do not crash with IllegalArgumentException after the package rename.
 */
val fileProviderAuthorityPatch = bytecodePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        fileProviderGetUriForFileMethod.addInstructions(
            0,
            """
            invoke-static { p0, p1 }, $EXTENSION_CLASS_DESCRIPTOR->resolve(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;
            move-result-object p1
            """.trimIndent(),
        )
    }
}
