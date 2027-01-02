plugins {
    id("com.android.application")
}

android {
    namespace = "dev.niro.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.niro.phone"
        minSdk = 30
        targetSdk = 36
        // Grows with every commit, so a newer app installs over an older one.
        versionCode = providers.exec {
            commandLine("git", "rev-list", "--count", "HEAD")
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim().toIntOrNull() ?: 1
        versionName = rootDir.resolve("../VERSION").readText().trim() // Niro's own, raised with scripts/set-version.sh
    }

    // Release key, from the environment of scripts/release.sh (never stored in the repo). Without it,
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
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
            manifestPlaceholders["appLabel"] = "Niro Control"
        }
        // "Niro Control Dev": installs beside the released app, so a development build never replaces the
        // phone app used day to day.
        debug {
            applicationIdSuffix = ".dev"
            manifestPlaceholders["appLabel"] = "Niro Control Dev"
        }
    }

    buildFeatures {
        buildConfig = true
    }

    // The phone's own settings can give Niro another language than the rest (res/resources.properties says which is the main one).
    androidResources {
        generateLocaleConfig = true
    }

    // The licences of what the app carries travel with it: "About these icons" shows them.
    sourceSets["main"].assets.srcDir("../LICENSES")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Only the JVM tests of the pure notification logic (src/test); the app itself has no dependencies.
    testImplementation("junit:junit:4.12")
}

