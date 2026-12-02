# GlassPlayer

**A minimal "glass" video player for Android TV and Google TV, built for Stremio and high-bitrate 4K Remuxes.**

GlassPlayer pairs a **Media3 (ExoPlayer) native 4K HDR10** engine with an automatic **`libmpv` fallback**. Media3 decodes straight to the display's hardware overlay, so HDR10 reaches the TV untouched. If a file needs something Media3 can't do (DTS, exotic codecs, Dolby Vision profiles), playback hands over to libmpv at the same position with the same audio and subtitle choices.

`v2.2.0` · `minSdk 26` · Kotlin + Jetpack Compose · MIT licensed

## New in v2.2.0

- **Dialogue Boost (Night Mode).** In Media3 Settings, turn on Dialogue Boost to lift quiet dialogue by up to 6 dB and soften loud peaks. It starts off and remembers your choice.
- **HDMI Audio Passthrough.** Enable Audio Passthrough in either engine to send supported encoded audio to a compatible receiver. The default uses decoded PCM for TV speakers. Media3 shows **Off (Passthrough)** for Dialogue Boost while passthrough is enabled. Changing either audio setting reopens playback at the current position.
- **Floating Scrub Preview Card.** Hold Left or Right to see the target time, the distance from where you started, and the target chapter above the timeline dot.

## Features

- **True 4K HDR10 hardware overlay.** Media3 renders to a `SurfaceView`, so the video plane keeps its native 4K buffer and BT.2020/PQ dataspace.
- **Seamless 23.976 Hz refresh-rate matching.** The player votes `Surface.setFrameRate` so the TV switches to the film's frame rate without a blank screen where the display supports it.
- **Automatic Media3 → MPV fallback.** A decoder or format error, or no supported video/audio track (for example DTS-only audio), switches to libmpv mid-playback. Position, speed, audio language and subtitle choice carry over. You can also switch engines by hand in Settings.
- **Ranged-HTTP MKV chapter and title probing.** Media3's Matroska extractor drops chapters and the segment title. `MkvProbe` reads them with at most two small `Range` requests, so chapters work on Media3 too.
- **Exponential accelerated scrubbing.** Tap or hold Left/Right and the step grows: 10 s, 30 s, 60 s, 2 min, then 5 min. The seek commits shortly after you let go and stops just short of the end, so scrubbing can't finish the title.
- **Language Filter.** Multi-select, universal. The default is *All Languages*. In Settings → Language Filter, tick any combination of 13 languages (English, Arabic, Spanish, French, German, Japanese, Korean, Portuguese, Italian, Turkish, Russian, Hindi, Chinese) to trim the audio and subtitle lists to them. External (sideloaded) subtitle tracks always show, and if nothing matches you still see every track. Picks also steer automatic track selection. Upgrading from v2.0.0 carries your old choice over.
- **Compose Soft-HDR subtitles.** Text and bitmap (PGS) subtitles are drawn by Compose on top of the video, with adjustable size and brightness, so they don't blow out on HDR content.
- **Smart Skip Intro / Credits.** When the current chapter is an intro, opening, recap, credits, ending or outro, a skip pill appears. Press OK to jump to the next chapter.
- **Adaptive Cinema Glass tinting.** The glass UI takes a subtle accent from the current frame. Near-grey and black frames fall back to a neutral accent.
- **Stremio resume handoff.** Reads the standard `position` extra on launch. On exit it returns `position`, `duration` and `end_by`, so Stremio can save your progress.
- **Stream stats HUD.** Optional overlay with bitrate, frame rate and dropped frames.
- **Exit guard.** Back closes sheets, then the HUD, then asks for a second press to leave, so a stray press doesn't end the movie.

## Architecture

All code lives in `app/src/main/java/com/glassplayer/tv/`.

| Component | Role |
|---|---|
| `PlayerEngine` | The engine interface and shared model: `PlayerUiState`, tracks, chapters, settings, the language filter and `EngineHandoff` (what carries over on a switch). |
| `Media3Engine` | Primary engine. ExoPlayer decoding to the `SurfaceView`, Compose subtitle cues, dropped-frame analytics, and the callback that triggers fallback. |
| `MpvEngine` | Fallback engine on `libmpv`. Wider codec and audio support, plus an MPV-only hardware decoding setting. |
| `MkvProbe` | Reads MKV chapters and the segment title with ranged HTTP requests. |
| `MinimalGlassOverlay` | The Compose UI: timeline, pills, sheets, skip pill, subtitle layer, engine badge and toasts. It shows only the settings the running engine supports. |
| `PlayerPrefs` | `SharedPreferences` wrapper for engine, subtitle, aspect, language filter and stats settings. |
| `MainActivity` | Intent handling (Stremio/VIEW), engine factory, live switch and fallback, audio focus (MPV only), and the result handoff. |

Each engine session gets a fresh `SurfaceView`, so EGL and MediaCodec never share a buffer queue.

## Remote control

| Button | HUD hidden | HUD visible |
|---|---|---|
| **◀ / ▶** | Accelerated scrub | Scrub when the timeline is focused; otherwise move between pills |
| **▲** | Show HUD | Focus the timeline |
| **▼** | Show HUD | Focus the pill row |
| **OK / Enter** | Skip Intro/Credits if the pill is showing; otherwise play/pause and show HUD | Play/pause on the timeline; open the focused pill (play, subtitles, audio, chapters, settings) |
| **Play/Pause** | Toggle playback | Toggle playback |
| **Back** | Press twice within a few seconds to exit | Close the open sheet, then hide the HUD |
| **◀ / ▶ on Subtitle Delay** | | Adjust delay in 0.1 s steps. OK resets it |

## Performance (verified 4K HDR10)

Measured on a Google TV Streamer (Android 14) with a Samsung 4K TV at 3840×2160@23.976. The clip is 4K HEVC Main10, PQ/BT.2020, 23.976 fps, about 41 Mbps. Frame pacing comes from Perfetto `android.surfaceflinger.frametimeline` over a 20 s window; a frame counts as missed at 75 ms or more. A 23.976 fps display presents a frame every 41.7 ms.

| Engine | Video buffer | Dataspace | Frames | p50 | p95 | p99 | Max | Missed |
|---|---|---|---|---|---|---|---|---|
| **Media3** | 4096×2176, crop 3840×2160, hardware overlay | BT2020 PQ + HDR metadata | 480 | 41.71 ms | 41.78 ms | 41.81 ms | 41.84 ms | **0** |
| MPV (after live switch) | 1920×1080 GL, upscaled by hardware | sRGB | 479 | 41.71 ms | 41.79 ms | 41.83 ms | 41.95 ms | 0 |

- Media3 steady-state CPU was about 18–21% of one core, against about 30% for MPV.
- The MPV path renders at 1080p because the test device's GPU can't hold 4K at 23.976 fps through `vo=gpu` (see the v1.2.1 receipt). Media3 doesn't have that limit.
- Live engine switching worked in both directions and kept the audio and subtitle languages.
- With a DTS-only MKV, Media3 reported "no supported audio decoder" and the fallback restarted in MPV at the same position.

**Not verified:** HDR10+ dynamic metadata, Dolby Vision profile 5/7 fallback, PGS subtitles on Media3, and playback through real Stremio links. Results will differ on other devices. Full methodology, defects found and screenshots are in [`docs/`](docs/).

## Build

You need JDK 17, the Android SDK (platform 35) and the included Gradle wrapper.

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android/sdk   # or set sdk.dir in local.properties
./gradlew assembleRelease --no-daemon
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. Set `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` for release signing. With all four unset, the build uses the debug key.

## Install over ADB

1. On the TV, go to **Settings → System → About** and tap *Build* seven times to enable developer options.
2. Turn on **Developer options → USB/Network debugging** and note the TV's IP address.
3. From your computer:

   ```bash
   adb connect <TV_IP>:5555
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

## Use with Stremio

1. In Stremio's player settings, choose an external player (the exact menu name varies by Stremio version).
2. Pick *GlassPlayer* from the app chooser, or set it as the default.
3. Play a stream. GlassPlayer opens, resumes from Stremio's saved position, and reports progress back when you exit with Back.

GlassPlayer also opens `http(s)`, `content` and `file` video links and HLS/DASH manifests from any app that can launch a video intent.

## Notes

- The manifest sets `usesCleartextTraffic="true"` so it can play streams from plain-HTTP servers on your LAN. Remove it if you only play HTTPS sources.

## License

[MIT](LICENSE). Playback fallback uses `libmpv` (`dev.jdtech.mpv:libmpv`) and [AndroidX Media3](https://developer.android.com/media/media3), each under their own licenses.
