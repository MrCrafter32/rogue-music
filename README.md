# Rogue Music

[![GitHub stars](https://img.shields.io/github/stars/MrCrafter32/rogue-music?style=flat)](https://github.com/MrCrafter32/rogue-music/stargazers)
![README views](https://komarev.com/ghpvc/?username=MrCrafter32-rogue-music&label=README%20views&color=526ba6)

Rogue is an independent Android player for YouTube Music. Search as you type, build a queue, and scroll from the album cover into synced karaoke lyrics. The animated background takes its colors from the current artwork.

[Download the latest APK](https://github.com/MrCrafter32/rogue-music/releases/latest) · [Build the app](#build-the-app) · [Product roadmap](ROADMAP.md) · [Report an issue](https://github.com/MrCrafter32/rogue-music/issues)

## Screenshots

| Home | Search | Now Playing | Queue |
| :---: | :---: | :---: | :---: |
| ![Home feed with music recommendations](docs/screenshots/home.png) | ![Album results for Fred again..](docs/screenshots/search.png) | ![Playing ten by Fred again.. and Jozzy](docs/screenshots/now-playing.png) | ![Current song and upcoming tracks](docs/screenshots/queue.png) |

| Library | Album | Playlist |
| :---: | :---: | :---: |
| ![Liked songs in Library](docs/screenshots/library.png) | ![Avicii Forever album and track list](docs/screenshots/album.png) | ![Pop’s Biggest Hits playlist](docs/screenshots/playlist.png) |

## Listening with Rogue

- **Search** for songs, albums, artists, and playlists without signing in. Open a song’s menu to play it next or add it to the end of the queue.
- **Home and Library** use your signed-in YouTube Music account. Home keeps the provider’s recommendation order. Library includes liked songs, saved playlists, albums, and listening history.
- **Now Playing** shares one queue with the mini-player, notification, and lock screen. Scroll down to follow lyrics. Scroll manually within the lyrics to pause tracking, then tap **Resume auto-scroll** to return to the current line.
- **Account** shows your connected profile and lets you change Autoplay or reorder lyrics sources. Better Lyrics, Unison, and LRCLIB offer different timing detail depending on the song.

Locking the phone or switching apps keeps playback running. Swiping Rogue away from Recents stops playback and saves the queue and position for the next launch.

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
| [Rust core](core/src) | Search, account browsing, stream resolution, radio queues, and lyrics parsing |
| [Android app](app/src/main/java/music/rogue/android) | Kotlin and Jetpack Compose screens, artwork, animation, and Android sign-in |
| [Playback service](app/src/main/java/music/rogue/android/PlaybackService.kt) | Media3 playback, media session controls, retries, and queue restoration |
| [Gradle build](app/build.gradle.kts) | Cross-compiles Rust with cargo-ndk and generates Kotlin bindings with UniFFI |

### Test the core

Run the unit tests without an Android device. The search example makes a live network request.

```sh
cargo test --locked --manifest-path core/Cargo.toml --lib
cargo run --locked --manifest-path core/Cargo.toml --example search -- "Daft Punk One More Time"
```

## Account and data

Open **Account** and choose **Sign in with YouTube Music**. Google handles sign-in in an Android WebView. After a verification prompt, return to Rogue so it can confirm the session automatically. Sign out from Account to clear the WebView session.

Rogue stores playback state and preferences on the device. Enabled lyrics providers receive track information to find matching lyrics. Keep cookies, session headers, and private account details out of bug reports.

Rogue is an independent project unaffiliated with Google or YouTube. Stream availability, account responses, and lyrics coverage depend on external services. When reporting playback issues, include the device, Android version, build variant, and steps to reproduce.

## Star history

[![Rogue Music GitHub stars over time](https://api.star-history.com/svg?repos=MrCrafter32/rogue-music&type=Date)](https://www.star-history.com/#MrCrafter32/rogue-music&Date)

[Material Symbols license](app/src/main/assets/licenses/material-symbols.txt)
