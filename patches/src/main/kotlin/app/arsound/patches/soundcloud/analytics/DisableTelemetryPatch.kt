package app.arsound.patches.soundcloud.analytics

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.arsound.patches.soundcloud.misc.settings.settingsPatch
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.patch.bytecodePatch

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/soundcloud/analytics/DisableTelemetryPatch;"

/**
 * Disable telemetry: drops UI, screen, ad, error and performance analytics when telemetry is disabled, while still
 * allowing `PlaybackSessionEvent` through so 30-second track plays register on SoundCloud (Play History, Fan Leaderboard).
 * Part of the "Arsound" patch, not shown on its own.
 */
val disableTelemetryPatch = bytecodePatch {
    dependsOn(settingsPatch)

    compatibleWith(
        "com.soundcloud.android"(SOUNDCLOUD_VERSION),
    )

    apply {
        trackEventMethod.addInstructions(
            0,
            """
                invoke-static/range { p1 .. p1 }, $EXTENSION_CLASS_DESCRIPTOR->shouldTrackEvent(Ljava/lang/Object;)Z
                move-result v0
                if-nez v0, :allow_event
                return-void
                :allow_event
                nop
            """,
        )
        listOf(trackPlaybackPerformanceMethod, trackPlaybackErrorMethod).forEach { method ->
            method.addInstructions(
                0,
                """
                    invoke-static {}, $EXTENSION_CLASS_DESCRIPTOR->shouldTrackTelemetry()Z
                    move-result v0
                    if-nez v0, :allow_telemetry
                    return-void
                    :allow_telemetry
                    nop
                """,
            )
        }
    }
}
