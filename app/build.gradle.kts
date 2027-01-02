import java.io.File
import java.net.URL

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }

android {
    namespace = "com.gamecore"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.gamecore"
        minSdk = 26
        targetSdk = 36
        versionCode = 42
        versionName = "1.0.41"
    }
    sourceSets {
        getByName("main") {
            res.srcDir(layout.buildDirectory.dir("generated/solar-textures/res"))
        }
    }

    // Stable signing key, so a new APK installs over the old one as an update. CI decrypts
    // signing/gamecore-signing.enc into signing/gamecore.keystore with the GAMECORE_SIGNING_PASSPHRASE
    // secret. Without both, the build falls back to Android's per-machine debug key; an APK signed
    // that way is refused as an update by any phone that has a build from another machine.
    val signingStore = rootProject.file("signing/gamecore.keystore")
    val signingPassphrase: String? = System.getenv("GAMECORE_SIGNING_PASSPHRASE")
    signingConfigs {
        getByName("debug") {
            if (signingStore.exists() && !signingPassphrase.isNullOrEmpty()) {
                storeFile = signingStore
                storePassword = signingPassphrase
                keyAlias = "gamecore"
                keyPassword = signingPassphrase
            }
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
        }
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}


// Download compact, offline-bundled surface maps for the native OpenGL solar scene.
// Planet maps are Solar System Scope CC BY 4.0; satellite maps are NASA/USGS mission imagery.
val solarTextureSources = listOf(
    "tex_sun.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_sun.jpg",
    "tex_mercury.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_mercury.jpg",
    "tex_venus.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_venus_surface.jpg",
    "tex_earth.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_earth_daymap.jpg",
    "tex_mars.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_mars.jpg",
    "tex_jupiter.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_jupiter.jpg",
    "tex_saturn.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_saturn.jpg",
    "tex_uranus.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_uranus.jpg",
    "tex_neptune.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_neptune.jpg",
    "tex_pluto.webp" to "https://assets.science.nasa.gov/dynamicimage/assets/science/psd/photojournal/pia/pia11/pia11707/PIA11707.jpg?fit=clip&h=960&w=1920",
    "tex_eris.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_eris_fictional.jpg",
    "tex_haumea.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_haumea_fictional.jpg",
    "tex_makemake.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_makemake_fictional.jpg",
    "tex_saturn_ring.webp" to "https://cloud.solarsystemscope.com/textures/download/2k_saturn_ring_alpha.png",
    "tex_moon.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/8k_moon.jpg",
    "tex_phobos.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Phobos.png",
    "tex_deimos.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Deimos.png",
    "tex_io.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Io.png",
    "tex_europa.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Europa.png",
    "tex_ganymede.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/2k_Ganymede.png",
    "tex_callisto.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Callisto.png",
    "tex_titan.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/2k_Titan.png",
    "tex_triton.webp" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Tritton.png"
)
val solarTextureOutput = layout.buildDirectory.dir("generated/solar-textures/res/raw")
val solarTextureDownloads = layout.buildDirectory.dir("solar-texture-source")
val downloadSolarTextures by tasks.registering {
    outputs.dir(solarTextureOutput)
    doLast {
        val rawDir = solarTextureOutput.get().asFile
        val sourceDir = solarTextureDownloads.get().asFile
        rawDir.deleteRecursively()
        rawDir.mkdirs()
        sourceDir.mkdirs()
        solarTextureSources.forEach { (webpName, sourceUrl) ->
            val sourceExtension = sourceUrl.substringBefore("?").substringAfterLast(".", "img").lowercase()
            val sourceFile = File(sourceDir, webpName.removeSuffix(".webp") + "." + sourceExtension)
            // Never trust a previous source download: failed HTTP responses or interrupted
            // transfers can leave a non-empty but invalid image in the build directory.
            val destination = File(rawDir, webpName)
            var converted = false
            var lastFailure = "no conversion attempt completed"
            // Texture hosts occasionally return a short error page or an interrupted response.
            // Retry the download and conversion together instead of treating a non-empty response
            // as a valid image. Keep the original source dimensions and the high-quality encoder.
            repeat(3) { attempt ->
                if (!converted) {
                    sourceFile.delete()
                    destination.delete()
                    try {
                        val connection = URL(sourceUrl).openConnection().apply {
                            connectTimeout = 20_000
                            readTimeout = 90_000
                            setRequestProperty("User-Agent", "GameCore-Android")
                        }
                        connection.getInputStream().use { input ->
                            sourceFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        check(sourceFile.exists() && sourceFile.length() > 0L) {
                            "empty download from $sourceUrl"
                        }
                        val process = ProcessBuilder(
                            "cwebp", "-quiet", "-q", "95", "-m", "6", "-metadata", "none",
                            sourceFile.absolutePath, "-o", destination.absolutePath
                        ).redirectErrorStream(true).start()
                        val converterOutput = process.inputStream.bufferedReader().use { it.readText() }
                        val exitCode = process.waitFor()
                        if (exitCode == 0 && destination.exists() && destination.length() > 0L) {
                            converted = true
                        } else {
                            lastFailure = "cwebp exit $exitCode: $converterOutput"
                        }
                    } catch (failure: Exception) {
                        lastFailure = failure.javaClass.simpleName + ": " + failure.message.orEmpty()
                    }
                    if (!converted && attempt < 2) Thread.sleep(1500L)
                }
            }
            check(converted) {
                "WebP conversion failed for $webpName after 3 download attempts: $lastFailure"
            }
        }
    }
}
tasks.named("preBuild").configure { dependsOn(downloadSolarTextures) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
