package app.arsound.patches.soundcloud.player

import app.arsound.patches.soundcloud.misc.manifest.addApplicationComponent
import app.revanced.patcher.patch.resourcePatch

private val quickSettingsTiles = listOf(
    "app.revanced.extension.soundcloud.tile.PlayPauseTileService" to "Arsound: play/pause",
    "app.revanced.extension.soundcloud.tile.SleepTimerTileService" to "Arsound: sleep timer",
    "app.revanced.extension.soundcloud.tile.OfflineTileService" to "Arsound: offline mode",
)

/** Declares the three quick settings tiles in the manifest. */
val quickSettingsTilesPatch = resourcePatch {
    apply {
        document("AndroidManifest.xml").use { document ->
            for ((className, label) in quickSettingsTiles) {
                if (document.declaresApplicationComponent("service", className)) continue
                val service = document.addApplicationComponent(
                    "service",
                    "android:name" to className,
                    "android:label" to label,
                    "android:exported" to "true",
                    "android:permission" to "android.permission.BIND_QUICK_SETTINGS_TILE",
                )
                val filter = document.createElement("intent-filter")
                filter.appendChild(document.createElement("action").apply {
                    setAttribute("android:name", "android.service.quicksettings.action.QS_TILE")
                })
                service.appendChild(filter)
                service.appendChild(document.createElement("meta-data").apply {
                    setAttribute("android:name", "android.service.quicksettings.ACTIVE_TILE")
                    setAttribute("android:value", "true")
                })
            }
        }
    }
}
