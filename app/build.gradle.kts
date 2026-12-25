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
        versionCode = 19
        versionName = "0.14.0"
        // Every recent Android phone is 64-bit Arm; leaving out other chips keeps the APK much smaller.
        ndk { abiFilters += setOf("arm64-v8a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Emulators are x86: only the debug build used for tests gets that code.
    buildTypes.getByName("debug") { ndk { abiFilters += "x86_64" } }
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")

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
            // Not debuggable, so Android compiles it ahead of time and installs the libraries' baseline
            // profiles: that's what makes Compose animations smooth. Code shrinking stays off for now:
            // Tor, SQLCipher and MapLibre use native code and reflection, and a shrinking mistake would only
            // show up as a crash on the phone.
            isMinifyEnabled = false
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
    testOptions { unitTests { isIncludeAndroidResources = true } }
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
    implementation(libs.compose.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)

    implementation(libs.bouncycastle)
    implementation(libs.zxing.core)
    // Geometry only (merging a place's circles into one outline); no network code.
    implementation(libs.jts.core)
    implementation(libs.glance.appwidget)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.androidx.biometric)
    // Biometric 1.1.0 pulls in fragment 1.2.5, which rejects the request codes newer AndroidX uses for
    // permission and activity-result requests (it crashed the QR scanner). Require a current version.
    implementation(libs.androidx.fragment)
    implementation(libs.maplibre.android)
    implementation(libs.tor.android)
    // Same version MapLibre already uses; needed only to switch its web client off (map/MapNetwork.kt).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation(libs.junit)
    // Tests only: runs the app's own logic with a throwaway database. Never part of the app.
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("androidx.room:room-testing:2.8.5")
}

// Privacy guard: Homing may only ship libraries from this list. Anything else (analytics, ads,
// crash reporting, Google Play Services, Firebase...) fails the build until it's reviewed and added here.
val allowedLibraryGroups = listOf(
    "androidx.", "org.jetbrains", "com.google.zxing", "org.locationtech.jts", "org.bouncycastle", "net.zetetic", "org.maplibre.gl",
    "info.guardianproject", "com.squareup.okhttp3", "com.squareup.okio", "com.google.guava",
    "com.google.code.gson", "com.google.auto.value", "com.jakewharton.timber", "org.jspecify",
)
val verifyPrivacy = tasks.register("verifyPrivacy") {
    val runtime = configurations.named("releaseRuntimeClasspath")
    val groups = runtime.map { c -> c.incoming.resolutionResult.allComponents.map { it.id }
            .filterIsInstance<org.gradle.api.artifacts.component.ModuleComponentIdentifier>().map { it.group }.toSortedSet() }
    inputs.property("groups", groups.map { it.joinToString() })
    doLast {
        val unknown = groups.get().filter { g -> g.isNotEmpty() && allowedLibraryGroups.none { g == it.trimEnd('.') || g.startsWith(it) } }
        check(unknown.isEmpty()) { "Library not on Homing's privacy allowlist: $unknown" }
    }
}
// Kept as an alias so older instructions and CI keep working.
tasks.register("verifyNoNetworkAccess") { dependsOn(verifyPrivacy) }
tasks.matching { it.name == "testDebugUnitTest" || it.name == "assembleDebug" || it.name == "assembleRelease" }.configureEach {
    dependsOn(verifyPrivacy)
}
