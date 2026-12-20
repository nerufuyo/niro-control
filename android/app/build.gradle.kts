plugins {
    id("com.android.application")
}

android {
    namespace = "dev.niro.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.niro.phone"
        minSdk = 30 // Wireless debugging exists from Android 11.
        targetSdk = 36
        // Grows with every commit, so the Mac can tell its bundled phone app is newer than the
        // installed one and update it (SyncEngine.updatePhoneAppIfNeeded).
        versionCode = providers.exec {
            commandLine("git", "rev-list", "--count", "HEAD")
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim().toIntOrNull() ?: 1
        versionName = "0.6.5"
    }

    // Release key, given only by mac/scripts/release.sh (never stored in the repo). Without it,
    // release builds are unsigned; debug builds always use the usual debug key.
    val releaseKeystore = System.getenv("NIRO_KEYSTORE")
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("NIRO_KEYSTORE_PASS")
                keyAlias = System.getenv("NIRO_KEY_ALIAS") ?: "niro"
                keyPassword = System.getenv("NIRO_KEY_PASS") ?: System.getenv("NIRO_KEYSTORE_PASS")
            }
        }
    }

    buildTypes {
        // The helper is launched by class name through app_process, so it must never be
        // renamed or stripped. Keep minify off everywhere.
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
            manifestPlaceholders["appLabel"] = "Niro"
        }
        // "Niro Dev": installs beside the released app, with its own helper (Ids.kt), so a
        // development build on the computer never replaces the phone app used day to day.
        debug {
            applicationIdSuffix = ".dev"
            manifestPlaceholders["appLabel"] = "Niro Dev"
        }
    }

    lint {
        // The helper runs as the shell user, where hidden APIs are reachable on purpose
        // (scrcpy-style reflection); release builds would otherwise fail on it.
        disable += "BlockedPrivateApi"
    }

    buildFeatures {
        aidl = true // the app <-> helper Binder interfaces in src/main/aidl
        buildConfig = true // BuildConfig.APPLICATION_ID, for Ids.kt
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Only the JVM tests of the pure notification logic (src/test); the app itself has no dependencies.
    testImplementation("junit:junit:4.12")
}

