import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// ---- Rust core build + UniFFI bindings -------------------------------------------------

val repoRoot: File = rootProject.projectDir
val homeDir: File = File(System.getProperty("user.home"))
val cargoBinDir: File = File(homeDir, ".cargo/bin")

fun findCargo(): String {
    System.getenv("CARGO")?.takeIf { it.isNotBlank() }?.let { return it }
    val local = File(cargoBinDir, "cargo")
    if (local.canExecute()) return local.absolutePath
    return "cargo"
}

fun findAndroidNdk(): File? {
    System.getenv("ANDROID_NDK_HOME")?.takeIf { it.isNotBlank() }?.let { return File(it) }
    System.getenv("ANDROID_NDK_ROOT")?.takeIf { it.isNotBlank() }?.let { return File(it) }
    val sdk = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: return null
    val ndkRoot = File(sdk, "ndk")
    if (!ndkRoot.isDirectory) return null
    return ndkRoot.listFiles { file -> file.isDirectory }?.maxByOrNull { it.name }
}

fun rustEnvironment(): Map<String, String> {
    val env = mutableMapOf<String, String>()
    val pathEntries = listOfNotNull(
        cargoBinDir.takeIf { it.isDirectory }?.absolutePath,
        System.getenv("PATH"),
    )
    env["PATH"] = pathEntries.joinToString(File.pathSeparator)
    findAndroidNdk()?.let { env["ANDROID_NDK_HOME"] = it.absolutePath }
    return env
}

val generatedUniffiDir = layout.buildDirectory.dir("generated/uniffi")
val generatedJniLibsDir = layout.buildDirectory.dir("generated/jniLibs")
val hostCoreLib = repoRoot.resolve("target/debug/libduedash_core.so")
val rustSources = repoRoot.resolve("crates/duedash-core/src")
val rustInputs = listOf(
    repoRoot.resolve("Cargo.toml"),
    repoRoot.resolve("Cargo.lock"),
    repoRoot.resolve("crates/duedash-core/Cargo.toml"),
    repoRoot.resolve("crates/duedash-core/uniffi.toml"),
    repoRoot.resolve("crates/duedash-core-cdylib/Cargo.toml"),
)

val cargoHostDebug = tasks.register<Exec>("cargoHostDebug") {
    group = "rust"
    description = "Builds the host debug core library for bindings and JVM tests"
    workingDir(repoRoot)
    environment(rustEnvironment())
    inputs.files(rustSources, rustInputs)
    outputs.file(hostCoreLib)
    commandLine(findCargo(), "build", "-p", "duedash-core-cdylib")
}

val uniffiBindings = tasks.register<Exec>("uniffiBindings") {
    group = "rust"
    description = "Generates Kotlin UniFFI bindings from the core library metadata"
    dependsOn(cargoHostDebug)
    workingDir(repoRoot)
    environment(rustEnvironment())
    inputs.file(hostCoreLib)
    inputs.files(rustInputs)
    outputs.dir(generatedUniffiDir)
    doFirst {
        delete(generatedUniffiDir)
    }
    commandLine(
        findCargo(), "run", "-q", "-p", "duedash-core",
        "--features", "cli", "--bin", "uniffi-bindgen", "--",
        "generate", "--no-format",
        "--library", hostCoreLib.absolutePath,
        "--language", "kotlin",
        "--out-dir", generatedUniffiDir.get().asFile.absolutePath,
    )
}

val cargoAndroidRelease = tasks.register<Exec>("cargoAndroidRelease") {
    group = "rust"
    description = "Cross-compiles the core for arm64-v8a and x86_64 into generated jniLibs"
    workingDir(repoRoot)
    environment(rustEnvironment())
    inputs.files(rustSources, rustInputs)
    outputs.dir(generatedJniLibsDir)
    doFirst {
        delete(generatedJniLibsDir)
    }
    commandLine(
        findCargo(), "ndk",
        "-t", "arm64-v8a", "-t", "x86_64",
        "-o", generatedJniLibsDir.get().asFile.absolutePath,
        "build", "--release", "-p", "duedash-core-cdylib",
    )
}

// Generated Kotlin participates in every variant; generated .so files are packaged by
// the merge*JniLibFolders tasks. Host unit tests use the host debug library via JNA.
tasks.configureEach {
    when {
        name.startsWith("compile") && name.endsWith("Kotlin") -> dependsOn(uniffiBindings)
        name.startsWith("merge") && name.endsWith("JniLibFolders") -> dependsOn(cargoAndroidRelease)
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(cargoHostDebug)
    systemProperty("uniffi.component.duedash_core.libraryOverride", hostCoreLib.absolutePath)
    systemProperty("jna.library.path", hostCoreLib.parentFile.absolutePath)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

fun signingValue(key: String, env: String): String? =
    System.getenv(env) ?: keystoreProperties.getProperty(key)

android {
    namespace = "com.duedash.app"

    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.duedash.app"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            val storePath = signingValue("storeFile", "DUEDASH_KEYSTORE")
            if (storePath != null) {
                storeFile = rootProject.file(storePath)
                storePassword = signingValue("storePassword", "DUEDASH_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "DUEDASH_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "DUEDASH_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (signingValue("storeFile", "DUEDASH_KEYSTORE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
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

    sourceSets {
        getByName("main") {
            kotlin.directories.add(generatedUniffiDir.get().asFile.absolutePath)
            jniLibs.directories.add(generatedJniLibsDir.get().asFile.absolutePath)
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.biometric)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    // JNA's AAR supplies Android native dispatch libraries; the plain jar is used by host tests.
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.jna)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
