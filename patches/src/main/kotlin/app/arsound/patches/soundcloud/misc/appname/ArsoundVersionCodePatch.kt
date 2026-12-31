package app.arsound.patches.soundcloud.misc.appname

import app.arsound.patches.soundcloud.misc.SOUNDCLOUD_VERSION
import app.revanced.patcher.patch.resourcePatch

/** Keep Arsound above previous releases and test builds for in-place updates. */
internal val arsoundVersionCodePatch = resourcePatch {
    compatibleWith("com.soundcloud.android"(SOUNDCLOUD_VERSION))

    apply {
        document("AndroidManifest.xml").use { document ->
            document.documentElement.setAttribute("android:versionCode", "384073")
        }
    }
}
