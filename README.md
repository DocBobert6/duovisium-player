# DuoVisium Player

A lightweight video player for Android, built around one idea: your films,
shown at the aspect ratio they were made in, with as little app in the way
as possible.

## What it does today (0.2.0)

- Plays local video files, and appears in Android's **Open with** list.
- Hardware video decoding. Audio the phone cannot decode itself — DTS,
  TrueHD, AC3, E-AC3, ALAC, FLAC and friends — is decoded by the bundled
  FFmpeg audio decoder (Jellyfin's Media3 extension), used only as a
  fallback when the platform decoder cannot handle a track.
- Every aspect ratio fits the screen by default. Black bars baked into a
  file are detected (sustained and symmetric bars only) and cropped, with
  a manual override in the player.
- Resume: paused videos wait for you on the home screen.
- Poster library: add folders, browse films with posters (embedded art,
  a sidecar `poster.jpg`, or a frame from the film). Posters are
  downscaled once and cached under a hard cap (each at most 40 KB,
  at most 500 posters / 20 MB total).
- Folders are playlists: tapping a film plays only that film and stops;
  **Play folder** queues the folder in order with auto-next.
- Direct stream URLs (.m3u8 and friends) can be opened and are kept on
  the home screen. No network shares.
- Nothing runs in the background. No account, no sync, no tracking, no ads.

## Honest ceilings

- There is no software video decoding. A video codec your phone's hardware
  cannot decode will not play, and the app says so plainly.
- This is an early build. Online poster lookup is not present yet (it will be opt-in only).
  The 2:1 Cinema Mode with its cinema audio, full subtitle controls,
  chapters, gestures and picture-in-picture are planned and not yet present.
- Phone first. There is no TV version.

## Building

Requires JDK 17 and the Android SDK (compileSdk 35).

```
gradle :app:assembleRelease
```

CI runs the unit tests, a Robolectric startup gate, and a dex-register
guard (no app method may exceed 255 registers) on every push.

## Licence

GPL-3.0. The FFmpeg audio decoder is
[jellyfin-androidx-media](https://github.com/jellyfin/jellyfin-androidx-media),
also GPL-3.0. Playback is built on
[AndroidX Media3](https://github.com/androidx/media) (Apache-2.0).
