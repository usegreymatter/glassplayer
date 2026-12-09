# GlassPlayer

**A standalone, minimalist 4K HDR Android TV & Google TV media player with Bring-Your-Own Cloud (Real-Debrid) & Addon support.**

`v4.5.0` · `minSdk 26` · Kotlin + Jetpack Compose · MIT licensed

> **New here?** Open the **[GlassPlayer Setup Page](https://usegreymatter.github.io/glassplayer)** or follow the **[Illustrated 90-Second Beginner's Setup Guide](docs/SETUP_GUIDE.md)** (baby steps for Downloader install, Real-Debrid prepaid pass with zero auto-renewal, free TMDB key, and Phone QR setup — zero TV-remote typing).

| Step 1 · Real-Debrid Pass | Step 2 · Free TMDB Key | Step 3 · Scan QR & Watch |
| :---: | :---: | :---: |
| ![Step 1A](docs/setup/step1a_real_debrid_payment.jpg) | ![Step 2](docs/setup/step2_tmdb_key.jpg) | ![Step 3](docs/setup/step3_qr_setup.jpg) |

> **Notice:** GlassPlayer is a clean media player and does not host, index, or provide any media content. Users are solely responsible for the cloud accounts, API keys, and third-party addons they connect. See [Terms of Use](docs/TERMS.md) & [Privacy Policy](docs/PRIVACY_POLICY.md).
>
> **TMDB Attribution:** This product uses the TMDB API but is not endorsed or certified by TMDB.

## Highlights in v4.5.0 — Hardened Security, 10-Second TV Cloning & Shareable Setup Page

- **Secure-by-Default Phone QR Setup:** Scanning the TV's QR code automatically sets a secure `HttpOnly; SameSite=Strict` session cookie for all pages (`/`, `/play`, `/remote`, `/pick`, `/order`). *(Note: opening the bare `http://<tv-ip>:8765` URL without scanning the TV's QR token lets you view the page, but saving changes or accessing `/api/*` requires the QR session token.)*
- **Clone to Another TV (Backup & Restore):** Export your addons and preferences (`glassplayer-setup.json`, with optional opt-in for API keys) right from the Phone Setup page and restore onto a second TV in 10 seconds.
- **Hardened 1-Click Auto-Updater:** Verifies official HTTPS GitHub Release download hosts before downloading APK updates.
- **Minimalist Left Icon Rail & 4 True Themes:** Switch live between **Pure OLED**, **Minimal Glass**, **Warm Cinema**, and **Daylight Paper** (glare-free light mode with WCAG 2.1 contrast + optional **Auto Day/Night**) and **Left Rail / Top Bar** layouts.
- **Universal Any-Display Support:** Auto-detects **Dolby Vision**, **HDR10+**, or **SDR** via `Display.HdrCapabilities`, auto-scales Coil & Media3/MPV memory for **2 GB sticks → 4 GB+ boxes**, and adapts grids (`3 / 4 / 5` columns) across phones, tablets, ultrawides & TVs.
- **Official Transparent TMDB Logos & Cinema Clarity:** Renders official transparent movie/TV logos on Home Hero & Detail, plus MPV GPU shadow debanding (`deband=yes`) and **Cinema Clarity (`Off · Subtle · Crisp`)**.
- **2-House Online Watch Together & Fun Extras:** Sync Play / Pause / Seek / Auto-Open between two houses over HTTPS (`GP-XXXX-XXXX`), swipe-to-match **Co-Op Movie Night Picker (`/pick`)**, **4K Ambient Cinema Screensaver**, **X-Ray Pause Cast Strip**, **Projectivy / Google TV Watch Next**, and optional **Smart Lights** webhook.
- **True 23.976 Hz HDMI Matching & 90% Lighter Startup:** Media3 native 4K HDR10/HDR10+ + automatic `libmpv` fallback, single shared HTTP/2 connection pool, and 1-click GitHub Auto-Updater.

## Highlights in v3.5.0 — AI Cinema Superpowers

- **Timestamp-Aware Zero-Spoiler AI (*"Ask Anything About This Movie So Far"*).** Press **`★ Star`** (or the in-player Voice button) mid-movie and ask *"Who is that guy?"*, *"Why are they in Paris?"*, or *"What did I miss?"* — GlassPlayer automatically captures the live movie, timestamp, and chapters, slices dialogue strictly up to your current playback position, and renders a sleek **Zero-Spoiler Answer Card** (`up to MM:SS`).
- **Apple-TV-Style *"What Did They Just Say?"*.** Say *"What did they just say?"* or tap **Replay -10s** in the player HUD (or from your phone) to rewind 10 seconds and temporarily enable subtitles for 15 seconds — automatically turning them back off unless you manually pick a track.
- **Instant AI Subtitle Translation.** Translate the active `.srt` transcript into **Arabic, English, Spanish, or French** in one click from the in-player Subtitles sheet via concurrent `gpt-4.1-mini` batches while preserving exact cue numbers and timecodes.
- **AI Auto-Chapters for Chapterless Movies.** Generate 8–12 smart chapter markers directly from the movie's transcript inside the Chapters sheet (`✨ Generate AI Chapters`) for releases without embedded MKV chapters.
- **1-Tap *"Tap When They Speak"* Instant Subtitle Sync.** Open **Tap-to-Sync Subtitles** in the Subtitles sheet to see the next upcoming subtitle line and press **OK** the instant the actor speaks it — computing and applying the exact delay automatically.
- **Auto-Rescue Missing / Wrong-Language Subtitles.** If a stream lacks a subtitle track matching your preferred language, GlassPlayer automatically fetches and loads the best SubDL/OpenSubtitles `.srt` in the background.
- **Live Second-Screen Phone Companion (`/remote`).** Open `http://<tv-ip>:8765/remote` on your phone for a live Now Playing controller (Play/Pause, `-10s`/`+30s` seek, *What Did They Say?*, Night Mode, **Ask GlassPlayer AI**, and live **X-Ray Cast**) alongside Setup, Send to TV (`/play`), and Order Magnet (`/order`).
- **Private *"Taste DNA"* Recommendations (*"For You Tonight"*).** Generates a personalized Home rail from your local watch history & watchlist using OpenAI + TMDB (once per profile/session, strictly respecting hidden items and Kids Mode).
- **Preferred Audio Language Ranking.** Choose your preferred audio language (`EN`, `AR`, `ES`, `FR`, `DE`, `JA`, `KO`) in **Settings → Playback & App** to boost matching & `MULTI` / `DUAL AUDIO` streams and penalize single-foreign-dub-only releases.

## Previous Highlights (v3.4.0)

- **Household Profiles, 4-Digit PIN Lock & Kids Mode.** Create separate profiles with isolated **Continue Watching**, **My List**, **Quality Radar**, **Hidden / Not Interested** items, and per-profile Real-Debrid keys. Protect profiles with a TV-remote-friendly 4-digit PIN modal (SHA-256 salted) and toggle **Kids Mode** (PG-13 / Family TMDB filtering).
- **Multi-RD Support, Backup Failover & 1-Wi-Fi Clarity.** Add an optional **Backup Real-Debrid API key** alongside your primary household or per-profile key — if the primary key hits 401/403/429/5xx, GlassPlayer transparently fails over to the backup key. Settings clearly highlights Real-Debrid's single-IP rule (*1 Wi-Fi / 1 household IP at a time*).
- **Phone-to-TV Quick Play & Zero-Typing LAN Setup.** Scan the Settings QR code (`http://<tv-ip>:8765`) to configure API keys, addons, and backup RD keys from your phone, or use the built-in **Play on TV** bar to send a movie/show title, IMDb ID, or TMDB link straight to the TV for instant playback.
- **24p Auto Frame-Rate Matching.** Media3 uses `CHANGE_FRAME_RATE_STRATEGY_ALWAYS` and `Surface.setFrameRate` (plus Android 11+ seamless display mode switching) to match 23.976 / 24 / 25 / 30 / 50 / 60 fps content with zero judder.
- **Google TV Watch Next Channel.** Automatically publishes your active Continue Watching movies and next-up TV episodes into the native Google TV Home Screen **Continue Watching / Watch Next** row with `glassplayer://detail/<type>/<tmdbId>` deep-link handoff.
- **RD Expiry Warning & Addon Health Badges.** Displays your Real-Debrid Premium days remaining in Settings and surfaces a subtle Home warning pill when your subscription is within 7 days of expiry, plus live latency/reachability badges for configured Stremio addons.
- **Per-Movie / Episode Subtitle Sync Memory & Hide ("Not Interested").** Remembers your subtitle timing offset (`-5.0s` to `+5.0s`) per movie or TV episode across sessions, and lets you hide unwanted titles from discovery rails via the **Not Interested** button on Detail screens.
- **1-Click GitHub Auto-Updater.** Checks GitHub Releases in the background for newer versions, shows a dismissible update banner on Home, and downloads + triggers the Android package installer directly from Settings via `FileProvider`.
- **Quality Radar, Display-Aware HDR Ranking, OpenAI Voice AI & Night Mode.** Includes **Quality Radar** (`Watch for 4K`), CAM/TS filtering, Samsung HDR10+ vs. Dolby Vision TV stream ranking, OpenAI Voice AI with **3-Tier Grounded Scene Jumping** & spoiler-gated ending explainer, **Night Mode**, **Sleep Timer**, **X-Ray Cast**, and **Order Now via Phone QR**.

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
| `hub/data/*` | `SecureKeyStore` (AES-GCM Keystore + backup/per-profile RD keys), `ProfileStore` (household profiles, SHA-256 PINs, Kids Mode), `WatchNextPublisher` (Google TV Watch Next channel), `AppUpdateChecker` (GitHub Releases + APK installer), `HubHttpClient` (shared HTTP/2 + gzip), `TmdbClient`, `DebridProvider` / `RealDebridClient` (Direct API Key, backup failover, account expiry, OAuth2 Device Flow, mutex-guarded refresh, 429 backoff, cloud management), `TraktClient`, `StreamScraperClient` (+ addon health probes), `StreamRanker`, `ReleaseFilenameParser`, `SubtitleDownloadClient`, `IntroDbClient`, `WatchProgressStore` (profile-scoped Continue Watching, Watchlist, Quality Radar, Hidden items, Per-Show Track Prefs, Per-Movie Sub Delay), and `LanConfigServer` (`:8765` + Phone-to-TV Quick Play). |
| `hub/voice/*` | `VoiceAudioCapture` (16 kHz PCM + VAD + BLE zero-frame watchdog), `OpenAiVoiceClient` (transcription, Structured Outputs intent parsing, scene matching, ending explainer), `VoiceSessionController`, and `SceneJumpResolver`. |
| `hub/ui/*` | `HubViewModel`, `GlassHubNavHost`, `HubHomeScreen`, `HubProfileScreen`, `HubDetailScreen`, `HubSearchScreen`, `PosterGridScreen`, `RdCloudScreen`, `HubSettingsScreen`, `VoiceOverlay`, and `HubTheme`. |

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
