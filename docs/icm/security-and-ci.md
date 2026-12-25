# ICM Domain: Security Invariants & CI/Release Runbook

Lifecycle: living

Covers `LanConfigServer.kt`, `AppUpdateChecker.kt`, `SubtitleDownloadClient.kt`, `SecureKeyStore.kt`, `StreamScraperClient.kt`, `.github/workflows/build.yml`, and `app/build.gradle.kts`.

---

## 1. Clean-Shell Policy (Non-Negotiable)

- **Zero hardcoded scraper URLs, indexes, or media links** anywhere in source, assets, or defaults.
- Users supply their own Real-Debrid / cloud keys, TMDB key, optional OpenAI / SubDL / OpenSubtitles / Trakt keys, and Stremio-protocol addon URLs.
- Addon requests run in **metadata-only mode** — never embed user debrid API keys into third-party addon URLs.
- Secrets live exclusively in `SecureKeyStore` (AES-GCM Android Keystore) and are never logged or exported unless the user explicitly opts in during LAN backup cloning.

---

## 2. Security Invariants (Verified by Unit & Red-Team Tests)

### A. LAN Config Server (`LanConfigServer.kt` on `:8765`)
- **QR Session Auth:** Scanning the TV's QR `?token=...` sets `gp_session=<token>; Path=/; HttpOnly; SameSite=Strict`. Bare `http://<tv-ip>:8765` is read-only; all mutations and `/api/*` endpoints require valid session authentication.
- **CSRF & DNS-Rebinding Protection:** Rejects non-local `Host` headers (`isAllowedHostHeader` -> `403 Forbidden`) and cross-origin `POST` requests (`isSameOriginAllowed`).
- **Kids and Phone Setup:** A setup write commits only if the viewer is not Kids then and Kids was not entered since the request was accepted (`commitSetupWrite`, `DeviceSettingGate`). While the viewer is Kids or unknown, setup and connect pages render no controls.
- **Slowloris & Resource Bounds:** Fixed thread pool (`MAX_CLIENT_THREADS`), per-socket read deadline (`client.soTimeout = REQUEST_DEADLINE_MS`), header count cap (`MAX_HEADERS = 64`), line length cap (`MAX_LINE_BYTES = 8 KiB`), and body size cap (`MAX_BODY_BYTES = 64 KiB`).

### B. Auto-Updater (`AppUpdateChecker.kt`)
- **Host Allowlist & Redirect Pinning:** `downloadClient` disables automatic redirects (`followRedirects(false)`, `followSslRedirects(false)`) and validates every hop (max 5 redirects) against `isTrustedApkUrl` (`https://github.com/usegreymatter/glassplayer/...` or `https://objects.githubusercontent.com/...`; loopback allowed strictly in local unit tests).
- **Path Traversal & Size Cap:** `normalizeVersion` rejects `/`, `..`, and non-semver strings; downloads stream atomically to a temp file capped at `MAX_APK_BYTES = 150 MiB`.
- **Signing-Cert Match:** `verifyApkSignatureMatchesInstalled` confirms package name and SHA-256 signing certificate digests match the currently installed APK before launching the Android package installer.

### C. Subtitle Archive Extraction (`SubtitleDownloadClient.kt`)
- **ZIP-Slip & ZIP-Bomb Guards:** `extractFirstSubtitleFromZip` ignores archive entry paths and writes strictly to the sanitized `resolveSafeCacheFile` path, caps entries at `MAX_ZIP_ENTRIES = 64`, caps total decompressed size at `MAX_SUBTITLE_BYTES = 5 MiB`, and rejects HTML error bodies (`isHtmlResponse`).

### D. Key Security Test Suites
- `app/src/test/java/com/glassplayer/tv/hub/SecurityAndHardeningStressTest.kt`
- `app/src/test/java/com/glassplayer/tv/hub/V52RedTeamInvariantTest.kt`
- `app/src/test/java/com/glassplayer/tv/hub/BackupAndUpdaterStressTest.kt`
- `app/src/test/java/com/glassplayer/tv/hub/RedTeamStressTest.kt`

---

## 3. GitHub Actions CI & Permanent Signing Release Runbook

> **Mac Environment Truth:** No local JDK or Android SDK is installed on this Mac. GitHub Actions is the sole authoritative build, test, and release environment.

- **Workflow:** `.github/workflows/build.yml` (`ubuntu-latest`, Temurin JDK 17, installs `ffmpeg` for `MkvProbe` tests).
- **Triggers:** Push to `main`, any `v*` tag, and pull requests.
- **Signing:** Decodes `secrets.KEYSTORE_BASE64` into `$RUNNER_TEMP/glassplayer.keystore` and passes `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` to `app/build.gradle.kts` (`signingConfigs.create("environment")`).
- **Build & Test Command:** `./gradlew testDebugUnitTest testReleaseUnitTest assembleRelease`
- **Release Publishing:** Pushing a `v*` tag runs `gh release create "$TAG" app/build/outputs/apk/release/app-release.apk` (or `--clobber` upload if re-tagged).

### Standard Release Checklist
1. Bump `versionCode` (strictly monotonic) and `versionName` in `app/build.gradle.kts`.
2. Ensure `.codegraph/` is gitignored and `git status` is clean of local caches.
3. Commit on `main`, create annotated/lightweight tag `vX.Y.Z`, and push `origin main` + `origin vX.Y.Z`.
4. Watch CI:
   ```bash
   RUN_ID=$(gh run list --branch vX.Y.Z --limit 1 --json databaseId --jq '.[0].databaseId')
   gh run watch "$RUN_ID" --exit-status
   ```
5. On failure: `gh run view "$RUN_ID" --log-failed` -> fix -> commit -> force-move tag -> push -> re-watch.
6. Confirm signed APK asset on release: `gh release view vX.Y.Z --json tagName,url,assets`.
