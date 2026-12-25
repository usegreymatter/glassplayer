# GlassPlayer — ICM Root Router

Lifecycle: living

> **30-Second Orientation:** 100% local, MIT-licensed, **Clean-Shell** 4K HDR media player (`com.glassplayer.tv`, `minSdk 26`, `compileSdk 36`, Kotlin + Jetpack Compose) for Android TV, Google TV, and Android phones/tablets (`:app` + `:shared`). Ships **zero hardcoded scraper URLs or media content**. Dual playback engines: AndroidX Media3 (`1.10.1`, 4K HDR10/HDR10+ hardware overlay) with seamless mid-playback handoff (`EngineHandoff`) to `libmpv` (`0.5.1`).
>
> **Local & CI Gradle Truth:** Local JVM/Robolectric unit tests run directly on this Mac via `JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=~/Library/Android/sdk ./gradlew testDebugUnitTest --no-daemon --max-workers=2`; release APK signing and GitHub Releases run in `.github/workflows/build.yml`.

## Progressive-Disclosure Navigation Table

| If your task touches… | Read first |
|---|---|
| System architecture, data flow, or parallel swarm ownership | [docs/CONTEXT.md](docs/CONTEXT.md) |
| Media3 / MPV engines, `EngineHandoff` + seamless switch veil, `PlayerSheets` Quick Fix, PiP, 24Hz frame-rate, `MinimalGlassOverlay`, scrubbing, touch gestures, Family Skip runner, auto-subs, resume guards | [docs/icm/playback-and-hud.md](docs/icm/playback-and-hud.md) |
| TMDB (unreleased filter, Smart Similar, Actor/Director filmography, Vibes), Multi-Debrid (`MultiDebridRouter`, `RealDebridClient`, `TorBoxClient`, `AllDebridClient`, `PremiumizeClient`), `StreamRanker` (ElfHosted uncached proxy detection), `SubtitleDownloadClient` (forced/foreign-parts guard), `IntroDbClient`, `FamilySkipEngine`, `WatchProgressStore`, `PlayerPrefs`, `SecureKeyStore`, `LanConfigServer` + `LanConfigHtmlPages`, `AppUpdateChecker` | [docs/icm/hub-and-data.md](docs/icm/hub-and-data.md) |
| Compose TV/Mobile Hub UI, `HubViewModel` (core + `Playback`/`VoiceAndAi`/`SocialAndOps`), `HubTheme`, Spatial Stage (default + infinite decks), 4-tier Search focus, Detail (`+ HubDetailSections`), VisionOS Settings (`+ HubSettingsPlaybackPane`), Voice/Star key + franchise-scene disambiguation, 0-byte scroll, Daylight Paper, `<600dp` phone layout | [docs/icm/ui-and-navigation.md](docs/icm/ui-and-navigation.md) |
| Clean-Shell policy, LAN QR auth/CSRF/Slowloris, APK signing/redirect/size checks, ZIP-slip guards, GitHub Actions CI & release runbook | [docs/icm/security-and-ci.md](docs/icm/security-and-ci.md) |

## Quick CodeGraph Commands
`/opt/homebrew/bin/codegraph` natively indexes this Kotlin codebase (`.codegraph/` is gitignored — never commit it):

```bash
codegraph sync                  # refresh index after edits
codegraph status                # verify index health & file/node counts
codegraph query <symbol>        # find class, method, field, or test definitions
codegraph callers <symbol>      # trace all callers of a function/method
codegraph callees <symbol>      # trace what a function/method calls
codegraph impact <symbol>       # blast-radius check before refactoring
codegraph explore <topic>       # source + call paths in one shot
```

## Quick CI Verification Commands
```bash
gh run list --limit 3
gh run watch <run-id> --exit-status
gh run view <run-id> --log-failed
gh release view <tag> --json tagName,url,assets
```
