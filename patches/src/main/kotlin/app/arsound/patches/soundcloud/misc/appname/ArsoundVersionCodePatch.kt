package app.arsound.patches.soundcloud.misc.appname

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.revanced.patcher.patch.resourcePatch

/** Keep Arsound one revision above the stock APK so it can update test builds using the stock version code. */
internal val arsoundVersionCodePatch = resourcePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        document("AndroidManifest.xml").use { document ->
            document.documentElement.setAttribute("android:versionCode", "384071")
        }
    }
}
