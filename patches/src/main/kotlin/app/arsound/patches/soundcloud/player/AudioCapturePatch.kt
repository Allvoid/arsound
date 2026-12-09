package app.arsound.patches.soundcloud.player

import app.arsound.util.getNode
import app.revanced.patcher.patch.resourcePatch
import org.w3c.dom.Element

/**
 * SoundCloud's manifest opts out of audio playback capture
 * (`android:allowAudioPlaybackCapture="false"`), so the system screen recorder writes a silent video
 * (#209). The media attributes of Arsound already allow capture, but Android applies the strictest
 * policy, and the manifest one is the strictest. Turning it on lets the recorder hear the music.
 */
internal val allowAudioPlaybackCapturePatch = resourcePatch(
    name = "Allow audio playback capture",
    description = "Lets the system screen recorder record the sound Arsound plays (#209).",
) {
    apply {
        document("AndroidManifest.xml").use { document ->
            (document.getNode("application") as Element)
                .setAttribute("android:allowAudioPlaybackCapture", "true")
        }
    }
}
