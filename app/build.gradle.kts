plugins {
    id("com.android.application") version "8.9.3"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
}

val rustCore = rootProject.layout.projectDirectory.dir("core")
val rustTargets = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
val nativeLibraries = layout.buildDirectory.dir("generated/rust/jniLibs")
val kotlinBindings = layout.buildDirectory.dir("generated/rust/kotlin")
val androidNdkVersion = "28.2.13676358"
val minimumAndroidApi = 24

android {
    namespace = "music.rogue.android"
    compileSdk = 35
    ndkVersion = androidNdkVersion

    defaultConfig {
        applicationId = "music.rogue.android"
        minSdk = minimumAndroidApi
        targetSdk = 35
        versionCode = 5
        versionName = "1.2.0"
        ndk.abiFilters += rustTargets.keys
    }

    buildTypes {
        create("preview") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    sourceSets.named("main") {
        java.srcDir(kotlinBindings)
        jniLibs.srcDir(nativeLibraries)
    }
    buildFeatures.compose = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin.jvmToolchain(17)

val compileRust by tasks.registering(Exec::class) {
    inputs.files(rustCore.file("Cargo.toml"), rustCore.file("Cargo.lock"), rustCore.dir("src"))
    inputs.property("ndkVersion", androidNdkVersion)
    inputs.property("minSdk", minimumAndroidApi)
    outputs.dir(nativeLibraries)
    workingDir(rustCore)
    val targets = rustTargets.keys.flatMap { listOf("-t", it) }
    commandLine(listOf("cargo", "ndk") + targets + listOf(
        "--platform", minimumAndroidApi.toString(), "-o", nativeLibraries.get().asFile.absolutePath,
        "build", "--release", "--locked",
    ))
    doFirst {
        val sdk = androidComponents.sdkComponents.sdkDirectory.get().asFile
        environment("ANDROID_NDK_HOME", sdk.resolve("ndk/$androidNdkVersion").absolutePath)
    }
}

val generateRustBindings by tasks.registering(Exec::class) {
    dependsOn(compileRust)
    val nativeLibrary = nativeLibraries.map { it.file("arm64-v8a/librogue_core.so") }
    inputs.file(nativeLibrary)
    inputs.file(rustCore.file("uniffi.toml"))
    outputs.dir(kotlinBindings)
    workingDir(rustCore)
    commandLine(
        "cargo", "run", "--locked", "--features", "bindings", "--bin", "generate-bindings", "--",
        "generate", "--library", nativeLibrary.get().asFile.absolutePath, "--language", "kotlin",
        "--config", "uniffi.toml", "--out-dir", kotlinBindings.get().asFile.absolutePath, "--no-format",
    )
}

tasks.named("preBuild") { dependsOn(generateRustBindings) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.media3:media3-exoplayer:1.7.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.7.1")
    implementation("androidx.media3:media3-session:1.7.1")
    implementation("androidx.palette:palette:1.0.0")
    implementation("androidx.compose.material:material-icons-core")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("net.java.dev.jna:jna:5.17.0@aar")
}
