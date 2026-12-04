# GlassPlayer

**A standalone 4K HDR Android TV & Google TV media player with Bring-Your-Own Cloud (Real-Debrid) & Addon support.**

GlassPlayer v3.3.1 pairs a **Minimal Glass TV Hub** (TMDB metadata discovery, Streaming Provider Filter Strip, Quality Radar, Smart Play stream ranking, Bring-Your-Own Real-Debrid Cloud & Stremio-protocol addon support, OpenAI Voice AI, and 3-tier Grounded Scene Jumping) with a **Media3 (ExoPlayer) native 4K HDR10/HDR10+ + automatic `libmpv` fallback** playback engine. Launching GlassPlayer from external apps still opens directly into the player with full resume handoff.

`v3.3.1` · `minSdk 26` · Kotlin + Jetpack Compose · MIT licensed

> **Notice:** GlassPlayer is a clean media player and does not host, index, or provide any media content. Users are solely responsible for the cloud accounts, API keys, and third-party addons they connect.
>
> **TMDB Attribution:** This product uses the TMDB API but is not endorsed or certified by TMDB.

## Highlights in v3.3.1

- **Bring-Your-Own Cloud & Addons (Zero-Typing Setup).** Connect Real-Debrid either by pasting your private API key (`real-debrid.com/apitoken`) in the local **Phone LAN Config Server** (`http://<tv-ip>:8765`) or via one-tap OAuth2 Device Code QR in Settings. Configure your own TMDB, OpenAI, SubDL, OpenSubtitles, Trakt, and Stremio-compatible addon URLs from your phone — encrypted at rest with Android Keystore AES-GCM, with zero hardcoded third-party scrapers.
- **Quality Radar (Watch for 4K) & CAM Filter.** Add upcoming or low-quality titles to **Quality Radar** (`Watch for 4K`) so GlassPlayer automatically alerts you on the Home screen when a clean 4K release is available. Optionally hide CAM/TS/Screener streams or keep them demoted with a clear `⚠ CAM / Low Quality` label.
- **Display-Aware HDR Ranking (Samsung HDR10+ & Dolby Vision TV).** Choose your TV's HDR profile in Settings: Samsung HDR10+ mode prioritizes HDR10+ and Hybrid HDR+DV releases while avoiding DV-only streams; Dolby Vision TV mode scores native DV streams equally high.
- **OpenAI Voice AI, Grounded Scene Jumping & Spoiler-Gated Ending Explainer.** Speak from the Home **Ask GlassPlayer...** pill, Poster Grid follow-up bar, or Player HUD mic pill (`gpt-4o-mini-transcribe` + `gpt-4.1-mini` Structured Outputs, with Android `RecognizerIntent` fallback). Jump straight to named moments via **3-Tier Grounded Scene Jumping** (MKV Chapters → Compressed 30s Subtitle Transcripts → Structural Runtime Estimate), or ask for a 3-bullet spoiler-gated ending explanation.
- **Night Mode & Sleep Timer.** One-tap **Night Mode** combines Dialogue Boost with dimmed Soft-HDR subtitles for late-night viewing, alongside a built-in **Sleep Timer** (`30 min`, `60 min`, or `End of Episode`).
- **X-Ray Cast Overlay & In-Player Controls.** Inspect the cast over the paused frame via **X-Ray Cast**, hot-swap stream sources without leaving playback, browse and download online subtitles mid-play, and enjoy automatic **Skip Intro / Skip Recap** (MKV chapters + IntroDB) and **Up Next** auto-play with per-show remembered audio/subtitle preferences.
- **Wire-Byte & Memory Optimization.** Shared HTTP/2 connection pooling with transparent gzip, ETag/TTL response caching, single-request TMDB `append_to_response` hydration (including Collections & latest aired episode badges), and bounded Coil 3 memory (48 MiB) & disk (100 MiB) caches so UI browsing never competes with 4K video buffers.
- **Order Now via Phone QR.** Scan the `/order` QR code from Settings or Detail screens to queue magnets or infoHashes onto your Real-Debrid cloud and pick individual files from season packs in the **RD Cloud** tab.

## Core Playback Engine

- **True 4K HDR10 / HDR10+ hardware overlay.** Media3 renders straight to a `SurfaceView`, preserving the native 4K buffer and BT.2020/PQ dataspace.
- **Seamless 23.976 Hz refresh-rate matching.** Votes `Surface.setFrameRate` for judder-free playback where the display supports seamless switching.
- **Automatic Media3 → MPV fallback.** Unsupported codecs, DTS-only tracks, or decoder errors hand off to `libmpv` mid-playback at the same position, speed, audio language, and subtitle track.
- **Ranged-HTTP MKV chapter & title probing.** `MkvProbe` inspects the EBML header and reads MKV chapters/titles in at most two ranged requests.
- **Dialogue Boost & HDMI Audio Passthrough.** Lift quiet dialogue up to +6 dB in Media3 PCM mode, or pass encoded AC3/EAC3/DTS/TrueHD to an AVR.
- **Exponential accelerated scrubbing + Floating Scrub Preview Card.** Tap or hold Left/Right to step 10 s → 30 s → 60 s → 2 min → 5 min with live timestamp, delta, and chapter preview.
- **Multi-select Language Filter & Compose Soft-HDR subtitles.** Filter audio/subtitle lists across 13 languages, adjust subtitle size/brightness/delay, and keep HDR subtitles comfortable to read.
- **Rebuffer Rescue & Exit Guard.** Tracks non-seek rebuffer bursts (ignoring startup and seek grace windows) to offer instant source switching, with double-press Back exit guard and an optional stream stats HUD.

## Architecture

All code lives in `app/src/main/java/com/glassplayer/tv/`.

| Package / Component | Role |
|---|---|
| `GlassPlayerApp` | Configures bounded Coil 3 memory (48 MiB) & disk (100 MiB) caches with shared OkHttp timeouts. |
| `MainActivity` | Routes `ACTION_VIEW` intents directly to `PlayerScreen` (external-player mode) and TV launcher launches to `GlassHubNavHost`. Manages engine lifecycle, audio focus, and pause-time progress flushing. |
| `PlayerEngine` / `Media3Engine` / `MpvEngine` / `MkvProbe` | Dual playback engines, `EngineHandoff`, `RebufferTracker`, `findActiveSkipSegment`, `SleepTimerMode`, and ranged-HTTP EBML chapter probing. |
| `MinimalGlassOverlay` | Player HUD: timeline, Voice mic pill, Up Next pill, Skip Intro/Recap, Night Mode, Sleep Timer, X-Ray Cast, Switch Source, Online Subtitles, and Compose Soft-HDR subtitles. |
| `hub/data/*` | `SecureKeyStore` (AES-GCM Keystore), `HubHttpClient` (shared HTTP/2 + gzip), `TmdbClient`, `DebridProvider` / `RealDebridClient` (Direct API Key & OAuth2 Device Flow, mutex-guarded refresh, 429 backoff, cloud management), `TraktClient`, `StreamScraperClient`, `StreamRanker`, `ReleaseFilenameParser`, `SubtitleDownloadClient`, `IntroDbClient`, `WatchProgressStore` (Continue Watching, Watchlist, Quality Radar, Per-Show Track Prefs), and `LanConfigServer` (`:8765`). |
| `hub/voice/*` | `VoiceAudioCapture` (16 kHz PCM + VAD + BLE zero-frame watchdog), `OpenAiVoiceClient` (transcription, Structured Outputs intent parsing, scene matching, ending explainer), `VoiceSessionController`, and `SceneJumpResolver`. |
| `hub/ui/*` | `HubViewModel`, `GlassHubNavHost`, `HubHomeScreen`, `HubDetailScreen`, `HubSearchScreen`, `PosterGridScreen`, `RdCloudScreen`, `HubSettingsScreen`, `VoiceOverlay`, and `HubTheme`. |

## Remote Control

| Button | Player (HUD hidden) | Player (HUD visible) | Hub Screens |
|---|---|---|---|
| **◀ / ▶** | Accelerated scrub | Scrub timeline or move between HUD pills | Navigate rails, provider pills, and grids |
| **▲ / ▼** | Show HUD | Focus timeline / pill row / navigate sheets | Move between Hero, Provider Strip, and rails |
| **OK / Enter** | Up Next / Skip Intro if showing; else play/pause | Play/pause or open focused pill (incl. Voice Mic) | Smart Play / Open Details / Select option |
| **Play / Pause** | Toggle playback | Toggle playback | — |
| **Back** | Double-press exit guard | Close sheet → hide HUD | Dismiss Voice Overlay → pop screen |

## Performance (verified 4K HDR10)

Measured on a Google TV Streamer (Android 14) with a Samsung 4K TV at 3840×2160@23.976 (4K HEVC Main10, PQ/BT.2020, ~41 Mbps, Perfetto `android.surfaceflinger.frametimeline` over 20 s):

| Engine | Video buffer | Dataspace | Frames | p50 | p95 | p99 | Max | Missed |
|---|---|---|---|---|---|---|---|---|
| **Media3** | 4096×2176, crop 3840×2160, hardware overlay | BT2020 PQ + HDR metadata | 480 | 41.71 ms | 41.78 ms | 41.81 ms | 41.84 ms | **0** |
| MPV (after live switch) | 1920×1080 GL, upscaled by hardware | sRGB | 479 | 41.71 ms | 41.79 ms | 41.83 ms | 41.95 ms | 0 |

Full methodology and receipts are in [`docs/`](docs/).

## Build & Test

Requires JDK 17, Android SDK (platform 35), and the included Gradle wrapper:

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android/sdk   # or set sdk.dir in local.properties
./gradlew test assembleRelease --no-daemon
```

The release APK is written to `app/build/outputs/apk/release/app-release.apk`. Set `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` for release signing (otherwise the debug key is used).

## Install over ADB

1. On Android TV / Google TV, go to **Settings → System → About** and tap *Build* seven times to enable Developer Options.
2. Enable **USB / Network debugging** and note the TV's IP address.
3. Install from your computer:

   ```bash
   adb connect <TV_IP>:5555
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

4. Open **GlassPlayer** from the TV launcher, open **Settings**, scan the **Phone LAN Config** QR code to paste your Real-Debrid API key (or pair via Device Code QR) along with your TMDB / OpenAI / SubDL keys and addon URLs.

## External Player Mode

GlassPlayer registers for standard `video/*` `ACTION_VIEW` intents. Launching it from compatible Android TV apps opens directly into playback, resumes from the passed position, and returns `position`, `duration`, and `end_by` on exit.

## Notes

- `AndroidManifest.xml` declares `usesCleartextTraffic="true"` for the local LAN Config Server (`http://<tv-ip>:8765`) and plain-HTTP LAN streams, and marks `android.hardware.microphone` as `required="false"` so TV boxes without built-in mics remain supported.

## License

[MIT](LICENSE). Uses [AndroidX Media3](https://developer.android.com/media/media3), `libmpv` (`dev.jdtech.mpv:libmpv`), Coil 3, OkHttp, and ZXing under their respective licenses.
