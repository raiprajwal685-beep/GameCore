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
        versionCode = 39
        versionName = "1.0.38"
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
    "tex_sun.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_sun.jpg",
    "tex_mercury.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_mercury.jpg",
    "tex_venus.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_venus_surface.jpg",
    "tex_earth.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_earth_daymap.jpg",
    "tex_mars.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_mars.jpg",
    "tex_jupiter.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_jupiter.jpg",
    "tex_saturn.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_saturn.jpg",
    "tex_uranus.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_uranus.jpg",
    "tex_neptune.jpg" to "https://cloud.solarsystemscope.com/textures/download/2k_neptune.jpg",
    "tex_saturn_ring.png" to "https://cloud.solarsystemscope.com/textures/download/2k_saturn_ring_alpha.png",
    "tex_moon.jpg" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/8k_moon.jpg",
    "tex_phobos.png" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Phobos.png",
    "tex_deimos.png" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Deimos.png",
    "tex_io.png" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Io.png",
    "tex_europa.png" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Europa.png",
    "tex_ganymede.png" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/2k_Ganymede.png",
    "tex_callisto.png" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Callisto.png",
    "tex_titan.png" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/2k_Titan.png",
    "tex_triton.png" to "https://raw.githubusercontent.com/Tarasteed/SpaceObjects/master/public/textures/4k_Tritton.png"
)
val solarTextureOutput = layout.buildDirectory.dir("generated/solar-textures/res/raw")
val downloadSolarTextures by tasks.registering {
    outputs.dir(solarTextureOutput)
    doLast {
        val rawDir = solarTextureOutput.get().asFile
        rawDir.mkdirs()
        solarTextureSources.forEach { (fileName, sourceUrl) ->
            val destination = File(rawDir, fileName)
            if (!destination.exists() || destination.length() == 0L) {
                val connection = URL(sourceUrl).openConnection().apply {
                    connectTimeout = 20_000
                    readTimeout = 90_000
                    setRequestProperty("User-Agent", "GameCore-Android")
                }
                connection.getInputStream().use { input ->
                    destination.outputStream().use { output -> input.copyTo(output) }
                }
            }
            check(destination.length() > 0L) { "Solar texture download failed: $fileName" }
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
