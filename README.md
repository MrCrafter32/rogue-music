# Rogue Music

[![GitHub stars](https://img.shields.io/github/stars/MrCrafter32/rogue-music?style=flat)](https://github.com/MrCrafter32/rogue-music/stargazers)
![README views](https://komarev.com/ghpvc/?username=MrCrafter32-rogue-music&label=README%20views&color=526ba6)

Rogue is an independent Android player for YouTube Music. Search as you type, build a queue, and scroll from the album cover into synced karaoke lyrics. The animated background takes its colors from the current artwork.

[Download the latest APK](https://github.com/MrCrafter32/rogue-music/releases/latest) · [Developer guide](docs/DEVELOPMENT.md) · [Product roadmap](#product-roadmap) · [Report an issue](https://github.com/MrCrafter32/rogue-music/issues)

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

## Account and data

Open **Account** and choose **Sign in with YouTube Music**. Google handles sign-in in Rogue. After a verification prompt, return to Rogue so it can confirm the session automatically. Sign out from Account to clear your local sign-in session.

Rogue stores playback state and preferences on the device. Enabled lyrics providers receive track information to find matching lyrics. Keep cookies, session headers, and private account details out of bug reports.

Rogue is an independent project unaffiliated with Google or YouTube. Stream availability, account responses, and lyrics coverage depend on external services. When reporting playback issues, include the device, Android version, build variant, and steps to reproduce.

## Product roadmap

The next priority is reliable listening across long queues, network changes, and app restarts. Later milestones are proposals, ordered by the listening problems they address. Dates depend on device testing and provider support.

### Available today

- Live search and personalized YouTube Music Home and Library
- Background playback, Android media controls, queue editing, Autoplay, and position restore
- Artwork-driven themes, synced karaoke lyrics, translation, and configurable lyrics sources
- Account profile, automatic session checks after Google verification, and playback settings

### Next · Reliability and performance

- [ ] Measure first-scroll frame times across several devices and long playlists. Check that pagination preserves order and never repeats or drops a page.
- [ ] Exercise manual and Autoplay queues through loss of connectivity, expired streams, and reconnection. Keep the current position and prevent retry loops.
- [ ] Verify queue restoration after process recreation, removal from Recents, and a device restart.
- [ ] Test session expiry, canceled verification, and switching between Google profiles. Keep account data isolated.

**Ready when** a repeatable device test covers these cases and records frame timing, track counts, queue order, and playback recovery.

### Then · Discovery

- [ ] Add search suggestions and recent searches with a clear-history action.
- [ ] Build artist pages with top songs, albums, and related artists.
- [ ] Add song and artist radio, moods, and Explore using provider recommendations.

**Ready when** listeners can go from a search suggestion to an artist’s catalog and start a radio queue without losing their place.

### Later · Playback and personalization

- [ ] Add audio quality selection, playback speed, a sleep timer, and equalizer controls.
- [ ] Evaluate gapless playback, crossfade, and volume normalization against battery use and audio continuity.
- [ ] Add theme choices, background motion controls, and adjustable lyric size and blur.

**Ready when** settings persist across launches and behave consistently in the app and during background playback.

### Research · Offline listening and Android integration

- [ ] Index local music and support playback of user-owned files offline.
- [ ] Assess downloads for sources that permit offline storage, including storage limits and removal controls.
- [ ] Explore home screen widgets, shared music links, Bluetooth behavior, and Android Auto compatibility.

## Star history

[![Rogue Music GitHub stars over time](https://api.star-history.com/svg?repos=MrCrafter32/rogue-music&type=Date)](https://www.star-history.com/#MrCrafter32/rogue-music&Date)
