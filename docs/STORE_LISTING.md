# GlassPlayer — App Store Submission Kit (Google Play TV & Amazon Appstore)

Lifecycle: living

GlassPlayer is built as a **100% Clean-Shell Media Player** (no bundled content, no hardcoded third-party scrapers, no piracy links) so it can be submitted cleanly to both the **Amazon Appstore (Fire TV)** and **Google Play Store (Android TV / Google TV)**.

---

## 1. Store Listing Copy

- **App Name:** `GlassPlayer — 4K HDR Media Player`
- **Short Description (≤80 chars):**
  `Minimalist 4K HDR10+ & Dolby Vision TV player with Phone QR setup & Watch Party.`
- **Full Description:**
  > GlassPlayer is a fast, minimalist, open-source media player designed specifically for Android TV, Google TV, and Fire TV.
  >
  > **Key Features:**
  > - **True 4K HDR Playback:** Hardware-accelerated Media3 engine with automatic HDR10+, Dolby Vision, and SDR detection, seamless 23.976 Hz frame-rate matching, and automatic libmpv fallback.
  > - **Minimalist TV Interface:** Four calibrated themes (Pure OLED, Minimal Glass, Warm Cinema, Daylight Paper) with Left Icon Rail or Top Bar navigation.
  > - **Zero TV-Remote Typing:** Scan a secure QR code from your phone to configure your own TMDB metadata key, cloud storage, or personal media addons, or clone your setup to a second TV in seconds.
  > - **Watch Party Sync:** Sync Play, Pause, and Seek live with friends across two homes using an 8-character room code.
  > - **Private by Design:** Zero ads, zero tracking, zero analytics. All user credentials remain encrypted locally on your TV.
  >
  > *Notice: GlassPlayer is a standalone media player and does not host, index, or provide any media content.*

---

## 2. Store Compliance Checklist

| Requirement | Status | Notes |
|---|---|---|
| Clean-shell (zero bundled media/scrapers) | Ready | Verified across codebase |
| Privacy Policy URL | Ready | `https://usegreymatter.github.io/glassplayer/PRIVACY_POLICY` |
| Terms of Use URL | Ready | `https://usegreymatter.github.io/glassplayer/TERMS` |
| TV Banner (`320×180` / `640×360`) | Ready | `app/src/main/res/drawable-xhdpi/tv_banner.png` |
| Adaptive App Icon | Ready | `app/src/main/res/mipmap-*` |
| `LEANBACK_LAUNCHER` + `touchscreen required=false` | Ready | `AndroidManifest.xml` |
| `REQUEST_INSTALL_PACKAGES` for Google Play | **Note** | Google Play requires removing `REQUEST_INSTALL_PACKAGES` from the Play Store AAB flavor (Play handles updates). Amazon Appstore & GitHub sideload builds keep it. |
| Release Keystore Signing | User action | Generate a private upload keystore (`keytool`) and set `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` before `./gradlew bundleRelease`. |

---

## 3. Fastest Path for Non-Technical Users

1. **Amazon Appstore (Fire TV):** Free developer account, typically approves clean-shell media players in 1–3 days.
2. **Google Play Store (Android TV / Google TV):** \$25 one-time developer fee; build an `.aab` without `REQUEST_INSTALL_PACKAGES` and attach 4+ 1080p TV screenshots.
3. **Direct Sideload (Available Today):** Share `https://usegreymatter.github.io/glassplayer` — users install once via Downloader, and every future update is **1 click inside GlassPlayer**.
