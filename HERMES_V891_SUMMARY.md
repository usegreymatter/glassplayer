# GlassPlayer v8.9.1 — Round A summary

Version 8.9.1 (versionCode 95). Local commits on `hermes/v8.9.1`, base 9f0776d. Not pushed, not device-tested.

## What changed (one commit per item)

1. **STT model.** `OpenAiVoiceClient.DEFAULT_TRANSCRIBE_MODEL` is now `gpt-transcribe` (`gpt-4o-mini-transcribe` shuts down 2027-02-26). No user-facing model setting exists; the only override is the `model` parameter of `transcribeAudio`. `migrateTranscribeModel()` maps the legacy id to the default at the point of use, so any caller or stored value passing the old name is upgraded. Request shape unchanged. Comments in `GlassHubNavHost.kt` / `HubViewModel.kt` updated. Test: `TranscribeModelMigrationTest`.
2. **"Hold OK" hint.** One copy string (`HUB_LONG_PRESS_HINT`) and one component (`HubLongPressHint`) in `HubTheme.kt`. Spatial Home now draws it in the bottom safe-area gutter instead of in the tab row. Non-Spatial Home shows it once (the footer); the Continue Watching / Trending Movies header copies were removed. Library reuses the same string.
3. **Hero title.** Both Home heroes (Spatial, and the pinned hero in `HubHomeScreen`) use the start-aligned text title, not the TMDB logo. The "YOU CAN SEE" indent is baked into the logo artwork (the poster shows it too), so it cannot be fixed in layout code. Detail and screensaver still use logos.
4. **HUD quality labels.** 720P / 30p / HDR etc. are now plain muted text (`HudQualityLabel`), no fill, no border. `GlassBadge` stays for the "AI" / "X-RAY" tags in sheets.
5. **Debug stats overlay — case: already off by default in release; no code change.** The in-app stats pill is opt-in (`PlayerPrefs.showStats` default `false`, toggled via Settings → "Stream Stats HUD"), drawn top-right, with no debug-build branching. The top-left `00:00:07.133 / 214` in the screenshots is burned into the synthetic test clip (`h264 120`): 7.367 s × 30 fps = 221 matches the frame counter. It is not app UI.
6. **Engine / Player Settings sheet.** On TV the sheet now sits above the bottom HUD (top 24dp, bottom 96dp padding), so Audio/Settings stay visible. `GlassSheetList` gets bottom content padding and a bottom fade while more rows exist (the list already scrolled with focus). The outer Quick Fix card is removed; the Quick Fix header and each of its three rows are separate lazy items, so D-pad focus on rows 2-3 scrolls them into view on short (640x360dp) viewports.
7. **Memory budget.** `DisplayCapabilities.currentMemoryBudget(context)` is computed once per process (double-checked, `@Volatile` + `synchronized`). Signature unchanged, so `V710GoatTierTest`'s source assertion still holds. Only a successful probe is cached; the 3072 MB fallback (probe throws / no ActivityManager) is returned uncached and retried on the next call. Test: `MemoryBudgetCacheTest`.
8. **Version + this file.**

## Master Chief: screenshot-verify on device (1920x1080)

- Home: no text collides with the tab row or the "Animation" chip; "Hold OK for options" appears centered at the very bottom until first long-press; hero title is one left edge, matching the tab row.
- Home pinned hero (non-Spatial layout, if reachable): text title, no logo.
- Player t1: top-left shows the title and plain grey text labels (no filled pills, no red tint). Top-left timecode only on the test clip. With Stream Stats HUD off, no stats pill top-right.
- Player Settings sheet: opens fully above the Audio/Settings buttons; bottom fade visible; D-pad down reaches Sleep Timer (last row) fully; no card around the Quick Fix rows.
- Voice mic: transcription still returns text with `gpt-transcribe` (needs a real key; not exercisable offline).
- Phone `<600dp`: Settings sheet placement unchanged (centered).

## Backlog (out of scope)

- Sheet secondary text is 11sp (audit item 11; needs 24sp-at-TV-scale pass).
- "Finish TV Setup" gold pill on Home hero (audit item 8).
- Dim HUD behind the sheet (audit P4 option).
- Poster focus scale/outline, full focused-title under posters, toolbar icon labels, press-count fixes, Arabic/RTL (audit items 9, 10, 7, 13).
- Other callers of `currentMemoryBudget` still run on first call on the main thread (once); `getMemoryInfo` could be warmed in `GlassPlayerApp.onCreate` (already calls it).
- Logo artwork is dropped from Home heroes; a stacked-logo detector could bring logos back for single-line artwork.
