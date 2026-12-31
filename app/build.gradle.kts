import java.util.Properties

plugins {
    id("com.android.application")
}

// Release key and passwords, in signing/ (not versioned).
val signingFile = rootProject.file("signing/keystore.properties")
val signingProperties = Properties().apply { if (signingFile.exists()) signingFile.inputStream().use(::load) }

android {
    namespace = "es.rs1.iptv"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "es.rs1.iptv"
        minSdk = 21 // Android 5.0
        targetSdk = 36
        versionCode = 12
        versionName = "1.8.0"
    }

    signingConfigs {
        if (signingFile.exists()) create("release") {
            storeFile = rootProject.file(signingProperties.getProperty("storeFile"))
            storePassword = signingProperties.getProperty("storePassword")
            keyAlias = signingProperties.getProperty("keyAlias")
            keyPassword = signingProperties.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Without the release key, the debug one is used so that the APK can still be installed.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    androidResources {
        // Only the languages of the app: the libraries bring texts in dozens of them.
        localeFilters += listOf("en", "es", "fr")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    // Encrypted data for Google Play: here it would only take up space.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        // Newer versions of these libraries require Android 6 or later.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "OldTargetApi")
    }
}

dependencies {
    // Latest versions that still support Android 5.0 (API 21).
    val media3 = "1.8.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-rtsp:$media3")
    implementation("androidx.media3:media3-exoplayer-smoothstreaming:$media3")
    // The only one with native code; it adds less than 200 KB.
    implementation("androidx.media3:media3-datasource-rtmp:$media3")
    implementation("androidx.media3:media3-ui:$media3")

    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("com.google.android.material:material:1.13.0")

    testImplementation("junit:junit:4.13.2")
}
