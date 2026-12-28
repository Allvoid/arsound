import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.util.zip.ZipFile

plugins {
    java
    alias(libs.plugins.shadow)
}

repositories { google() }

val webkit by configurations.creating
dependencies { webkit("androidx.webkit:webkit:1.12.1@aar") }

val classes = layout.buildDirectory.file("webkit/classes.jar")
val unpack by tasks.registering {
    inputs.files(webkit)
    outputs.file(classes)
    doLast {
        ZipFile(webkit.singleFile).use { aar ->
            aar.getInputStream(aar.getEntry("classes.jar")).use { stream ->
                classes.get().asFile.outputStream().use { stream.copyTo(it) }
            }
        }
    }
}

tasks.named<ShadowJar>("shadowJar") {
    dependsOn(unpack)
    from(classes.map { zipTree(it) })
    // SoundCloud ships stripped AndroidX classes. Keep Chromium's boundary interface names
    // intact for cross-classloader calls and reuse those interfaces from the host APK.
    include("androidx/webkit/**", "org/chromium/support_lib_boundary/util/**")
    relocate("androidx.webkit", "app.arsound.shaded.webkit")
    relocate("org.chromium.support_lib_boundary.util", "app.arsound.shaded.boundary.util")
}
