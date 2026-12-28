# BoltDM

**BoltDM** is a native Android multi-threaded download manager and built-in offline media player written in **Kotlin** and **Jetpack Compose**.

## Features

### Multi-Engine Download Manager
- **Multi-Threaded HTTP Range Downloader**: Splits range-capable files into 1–16 parallel connections using `RandomAccessFile` with persistent per-segment byte tracking in Room for exact Pause & Resume.
- **Parallel HLS (`.m3u8`) Stream Downloader**: Parses master/media playlists, selects quality variants, supports AES-128 decryption, caches completed segments for resumability, and merges streams cleanly.
- **Video Site Extractor & Webpage Media Sniffer**: Integrates `yt-dlp` + FFmpeg with automatic updates and falls back to an off-screen Chromium WebView network & DOM media sniffer to capture `.m3u8` / `.mp4` / audio streams with cookies and referer headers.
- **Background Foreground Service**: Live progress, speed, and Pause All notification controls, Share-to-App intent handling, Smart Clipboard link detection, and Scoped Storage publishing to `Downloads/BoltDM/`.

### Built-In Video Player
- Powered by **AndroidX Media3 (ExoPlayer)** with auto-landscape, orientation lock/toggle, and immersive fullscreen.
- **Gesture Controls**: Swipe left for screen brightness, swipe right for volume, swipe horizontally to seek, and double-tap left/right for `±10s`.
- **Picture-in-Picture (PiP)**: On-demand PiP button and configurable Auto-PiP on Home (defaults to pausing video when leaving the app).
- **Pro Controls**: Screen lock, aspect ratio modes (`Fit`, `Crop`, `Stretch`, `Fill Width`), playback speed (`0.5x`–`2.0x`), repeat modes, and embedded audio/subtitle track picker.

### Built-In Music Player & Hardware Equalizer
- **Real Audio Metadata & Cover Art**: Extracts ID3/Vorbis/MP4/FLAC tags (title, artist, album, duration, codec, sample rate, bitrate) and embedded album artwork with dynamic dominant-color ambient theming.
- **Hardware 5-Band Equalizer**: Live cubic-Bezier EQ response curve, 9 presets (*Flat, Bass Boost, Treble Boost, Vocal, Rock, Pop, Jazz, Classical, Electronic*), Bass Boost, and 3D Virtualizer attached to ExoPlayer's audio session.
- **Lock Screen & Notification Controls**: Media3 `MediaSession` foreground playback service with cover art, interactive seekbar, and Previous / Play-Pause / Next / Close actions.
- **Device Folder Browser**: Pick any folder on your phone via Android's Storage Access Framework (SAF) to browse and play existing local videos and music alongside your downloads.

## Tech Stack
- **Language & UI**: Kotlin 2.0, Jetpack Compose (Material 3)
- **Persistence**: Room (KSP), DataStore Preferences
- **Networking**: OkHttp 4, Kotlin Coroutines
- **Media & Extraction**: AndroidX Media3 (ExoPlayer + MediaSession), `youtubedl-android` (`yt-dlp` + FFmpeg), Android `AudioEffect` (Equalizer, BassBoost, Virtualizer)

## Building
1. Open the project in **Android Studio** (JDK 17+ and Android SDK 35 required).
2. Run unit tests:
   ```bash
   gradle testDebugUnitTest
   ```
3. Build a debug APK:
   ```bash
   gradle assembleDebug
   ```
   Output APK: `app/build/outputs/apk/debug/app-debug.apk`.
