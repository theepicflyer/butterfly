import java.net.URI
import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The language model package. It isn't in the APK: Settings links to this file and imports it
// after the browser downloads it, and only a file with this SHA-256 is accepted. Unit tests
// download it to ~/.cache/butterfly-lm and unpack it into build/lm. Fine-tuned by tools/lm/train_lm.py,
// packaged by tools/lm/build_lm.py.
val lmName = "butterfly-lm-2"
val lmLabel = "SmolLM2 135M, tuned"
val lmUrl = "https://github.com/theepicflyer/butterfly/releases/download/lm-2/$lmName.zip"
val lmSha256 = "0104f341794ffcf1fb7be5b155b84b7eb4717835e96e18ad033c67971655ef9e"
val lmBytes = 168_025_106L

val lmZip = File(System.getProperty("user.home"), ".cache/butterfly-lm/$lmName.zip")
val lmDir = layout.buildDirectory.dir("lm/$lmName")

fun sha256(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { input ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/** Downloads the model package for the tests. Without it (offline) the model's tests are skipped. */
val downloadLm by tasks.registering {
    outputs.file(lmZip)
    doLast {
        if (lmZip.exists() && sha256(lmZip) == lmSha256) return@doLast
        lmZip.parentFile.mkdirs()
        val part = File(lmZip.path + ".part")
        try {
            URI(lmUrl).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
            check(sha256(part) == lmSha256) { "checksum mismatch for $lmUrl" }
            part.renameTo(lmZip)
        } catch (e: Exception) {
            part.delete()
            logger.warn("Could not download the language model ($e); its tests will be skipped.")
        }
    }
}

val unpackLm by tasks.registering(Copy::class) {
    dependsOn(downloadLm)
    from({ if (lmZip.exists()) zipTree(lmZip) else files() })
    into(lmDir)
}

android {
    namespace = "io.github.theepicflyer.butterfly"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.theepicflyer.butterfly"
        minSdk = 29
        targetSdk = 36
        versionCode = 30
        versionName = "0.14.5"

        // ONNX Runtime's native library is the bulk of the APK; the phone is arm64.
        ndk { abiFilters += "arm64-v8a" }

        buildConfigField("String", "LM_NAME", "\"$lmName\"")
        buildConfigField("String", "LM_LABEL", "\"$lmLabel\"")
        buildConfigField("String", "LM_URL", "\"$lmUrl\"")
        buildConfigField("String", "LM_SHA256", "\"$lmSha256\"")
        buildConfigField("long", "LM_BYTES", "${lmBytes}L")
    }

    buildFeatures {
        compose = true
        buildConfig = true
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
            System.getProperty("promo")?.let { x -> it.systemProperty("promo", x) }
            it.dependsOn(unpackLm)
            // -Dlm.dir=/path/to/unpacked/package and -Dlm.zip=... test another model package.
            it.systemProperty("lm.dir", System.getProperty("lm.dir") ?: lmDir.get().asFile.path)
            it.systemProperty("lm.zip", System.getProperty("lm.zip") ?: lmZip.path)
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Unit tests run the real model with the desktop ONNX Runtime, not the Android one.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    // The settings screen uses Compose; the keyboard itself is plain Views.
    implementation(platform("androidx.compose:compose-bom:2026.03.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.12.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
}
