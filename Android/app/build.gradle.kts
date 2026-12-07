plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "net.coraxx.evbatteryinspector"
    compileSdk = 37

    // Lets users pick the app language in Android settings (Android 13+).
    androidResources {
        generateLocaleConfig = true
    }

    defaultConfig {
        applicationId = "net.coraxx.evbatteryinspector"
        minSdk = 26
        targetSdk = 37
        versionCode = 32
        versionName = "2026.12.0"
    }

    // Releases on GitHub are signed with the release key, which .github/workflows/android-release.yml
    // takes from the repository secrets (see RELEASING.md). Without it, on a developer's machine,
    // the release APK is signed with the debug key so it can still be built and sent around.
    val releaseKeystore = System.getenv("ANDROID_KEYSTORE_FILE")?.let(::file)?.takeIf { it.exists() }
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
    }

    // The vehicle files are shared with the iOS app and live at the top of the repository.
    sourceSets {
        getByName("main") {
            assets.srcDirs("../../vehicles")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // The car screen test runs the Android Auto templates on Robolectric with the app's assets.
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// APKs are named after the app and version, e.g. EVBatteryInspector-2026.12.0-32-release.apk, so a
// file sent around says what it is. Raise versionCode and versionName above for each release.
base {
    archivesName = "EVBatteryInspector-${android.defaultConfig.versionName}-${android.defaultConfig.versionCode}"
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core-ktx:1.19.0")
    // Android Auto: the car screen (templates of the Android for Cars App Library).
    implementation("androidx.car.app:app:1.7.0")
    implementation("androidx.car.app:app-projected:1.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("androidx.car.app:app-testing:1.7.0")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.7.0")
}

// The replay test reads the shared vehicle files and logs, so it must rerun when they change.
tasks.withType<Test>().configureEach {
    inputs.dir("../../vehicles")
    inputs.dir("../../Logs")
    inputs.dir("../../Tools/replay")
}
