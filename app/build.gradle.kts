import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.theepicflyer.butterfly"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.theepicflyer.butterfly"
        minSdk = 29
        targetSdk = 36
        versionCode = 20
        versionName = "0.11.0"
    }

    buildFeatures {
        compose = true
    }

    signingConfigs {
        // A fixed, checked-in key so every build (local or CI) can update the installed app.
        // It is a development key, not a secret.
        create("shared") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2g"
            it.systemProperty("tune", System.getProperty("tune") ?: "false")
            System.getProperty("grid")?.let { g -> it.systemProperty("grid", g) }
            System.getProperty("replay")?.let { r -> it.systemProperty("replay", r) }
            System.getProperty("explain")?.let { x -> it.systemProperty("explain", x) }
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // The settings screen uses Compose; the keyboard itself is plain Views.
    implementation(platform("androidx.compose:compose-bom:2026.03.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.12.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
}
