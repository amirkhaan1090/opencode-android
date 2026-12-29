// OpenCode Remote (flavor "remote") has its own version line
val remoteVersion = "0.1.0"

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "ir.opencodeapp"
    compileSdk = 35
    defaultConfig {
        applicationId = "ir.opencodeapp"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // the OpenCode release the app installs inside Linux (keep in sync with engine/OpenCodeRelease.kt)
        buildConfigField("String", "OPENCODE_VERSION", "\"1.19.6\"")
    }
    // One fixed debug keystore committed to the repo (standard Android debug credentials): every CI build has the
    // same signature, so a newer APK installs over an older one without wiping the app's data.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("debug") }
        // release = R8 + resource shrinking, signed with the same committed key (used for the small Remote APK)
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    flavorDimensions += "mode"
    productFlavors {
        // full: runs opencode locally in proot Debian
        create("full") { dimension = "mode"; ndk { abiFilters += listOf("arm64-v8a") } }
        // remote: UI only, connects to an opencode server elsewhere (bridge/install.sh); installs beside the full app
        create("remote") {
            dimension = "mode"
            applicationId = "ir.opencode.remote"
            versionName = remoteVersion
            versionCode = 1
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    // proot ships as libproot.so inside jniLibs: Android only lets apps exec binaries from nativeLibraryDir
    // (W^X since targetSdk 29), so the libs must be extracted on install.
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module") }
    }
    testOptions { unitTests { isReturnDefaultValues = true } }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.core:core-ktx:1.15.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")
    "fullImplementation"("org.apache.commons:commons-compress:1.27.1")
    "fullImplementation"("org.tukaani:xz:1.10")
    "fullImplementation"("com.github.luben:zstd-jni:1.5.6-9@aar")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    debugImplementation(composeBom)
    debugImplementation("androidx.compose.ui:ui-tooling")
}
