# GlassPlayer Privacy Policy

Lifecycle: living

*Last updated: December 2026*

GlassPlayer (`com.glassplayer.tv`) is an open-source, bring-your-own-media Android TV / Google TV player. We respect your privacy and collect **zero personal data**.

## 1. Data We Collect
**None.** GlassPlayer has:
- No user accounts or sign-in servers
- No analytics, ad SDKs, or telemetry
- No crash reporting servers

## 2. Local Storage on Your Device
All settings, watch history, profiles, and user-supplied API keys (such as TMDB, Real-Debrid, OpenAI, SubDL, or Trakt) are stored **exclusively on your device**:
- Sensitive API keys are encrypted locally using Android Keystore AES-GCM (`EncryptedSharedPreferences`) with `android:allowBackup="false"`.
- No key or credential is ever sent to GlassPlayer's authors.

## 3. Optional Third-Party Connections Initiated by You
GlassPlayer only communicates with external services that you explicitly configure or trigger:
- **TMDB / Trakt / SubDL / OpenSubtitles / OpenAI / Real-Debrid / User-supplied Addons:** Requests go directly from your device to the service using the credentials you provide.
- **Online Watch Party (Optional):** When you create or join a Watch Party room, only minimal sync events (`action`, `positionSec`, `title`, `tmdbId`, `senderId`) are exchanged over HTTPS via your configured relay (`https://ntfy.sh` by default). API keys and stream URLs are never transmitted.
- **GitHub Releases Update Check:** Checks `api.github.com/repos/usegreymatter/glassplayer/releases/latest` to notify you when a newer open-source release is available.
- **Local Phone Setup Server (`:8765`):** Runs strictly on your home Wi-Fi LAN and requires scanning the TV's per-session QR token to read or modify configuration. If you explicitly opt in to export a backup with API keys included, that plain JSON file is downloaded directly to your own phone for cloning a second TV and is never uploaded to any server.

## 4. Permissions
- `INTERNET` / `ACCESS_NETWORK_STATE`: Play network media streams and connect to services you configure.
- `RECORD_AUDIO` (optional): Used only when you press the Voice Search / AI button.
- `WRITE_EPG_DATA` (optional): Publishes your Continue Watching items to the Google TV Home Watch Next row.
- `REQUEST_INSTALL_PACKAGES` (optional): Used only when you tap **Install Update** for an official GitHub Release.

## 5. Contact
Questions or privacy inquiries: open an issue at https://github.com/usegreymatter/glassplayer/issues.
