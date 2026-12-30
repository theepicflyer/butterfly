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
// download it to ~/.cache/butterfly-lm and unpack it into build/lm. Distilled by
// tools/lm/distill_lm.py, packaged by tools/lm/build_lm.py.
val lmName = "butterfly-lm-3"
val lmLabel = "Butterfly 44M"
val lmUrl = "https://github.com/theepicflyer/butterfly/releases/download/lm-3/$lmName.zip"
val lmSha256 = "939d65bd40348fc38602f39ea18a661f0d522d8df1170f4438557ca4777dc5cf"
val lmBytes = 45_131_243L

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

// The model runtime (src/main/cpp) built for this machine, so unit tests run the real model. The
// plain kernel gives the same bits as the phone's dot-product kernel (see lm.c). Linux only (CI
// and the owner's machine): another OS needs its own include directory and library name.
val hostLm = layout.buildDirectory.file("host-lm/libbutterflylm.so")
val buildHostLm by tasks.registering(Exec::class) {
    val src = file("src/main/cpp")
    val jdk = System.getProperty("java.home")
    inputs.dir(src)
    outputs.file(hostLm)
    doFirst { hostLm.get().asFile.parentFile.mkdirs() }
    commandLine(
        "cc", "-O3", "-march=native", "-ffp-contract=off", "-shared", "-fPIC",
        "-I$jdk/include", "-I$jdk/include/linux",
        "$src/lm.c", "$src/lm_dot.c", "$src/lm_jni.c", "-o", hostLm.get().asFile.path, "-lm",
    )
}

android {
    namespace = "io.github.theepicflyer.butterfly"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.theepicflyer.butterfly"
        minSdk = 29
        targetSdk = 36
        versionCode = 40
        versionName = "0.19.2"

        // The model runtime is the only native code: 64-bit ARM, every phone since about 2015.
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

    // The language model runtime (src/main/cpp).
    ndkVersion = "28.2.13676358"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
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
            it.dependsOn(unpackLm, buildHostLm)
            it.systemProperty("lm.native", hostLm.get().asFile.path)
            // -Dlm.dir=/path/to/unpacked/package and -Dlm.zip=... test another model package.
            it.systemProperty("lm.dir", System.getProperty("lm.dir") ?: lmDir.get().asFile.path)
            it.systemProperty("lm.zip", System.getProperty("lm.zip") ?: lmZip.path)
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
    // How password managers' suggestions look in the keyboard's bar.
    implementation("androidx.autofill:autofill:1.3.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
}
