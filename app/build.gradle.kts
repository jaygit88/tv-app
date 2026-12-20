plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uk.tvguide"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.tvguide"
        minSdk = 26
        targetSdk = 35
        // Every GitHub build gets a higher number, so the app can tell when an update is newer.
        val build = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionCode = build
        versionName = "1.0.$build"

        // Where the app looks for updates (GitHub releases of this repository).
        buildConfigField("String", "UPDATE_REPO", "\"jaygit88/tv-app\"")
        // Optional read-only token, only needed while the repository is private.
        buildConfigField("String", "UPDATE_TOKEN", "\"${System.getenv("UPDATE_TOKEN") ?: ""}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    // The same key must sign every version, or Android refuses to install updates over the
    // old app. The key file is in the repository, locked with a password kept as a secret.
    val signingPassword = System.getenv("SIGNING_PASSWORD")
    signingConfigs {
        create("release") {
            storeFile = rootProject.file("signing/release.p12")
            storeType = "pkcs12"
            storePassword = signingPassword
            keyAlias = "tvguide"
            keyPassword = signingPassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (signingPassword.isNullOrEmpty()) {
                logger.warn("SIGNING_PASSWORD not set: release APK signed with the debug key and can't update an installed copy")
                signingConfigs.getByName("debug")
            } else {
                signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("androidx.tvprovider:tvprovider:1.0.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
