# Developer guide

[Return to the README](../README.md)

## Build the app

Rogue targets ARM64 phones and x86-64 emulators running Android 7.0 or newer. Install Git, JDK 17, Rust with rustup, and the Android SDK. Set `JAVA_HOME` and `ANDROID_HOME`, and make sure Cargo, SDK command-line tools, and platform-tools are on your PATH.

```sh
git clone https://github.com/MrCrafter32/rogue-music.git
cd rogue-music
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0" "ndk;28.2.13676358"
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows, use `.\gradlew.bat` in place of `./gradlew`. Connect a device with debugging enabled or start an emulator before installing.

For scrolling and playback tests, run `./gradlew :app:assemblePreview`. The resulting `app/build/outputs/apk/preview/app-preview.apk` uses release settings and the local debug signing key. It is intended for device testing.

## How it works

| Component | Responsibility |
| --- | --- |
| [Rust core](../core/src) | Search, account browsing, stream resolution, radio queues, and lyrics parsing |
| [Android app](../app/src/main/java/music/rogue/android) | Kotlin and Jetpack Compose screens, artwork, animation, and Android sign-in |
| [Playback service](../app/src/main/java/music/rogue/android/PlaybackService.kt) | Media3 playback, media session controls, retries, and queue restoration |
| [Gradle build](../app/build.gradle.kts) | Cross-compiles Rust with cargo-ndk and generates Kotlin bindings with UniFFI |

### Test the core

Run the unit tests without an Android device. The search example makes a live network request.

```sh
cargo test --locked --manifest-path core/Cargo.toml --lib
cargo run --locked --manifest-path core/Cargo.toml --example search -- "Daft Punk One More Time"
```

[Material Symbols license](../app/src/main/assets/licenses/material-symbols.txt)
