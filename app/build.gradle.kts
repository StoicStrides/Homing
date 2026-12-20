plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "app.homing"
    // Compiled against Android 17 (needed by the Tor library); runtime behaviour still targets 35.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.homing"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        // Every recent Android phone is 64-bit Arm; leaving out other chips keeps the APK much smaller.
        ndk { abiFilters += setOf("arm64-v8a", "armeabi-v7a") }
    }

    // The permanent signing key, supplied by GitHub Actions from encrypted secrets. Every build must be
    // signed with the same key, or Android refuses to install it over the previous version.
    val keystorePath = System.getenv("HOMING_KEYSTORE_FILE")
    if (keystorePath != null) {
        signingConfigs.create("homing") {
            storeFile = file(keystorePath)
            storeType = "pkcs12"
            storePassword = System.getenv("HOMING_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("HOMING_KEY_ALIAS")
            keyPassword = System.getenv("HOMING_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        debug {
            if (keystorePath != null) signingConfig = signingConfigs.getByName("homing")
        }
        release {
            if (keystorePath != null) signingConfig = signingConfigs.getByName("homing")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.animation)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)

    implementation(libs.bouncycastle)
    implementation(libs.zxing.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.androidx.biometric)
    // Biometric 1.1.0 pulls in fragment 1.2.5, which rejects the request codes newer AndroidX uses for
    // permission and activity-result requests (it crashed the QR scanner). Require a current version.
    implementation(libs.androidx.fragment)
    implementation(libs.maplibre.android)
    implementation(libs.tor.android)

    testImplementation(libs.junit)
}

// Privacy guard: until the encrypted transports arrive (milestone 3), Homing must not be able
// to use the network at all. This fails the build if any code or library adds internet access.
val verifyNoNetworkAccess = tasks.register("verifyNoNetworkAccess") {
    dependsOn("processDebugMainManifest")
    val manifest = layout.buildDirectory.file("intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
    inputs.file(manifest)
    doLast {
        val text = manifest.get().asFile.readText()
        check("android.permission.INTERNET" !in text) {
            "The app manifest requests internet access. Homing must not use the network before milestone 3."
        }
    }
}
tasks.matching { it.name == "testDebugUnitTest" || it.name == "assembleDebug" }.configureEach {
    dependsOn(verifyNoNetworkAccess)
}
