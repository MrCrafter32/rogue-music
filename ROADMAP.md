# Rogue Music product roadmap

The next priority is reliable listening across long queues, network changes, and app restarts. Later milestones are proposals, ordered by the listening problems they address. Dates depend on device testing and provider support.

## Available today

- Live search and personalized YouTube Music Home and Library
- Background playback, Android media controls, queue editing, Autoplay, and position restore
- Artwork-driven themes, synced karaoke lyrics, translation, and configurable lyrics sources
- Account profile, automatic session checks after Google verification, and playback settings

## Next · Reliability and performance

- [ ] Measure first-scroll frame times across several devices and long playlists. Check that pagination preserves order and never repeats or drops a page.
- [ ] Exercise manual and Autoplay queues through loss of connectivity, expired streams, and reconnection. Keep the current position and prevent retry loops.
- [ ] Verify queue restoration after process recreation, removal from Recents, and a device restart.
- [ ] Test session expiry, canceled verification, and switching between Google profiles. Keep account data isolated.

**Ready when** a repeatable device test covers these cases and records frame timing, track counts, queue order, and playback recovery.

## Then · Discovery

- [ ] Add search suggestions and recent searches with a clear-history action.
- [ ] Build artist pages with top songs, albums, and related artists.
- [ ] Add song and artist radio, moods, and Explore using provider recommendations.

**Ready when** listeners can go from a search suggestion to an artist’s catalog and start a radio queue without losing their place.

## Later · Playback and personalization

- [ ] Add audio quality selection, playback speed, a sleep timer, and equalizer controls.
- [ ] Evaluate gapless playback, crossfade, and volume normalization against battery use and audio continuity.
- [ ] Add theme choices, background motion controls, and adjustable lyric size and blur.

**Ready when** settings persist across launches and behave consistently in the app and during background playback.

## Research · Offline listening and Android integration

- [ ] Index local music and support playback of user-owned files offline.
- [ ] Assess downloads for sources that permit offline storage, including storage limits and removal controls.
- [ ] Explore home screen widgets, shared music links, Bluetooth behavior, and Android Auto compatibility.

[Return to the README](README.md)
