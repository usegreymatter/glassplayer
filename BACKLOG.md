# Backlog

- Viewport-aware player settings scroll. Fix direction from FINAL-MC.md: wait only on visibleItemsInfo.isNotEmpty() with an items-empty guard at the call site; needs an on-device remount test.
- WireByteBenchmarkTest single-flight case looks timing-sensitive (failed once, passed on rerun with no edits).
- Trakt: a failed save or erase of the login is retried only at the next Home refresh or Trakt call of the same process.
- Trakt: Disconnect cancelling Sync now and the after-tap sync is tested at job level only; the suppressed toasts have no test.
- Voice: a cancelled or superseded capture attempt logs voice_attempt before the capture unwinds, so its route diagnostics are lost.
- Watchlist: a sign-out or profile switch during a sync shows the generic sync error.
- Watchlist: a tap while signed out starts a sync that fails harmlessly; the tap stays queued.
- Watchlist (nit): a failed backup rename leaves its .tmp file behind.
- Watchlist (nit): the per-request check looks at the login only; the profile check is in TvTraktSession.
- Watchlist: toggle does not check Kids Mode on the default profile; its taps are sent when Kids Mode is turned off.
- Watchlist: a title added after the first run and refused by Trakt (400, 404, 422) leaves the TV.
- Watchlist (nit): an open detail screen does not refresh its saved state after a background sync.
- Watchlist: a crash between saving and recording a tap can undo an add (from reading, not tested).
- Watchlist: an empty but successful Trakt reply empties the TV list (from reading, not tested).
- Watchlist: titles pulled from Trakt have no poster (from reading, not tested).

## Night-watch batch 3 follow-ups (2026-12-23)
- MINOR grid: a load-more failure that lands after the viewer left that grid still toasts and uses up its one notice (HubViewModel.loadMorePosterGrid; guard failed/notify by routeKey).
- MINOR grid: PageFailureNotice.reset() clears every grid's notice; reset only the key that succeeded.
- MINOR voice (pre-existing): an explicit person search during playback swallows a network error and reads as "unsupported command" (searchCatalogWithPersonFilmography).
- MINOR voice (pre-existing): find-similar calls searchMulti without kidsMode, for both the reference and curated titles. Check this against the Kids profile first.
- NIT voice: run the find-similar reference lookup on Dispatchers.IO like the curated ones (keyStore.getWatchRegion()).
- NIT subs: moveSrt is only exercised on the host JVM; check on a TV device if subtitles can live on external storage.
- Kids Mode: the Taste DNA prompt's hiddenTitles is built from unfiltered entries and cached Home rows, so a blocked title can reach it.
- Subs: a source switch or reconnect of the same title drops a downloaded or translated subtitle path and falls back to the session's own file.
- Subs: a source switch or reconnect does not cancel an in-flight translation, and a late finish can clear a newer search or translate spinner or show a stale failure toast.
- Subs: a comma list of languages is cached under the first one, so an English fallback can be served as Arabic later (current callers pass one code).
- Subs: voice capture is handed the session's subtitle file directly, outside the playback binding (not tested).
- Tests: the subtitle binding tests check source text, not runtime interleavings.
- Fetched subtitle is not kept across a source switch or relaunch (removed in Batch 5C: the carry-over could leave the old player engine running; redo with engine identity keyed on the playback).

## Batch 5G Kids Mode (2026-12-24)
- MEDIUM (adult, pre-existing) Home Cache: the cache can serve the wrong file because a numeric TMDB id can collide across media types (movie vs TV). This is a potential risk, not a confirmed incident. The server protocol was not changed.
- Player (adult): resolveHudTitle mishandles titles such as "1917" (PlayerEngine).
- Trakt: Sync now can clear a saved login after a refused renewal (TraktSession renewal path); in Kids Mode this can sign Trakt out.
- Update: a download cancelled by switching to Kids keeps running; a second Install before it ends writes the same temporary file (signature check is the guard).
- Kids Mode: the Real-Debrid card still shows its "connect" text, without a button, on a Kids profile with no account.
- Open: an adult profile's launch lock is not part of the decision to open a video from another app while Kids is active.
- Kids Mode: when a rating lookup fails, Retry does not reload Home deck grids or voice result grids (hides too much, not too little).
- Kids Mode: if every rating lookup fails, a "More like this" or person grid never opens; Retry reloads the current screen (hides too much, not too little).
- Open: if the PIN of the only adult profile cannot be read, Kids Mode stays locked (by design) and there is no recovery path short of clearing app data.

## Lifecycle, main-thread and memory audit follow-ups (2026-12-23)
- MEDIUM (pre-existing) Grid: poster-grid pagination can stay stuck with isLoadingMore=true when Detail opens while a page loads (settle the originating back-stack entry by route identity).
- Kids Mode (held): addressed by Batch 5G, which covers viewer content surviving a Kids toggle, Movie Night generation captured too late, phone magnet orders showing unrated titles to a Kids viewer, and a deferred deep link surviving a profile switch. This does not make Kids Mode secure or release-ready.
- Needs a TV: MPV main-thread native calls lack the native gate lock; track list may lag quick track cycling.
- Watch Party: hosting and clearing Real-Debrid auth still read the key store on the main thread.
- Player: exit position can be about 250 ms stale because the old engine is released before it is captured.
- Pairing: the QR bitmap is larger than needed.
- Audit scope: phone/ and shared/ were not covered by the lifecycle, main-thread and memory audit.

## Batch 5D Codex review follow-ups (2026-12-23)
- MEDIUM (finding 10) Subtitles: unmatched cloud episodes lose season/episode and share one subtitle cache identity (HubViewModelSocialAndOps.kt:558-595).
- MEDIUM (finding 11) Watch Party: a command from a room already left can still pause, seek or navigate (WatchPartyClient.kt:98-158, HubViewModelSocialAndOps.kt:1053-1086).
- LOW (finding 12) Playback: show-track preference is still read from disk on Main (HubViewModelPlayback.kt:41-47, WatchProgressStore.kt:427-435).
- LOW AI chapters: chapters still being generated are dropped on a same-title source change (app/src/main/java/com/glassplayer/tv/hub/ui/PlaybackBound.kt:87).
- LOW Diagnostics: clearing can block Main behind the startup log read (FlightRecorder.kt:291-295,382-405).
- LOW Subtitles: temp file cleanup relies on wall-clock age (SubtitleDownloadClient.kt:420-423).
- MEDIUM (base) Voice/AI: a published scene seek can reach a replacement playback (HubViewModelVoiceAndAi.kt:1012-1066, MainActivity.kt:1310-1315).
- LOW Trakt: Disconnect stays not durable if the process dies, or the disk accepts no write, before the signed-out marker lands; after a failed erase the hidden tokens stay on disk until the next sign-in or disconnect.
- MEDIUM Cloud: a tracked download pushed past the first 20 cloud results stops being tracked, so no ready notice (a lookup-based fix was reverted: it needs orders owned by their profile and provider account).
- LOW Cloud: a cancelled cloud file resolve can clear its successor's spinner.
- LOW Playback: an old player engine can finish a newer press's startup timing.
- LOW (suspected) Playback: a late non-cancellation failure can clear the next press's spinner.
- MEDIUM (base) Cloud: a pending delete confirmation can go to a newly selected provider.
- MEDIUM (base) Cloud: a Cloud refresh that suspends across a viewer change can publish to the new viewer.
- MEDIUM (base) Cloud: saving a new debrid key clears no provider cache, so an unforced refresh can briefly show the old list.
- LOW Cloud: a late delete can hide a row with the same id in the next account's list; delete history grows for the app's lifetime.
- MEDIUM, already in the base: when the Hub is first built while external playback is closing, its startup can bind the phone remote server before the external server's stop is queued, leaving the Hub on the fallback port (HubViewModel init; MainActivity starts the build before the external player is disposed). The stop barrier narrows this but does not close it.
