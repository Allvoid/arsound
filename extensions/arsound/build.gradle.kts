import java.util.Properties

dependencies {
    compileOnly(project(":extensions:arsound-shared:library"))
    compileOnly(project(":extensions:arsound:stub"))
    compileOnly(libs.annotation)
    implementation(project(":webkit", configuration = "shadowRuntimeElements"))
    implementation("org.yaml:snakeyaml:2.4")
    implementation(project(":extensions:arsound:newpipe", configuration = "shadowRuntimeElements"))
    // JVM tests of the pure logic (no Android): ./gradlew :extensions:arsound:testDebugUnitTest
    testImplementation("junit:junit:4.13.2")
    // Pure helpers of the shared module (AppStorage.probe).
    testImplementation(project(":extensions:arsound-shared:library"))
    // The real org.json for the tests of the transfer's parsers: android.jar has only stubs of it.
    testImplementation("org.json:json:20240303")
}

android {
    defaultConfig {
        minSdk = 24
    }
}

// The Last.fm API key for the "For you" recommendations: local/lastfm.properties (api_key=...) or the
// ARSOUND_LASTFM_API_KEY environment variable. Without one the recommendations say that no key is set.
val lastFmApiKey: String = rootProject.file("local/lastfm.properties").let { file ->
    if (!file.isFile) return@let null
    Properties().apply { file.inputStream().use { load(it) } }.getProperty("api_key")
} ?: System.getenv("ARSOUND_LASTFM_API_KEY") ?: ""
val lastFmKeySources: File = layout.buildDirectory.dir("generated/lastfm").get().asFile
val generateLastFmKey = tasks.register("generateLastFmKey") {
    inputs.property("key", lastFmApiKey)
    outputs.dir(lastFmKeySources)
    doLast {
        val file = lastFmKeySources.resolve("app/revanced/extension/soundcloud/recommendations/LastFmKey.java")
        file.parentFile.mkdirs()
        file.writeText(
            "package app.revanced.extension.soundcloud.recommendations;\n\n" +
                "final class LastFmKey {\n    static final String API_KEY = \"$lastFmApiKey\";\n\n" +
                "    private LastFmKey() {\n    }\n}\n",
        )
    }
}
android.sourceSets["main"].java.srcDir(lastFmKeySources)
tasks.named("preBuild") { dependsOn(generateLastFmKey) }

// Scrobbling to Last.fm signs its requests with the shared secret of the same Last.fm API account: the line
// shared_secret=... of local/lastfm.properties or the ARSOUND_LASTFM_SHARED_SECRET environment variable. Like the key it
// goes only into a generated class in the build directory, never into the source tree, and is never printed. Without
// it scrobbling to Last.fm is not offered (ListenBrainz does not need it).
val lastFmSharedSecret: String = (rootProject.file("local/lastfm.properties").let { file ->
    if (!file.isFile) return@let null
    Properties().apply { file.inputStream().use { load(it) } }.getProperty("shared_secret")
} ?: System.getenv("ARSOUND_LASTFM_SHARED_SECRET") ?: "").trim().takeIf { it.matches(Regex("[0-9a-fA-F]*")) } ?: ""
val scrobbleKeySources: File = layout.buildDirectory.dir("generated/scrobble").get().asFile
val generateScrobbleKeys = tasks.register("generateScrobbleKeys") {
    inputs.property("key", lastFmApiKey)
    inputs.property("secret", lastFmSharedSecret)
    outputs.dir(scrobbleKeySources)
    doLast {
        val file = scrobbleKeySources.resolve("app/revanced/extension/soundcloud/scrobble/ScrobbleKeys.java")
        file.parentFile.mkdirs()
        file.writeText(
            "package app.revanced.extension.soundcloud.scrobble;\n\n" +
                "final class ScrobbleKeys {\n" +
                "    static final String LASTFM_API_KEY = \"${lastFmApiKey.trim()}\";\n" +
                "    static final String LASTFM_SHARED_SECRET = \"$lastFmSharedSecret\";\n\n" +
                "    private ScrobbleKeys() {\n    }\n}\n",
        )
    }
}
android.sourceSets["main"].java.srcDir(scrobbleKeySources)
tasks.named("preBuild") { dependsOn(generateScrobbleKeys) }
