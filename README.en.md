# Pluma Files

**Browse, light as a feather** 🪶

Version **1.1.4** — open source under GPL-3.0
(with the UnRAR notice).

A fast, lightweight file explorer for Android: under
6 MB, no ads, no accounts, no internet and no
tracking. File engine in **Rust**, UI in **Kotlin**
views, bridged with UniFFI.

[Leer en español](README.md)


## Screenshots

| Home | Music | Equalizer |
|---|---|---|
| ![Home](docs/capturas/inicio.png) | ![Music](docs/capturas/musica.png) | ![Equalizer](docs/capturas/ecualizador.png) |

| Synced lyrics | Video | Archive |
|---|---|---|
| ![Lyrics](docs/capturas/letra-sincronizada.png) | ![Video](docs/capturas/video.png) | ![Archive](docs/capturas/comprimido.png) |

## Features

- **Full explorer:** instant categories (Images, Videos,
  Audio, Documents, Downloads, APK), folder albums,
  favorites on the home screen, Recents, Large files,
  trash with undo, local and whole-phone search,
  multi-select, copy, move, rename, share and
  pull-to-refresh. Lists remember where you were.
- **Archives as folders:** ZIP, RAR and 7z, including
  password-protected ones (ZipCrypto, AES, encrypted
  file names). Extract here or to a new folder, create
  ZIP choosing the destination —with optional AES-256
  password—, free-space warning before starting.
- **Music:** FLAC, MP3, AAC, OGG/Opus and WAV with its
  own player, background playback, synced lyrics
  (embedded or `.lrc`) cleaned of technical tags,
  queue, cover flip with track data, crossfade between
  songs, audio output indicator and a **Rust DSP
  equalizer**: 10 bands, preamp, bass/treble, balance,
  stereo width, 11 presets and a lookahead peak
  limiter that does not flatten the dynamics.
- **Video:** MKV, MP4, WebM and more with ExoPlayer,
  transparent controls, subtitles, audio tracks,
  double-tap ±10 s, swipe for previous/next and 2× by
  holding the edge.
- **Readers:** text and code with highlighting (Rust
  engine), PDF with pinch zoom, EPUB with chapters and
  adjustable font size, and a homegrown Rust Office
  reader for Word, Excel and PowerPoint in a
  page-fitted print view, with styled tables.
- **Images:** viewer with zoom, animated GIF, ICO,
  editor with crop, pen, blur and pixelate saving a
  new copy.
- **Extras:** duplicates with SHA-256, storage map,
  exportable backup of favorites and settings,
  configurable hidden files and a shareable crash
  diagnostic without personal paths.
- **Own audio engine (v1.1.4):** float 32 pipeline
  with a Rust FLAC/MP3 decoder (Android fallback),
  direct gain calibrated per output (USB DAC, cable,
  Bluetooth, speaker), preamp 0 to +18 dB raising the
  whole song, ±15 dB bands, bass/treble that keep the
  voice clean, a limiter that only catches peaks,
  hi-res output when Android grants the direct route,
  fluid word-by-word lyrics, multi-color cover
  theming and a widget with cover and progress. No
  normalizer.
- **On-disk index (v1.1.3):** whole-phone search,
  Recents and Large files answer instantly when the
  app reopens, without rescanning everything; a
  background scan reconciles, and a stale or corrupt
  index discards itself.
- **Music library (v1.1.2):** your own playlists opening
  as a page with their songs and cover thumbnails
  (+ button in the player for favorites/playlists,
  promo-style sheet to create a playlist),
  favorites, most played, history, artist/album
  browsing, listening stats, a drag-to-reorder queue
  saved across restarts, cover swipe, cover-based
  theming, smart shuffle, pause/resume fade, gapless
  playback with crossfade at 0, home-screen widget and
  Android Auto.
- **Navigation (v1.1.0):** fast-scroll side bar with a
  date bubble in photos, fingerprint-locked folders,
  dual panel on tablets and home-screen folder
  shortcuts.
- **Language, tags and batch rename:** full Spanish and
  English UI with a home-screen language picker, color
  tags for files and folders with a color filter (kept
  in backups) and batch renaming with pattern and
  numbering.

## Requirements

- Android 11 or newer (minSdk 30), arm64 processor.
- "All files access" permission to browse storage.
  Android still protects other apps' `Android/data`
  and `Android/obb`.

## Building

Open the project in Android Studio and build the debug
variant: the prebuilt Rust engine (`libpluma_core.so`)
is included, so Rust is not required. To rebuild the
engine, run `./build-rust.sh` with the Android NDK and
the `aarch64-linux-android` Rust target installed.

## License

GPL-3.0, see [LICENSE](LICENSE). Third-party notices,
including the UnRAR restriction (Pluma only reads and
extracts RAR, it never creates it), are in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Contributors

- **píxel (Muse AI)** 🐉 — lead development together with Kevin.
