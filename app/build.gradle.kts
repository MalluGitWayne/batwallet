plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.walletlookup"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "com.malluwayne.batwallet"
        minSdk = 28
        targetSdk = 37
        versionCode = 88
        versionName = "23.3"
    }

    // Release key: kept outside the project (path and password in ~/.gradle/gradle.properties, never in git).
    // Without it a release build stops, unless -PallowDebugSigning=true (someone building from the source): an APK
    // signed with the debug key can't update phones that have Batwallet installed.
    val releaseKey = providers.gradleProperty("BATWALLET_STORE_FILE").orNull?.let { file(it) }?.takeIf { it.exists() }
    val allowDebugSigning = providers.gradleProperty("allowDebugSigning").orNull == "true"
    gradle.taskGraph.whenReady {
        if (releaseKey == null && !allowDebugSigning && allTasks.any { it.path == ":app:packageRelease" }) {
            throw GradleException("Release key not found (BATWALLET_STORE_FILE in ~/.gradle/gradle.properties). " +
                "Add it, or build with -PallowDebugSigning=true for a debug-signed test build.")
        }
    }
    signingConfigs {
        if (releaseKey != null) create("release") {
            storeFile = releaseKey
            storePassword = providers.gradleProperty("BATWALLET_STORE_PASSWORD").get()
            keyAlias = providers.gradleProperty("BATWALLET_KEY_ALIAS").get()
            keyPassword = providers.gradleProperty("BATWALLET_KEY_PASSWORD").get()
        }
    }

    buildTypes {
        release {
            // Shrunk and optimised. proguard-rules.pro keeps the WorkManager/Room classes that are created by
            // reflection (removing them is what crashed 9.0/9.1 on launch).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (releaseKey != null) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Unit tests run without a phone: Android calls that don't matter to a test return nothing instead of failing it.
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    // Kept at 2026.02.01: with 2026.12.00 (material3 1.5) nothing inside a bottom sheet that has been pulled up to full
    // height responds to taps (tested on the emulator: Settings → Notifications). Try again with a later version.
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.fragment:fragment-ktx:1.9.1")
    implementation("androidx.biometric:biometric:1.4.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    // Installs the speed profiles that come with Compose, so a sideloaded APK starts and scrolls like a Play Store one.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
}

// The logic checks (app/src/test) run before every release build, so a broken one stops the release.
tasks.matching { it.name == "assembleRelease" }.configureEach { dependsOn("testDebugUnitTest") }
