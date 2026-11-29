package app.arsound.patches.soundcloud.local

import app.arsound.patches.soundcloud.misc.hooks.wrapEveryReturn
import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.gettingFirstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.returnType
import com.android.tools.smali.dexlib2.Opcode

private const val RENAME_DESCRIPTOR = "Lapp/revanced/extension/soundcloud/local/TrackRename;"

private val BytecodePatchContext.trackGetTitleMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/foundation/domain/tracks/Track;")
    name("getTitle")
    returnType("Ljava/lang/CharSequence;")
}

private val BytecodePatchContext.trackGetCreatorNameMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/foundation/domain/tracks/Track;")
    name("getCreatorName")
    returnType("Ljava/lang/CharSequence;")
}

private val BytecodePatchContext.notificationMetadataInitMethod by gettingFirstMethodDeclaratively {
    definingClass("Lcom/soundcloud/android/playback/mediasession/NotificationMetadata;")
    name("<init>")
    parameterTypes(
        "Lcom/soundcloud/android/foundation/domain/TrackUrn;",
        "Ljava/lang/String;",
        "Ljava/lang/String;",
        "Z",
        "J",
        "Lcom/soundcloud/android/foundation/domain/offline/OfflineState;",
        "Lcom/soundcloud/java/optional/Optional;",
    )
}

/**
 * Local track rename: overrides track title and artist by track ID across lists, player, library search,
 * and the media notification shade.
 */
internal val trackRenamePatch = bytecodePatch {
    apply {
        // The getters keep their own bodies: the track goes in at the start and the original value is passed through
        // the extension at the return. A renamed field in a future app version then costs the override, not every
        // title and artist in the app.
        trackGetTitleMethod.addInstructions(
            0,
            "invoke-static { p0 }, $RENAME_DESCRIPTOR->begin(Ljava/lang/Object;)V",
        )
        trackGetTitleMethod.wrapEveryReturn(
            Opcode.RETURN_OBJECT,
            "$RENAME_DESCRIPTOR->trackTitle(Ljava/lang/CharSequence;)Ljava/lang/CharSequence;",
        )

        trackGetCreatorNameMethod.addInstructions(
            0,
            "invoke-static { p0 }, $RENAME_DESCRIPTOR->begin(Ljava/lang/Object;)V",
        )
        trackGetCreatorNameMethod.wrapEveryReturn(
            Opcode.RETURN_OBJECT,
            "$RENAME_DESCRIPTOR->trackArtist(Ljava/lang/CharSequence;)Ljava/lang/CharSequence;",
        )

        notificationMetadataInitMethod.addInstructions(
            0,
            """
                invoke-static { p1, p2 }, $RENAME_DESCRIPTOR->overrideTitle(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;
                move-result-object p2
                invoke-static { p1, p3 }, $RENAME_DESCRIPTOR->overrideArtist(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;
                move-result-object p3
            """,
        )
    }
}
