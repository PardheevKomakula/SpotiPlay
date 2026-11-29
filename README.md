<div align="center">

# 🎵 SpotiPlay

**A native Jetpack Compose Spotify client for Android powered by a headless GeckoView playback engine & Pathfinder GraphQL.**

[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![GeckoView](https://img.shields.io/badge/Engine-GeckoView%20153-FF7139?style=for-the-badge&logo=firefox&logoColor=white)](https://mozilla.github.io/geckoview/)
[![Release](https://img.shields.io/github/v/release/PardheevKomakula/SpotiPlay?style=for-the-badge&color=1DB954&label=Latest%20Release)](https://github.com/PardheevKomakula/SpotiPlay/releases/latest)

[🌐 Download Website](https://pardheevkomakula.github.io/SpotiPlay/) • [📥 Releases](https://github.com/PardheevKomakula/SpotiPlay/releases/latest) • [✨ Features](#-features) • [🏗️ Architecture](#️-architecture) • [🛠️ Build from Source](#️-build-from-source)

</div>

---

## 📥 Download

Grab the APK built for your device's CPU architecture from [**GitHub Releases**](https://github.com/PardheevKomakula/SpotiPlay/releases/latest):

| Architecture | Device Compatibility | Direct Download |
|---|---|---|
| **`arm64-v8a`** *(ARMv8)* | Most modern Android phones (2017+) — **Recommended** | [**Download ARM64 APK**](https://github.com/PardheevKomakula/SpotiPlay/releases/latest/download/app-arm64-v8a-release.apk) |
| **`armeabi-v7a`** *(ARMv7)* | Older / budget 32-bit Android devices | [**Download ARMv7 APK**](https://github.com/PardheevKomakula/SpotiPlay/releases/latest/download/app-armeabi-v7a-release.apk) |
| **`x86_64`** | Android Emulators, Chromebooks & x86 tablets | [**Download x86_64 APK**](https://github.com/PardheevKomakula/SpotiPlay/releases/latest/download/app-x86_64-release.apk) |

> [!TIP]
> Not sure which one to pick? Almost all Android phones made in the last 7+ years use **`arm64-v8a`**. Only choose `armeabi-v7a` for older 32-bit devices.

---

## ✨ Features

| Category | What You Get |
|---|---|
| **🎨 Native Material 3 UI** | Smooth, dark Spotify-style Jetpack Compose interface — Home shelves, Search with filters & history, Library (Liked Songs, Playlists, Albums, Artists), and Album/Artist/Playlist detail screens. |
| **⚡ Pathfinder GraphQL Engine** | Uses Spotify's internal Pathfinder GraphQL (`home`, `searchDesktop`, `libraryV3`, `fetchLibraryTracks`, `fetchPlaylist`, `getAlbum`, `queryArtistOverview`) with automatic `/v1/` REST fallback and `HTTP 401` token refresh retry. |
| **🎧 Headless GeckoView Audio** | Streams directly through a `1dp` headless GeckoView session with Widevine L3 DRM support and built-in ad-tracker blocking (`background.js` + `spoof.js`). |
| **🚀 Fast Song Switching** | Tries Spotify Connect (`PUT /me/player/play`) first, then in-page SPA routing (`SPA_PLAY`) to avoid full web-page reloads, falling back to `loadUri` only when needed. |
| **🎤 Full Player & Lyrics** | Swipe left/right on the mini-player to skip tracks, full-screen player with seek bar, shuffle/repeat, and live lyrics fetched from [**LRCLIB**](https://lrclib.net/). |
| **🔔 Background & Lock-Screen** | Foreground `MediaBrowserServiceCompat` + `MediaSessionCompat` controls with Coil-cached notification artwork. |
| **❄️ Instant Cold Starts** | Caches profile, Home shelves, and search history locally so the app opens straight into your content while the background engine refreshes. |

---

## 🏗️ Architecture

```text
SpotiPlay
├── app/src/main/assets/extension/
│   ├── manifest.json             # GeckoView WebExtension manifest
│   ├── background.js             # Ad/tracker blocking, token & Pathfinder hash+variable capture
│   └── spoof.js                  # Desktop fingerprint, SPA playback & DOM state bridge
└── app/src/main/java/com/project/lol/
    ├── SpotiPlayApp.kt           # GeckoRuntime lifecycle & WebExtension native messaging port
    ├── data/
    │   ├── SpotifyModels.kt      # Immutable data models (Track, Album, Artist, Playlist, Home, Library)
    │   └── SpotifyRepository.kt  # Pooled OkHttpClient, Pathfinder GraphQL, REST fallback & LRCLIB lyrics
    ├── engine/
    │   └── SpotifyEngine.kt      # Reactive StateFlows (auth, playback, hashes) & playback dispatcher
    ├── service/
    │   └── PlaybackService.kt    # Foreground MediaBrowserServiceCompat for background audio
    └── ui/
        ├── MainActivity.kt       # Headless GeckoView host, MediaSession & Coil notification art
        └── NativeSpotifyScreens.kt # Compose navigation, screens, swipeable mini-player & lyrics sheet
```

<details>
<summary><b>🧰 Tech Stack & Dependencies</b></summary>

| Component | Technology |
|---|---|
| **Language** | Kotlin (`JVM 17`) |
| **UI Framework** | Jetpack Compose + Material 3 |
| **Browser / DRM Engine** | Mozilla GeckoView (`153.0`) + Custom WebExtension |
| **Networking** | OkHttp (`4.12.0`) with shared `ConnectionPool` |
| **Image Caching** | Coil (`2.7.0`) |
| **Media Controls** | `androidx.media` (`MediaBrowserServiceCompat` + `MediaSessionCompat`) |
| **Lyrics Provider** | [LRCLIB API](https://lrclib.net/) |
| **SDK Targets** | `minSdk 26` (Android 8.0) • `targetSdk 35` • `compileSdk 36` |

</details>

---

## 🛠️ Build from Source

<details>
<summary><b>Click to expand build instructions</b></summary>

1. **Clone the repository**
   ```bash
   git clone https://github.com/PardheevKomakula/SpotiPlay.git
   cd SpotiPlay
   ```

2. **Open in Android Studio** (or ensure `local.properties` points to your Android SDK with JDK 17/21).

3. **Build & install Debug APK**
   ```powershell
   .\gradlew.bat installDebug
   ```

4. **Build minified Release APKs** (outputs `arm64-v8a`, `armeabi-v7a`, and `x86_64` split APKs in `app/build/outputs/apk/release/`)
   ```powershell
   .\gradlew.bat assembleRelease
   ```

</details>

---

## ⚠️ Disclaimer

> [!NOTE]
> SpotiPlay is built for educational and personal research purposes only. It is not affiliated with, endorsed by, or connected to Spotify AB. All trademarks and copyrights belong to their respective owners.
