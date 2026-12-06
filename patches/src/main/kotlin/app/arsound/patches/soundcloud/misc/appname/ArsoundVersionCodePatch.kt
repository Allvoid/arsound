package app.arsound.patches.soundcloud.misc.appname

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.revanced.patcher.patch.resourcePatch

/** Makes the APK a newer install over the 1.3.5 test build, which used SoundCloud's original version code. */
internal val arsoundVersionCodePatch = resourcePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        document("AndroidManifest.xml").use { document ->
            document.documentElement.setAttribute("android:versionCode", "384051")
        }
    }
}
