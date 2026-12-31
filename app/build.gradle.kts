plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }

android {
    namespace = "com.gamecore"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.gamecore"
        minSdk = 26
        targetSdk = 36
        versionCode = 22
        versionName = "1.0.21"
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
