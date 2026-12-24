import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Release signing is read from an untracked file; see docs/ANDROID_SETUP.md.
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.mdlink.app"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.mdlink.app"
        minSdk = 29 // TLS 1.3 and audio playback capture both start at Android 10.
        targetSdk = 36
        versionCode = 7
        versionName = "0.5.1"
        // Phones only: the hand reader brings native code for each kind of processor.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        // Needs a real phone with its screen on; see docs/TESTING_GUIDE.md.
        testInstrumentationRunner = "com.mdlink.app.PhoneCheck"
    }
    buildFeatures { compose = true }
    // The same sample hands as the desktop tests.
    sourceSets["androidTest"].assets.srcDir("../../../native/hand/pictures")
    if (signing.isNotEmpty()) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    implementation(libs.zxing)
    implementation(libs.litert)
}
