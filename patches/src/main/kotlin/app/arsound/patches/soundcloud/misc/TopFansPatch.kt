package app.arsound.patches.soundcloud.misc

import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType

private const val TOP_FANS_FEATURE = "Lcom/soundcloud/android/properties/Features\$TopFans;"

/** Whether the Top Fans feature flag reads from Firebase Remote Config (which fails under a renamed/re-signed APK). */
private val BytecodePatchContext.topFansIsRemoteMethod by gettingFirstMethodDeclaratively {
    definingClass(TOP_FANS_FEATURE)
    name("e")
    returnType("Z")
}

/** Default value of the Top Fans feature flag when remote config is skipped. */
private val BytecodePatchContext.topFansDefaultMethod by gettingFirstMethodDeclaratively {
    definingClass(TOP_FANS_FEATURE)
    name("a")
    returnType("Ljava/lang/Object;")
}

/**
 * Enable Fan Leaderboard (Top Fans): SoundCloud gates the Fan Leaderboard behind a Firebase Remote Config flag
 * (`top_fans`, default `false`). Because Arsound uses a different package name and signing key, Firebase Remote Config
 * cannot fetch SoundCloud's flags, leaving the leaderboard hidden. Making the flag local with default `true` restores
 * the leaderboard on track pages and player track details. Part of the "Arsound" patch, not shown on its own.
 */
val topFansPatch = bytecodePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        topFansIsRemoteMethod.addInstructions(
            0,
            """
                const/4 v0, 0x0
                return v0
            """,
        )
        topFansDefaultMethod.addInstructions(
            0,
            """
                sget-object v0, Ljava/lang/Boolean;->TRUE:Ljava/lang/Boolean;
                return-object v0
            """,
        )
    }
}
