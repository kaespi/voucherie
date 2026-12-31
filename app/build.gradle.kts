import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing is read from keystore.properties, which must never be committed (see README).
val keystore = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

android {
    namespace = "app.voucherie"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.voucherie"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.5"
        // The recognition of texts and codes is large, and phones with other processors are practically extinct.
        ndk.abiFilters += setOf("arm64-v8a", "armeabi-v7a")
    }
    signingConfigs {
        if (!keystore.isEmpty) {
            create("release") {
                storeFile = rootProject.file(keystore.getProperty("storeFile"))
                storePassword = keystore.getProperty("storePassword")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        debug {
            ndk.abiFilters += "x86_64" // for the emulator
        }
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
    // The language can be changed in the app, so all of them have to be there.
    bundle.language.enableSplit = false
    buildFeatures.compose = true
    packaging.resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "org/bouncycastle/pqc/**")
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
            it.setForkEvery(1) // Robolectric cannot load two Android versions into one process reliably
            it.maxHeapSize = "2g"
            it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            it.environment("VOUCHERIE_SERVER_DIR", rootDir.resolve("server").path)
        }
    }
}

kotlin.compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.runtime)
    implementation(libs.camera.camera2)
    implementation(libs.camera.view)
    implementation(libs.work)
    implementation(libs.biometric)
    // Biometric brings a version from 2020 that crashes when a photo is picked or a permission requested.
    implementation(libs.fragment)
    implementation(libs.text.recognition)
    implementation(libs.barcode.scanning)

    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
