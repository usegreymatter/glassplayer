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
- FLAKY test (not touched by this batch): LanConfigWriteOnlyUrlsTest.staleRelayOverwrite_isRejected failed once with 401 instead of 409, then passed 3 full runs in a row.
- Kids Mode: the Taste DNA prompt's hiddenTitles is built from unfiltered entries and cached Home rows, so a blocked title can reach it.
- Subs: a source switch or reconnect of the same title drops a downloaded or translated subtitle path and falls back to the session's own file.
- Subs: a source switch or reconnect does not cancel an in-flight translation, and a late finish can clear a newer search or translate spinner or show a stale failure toast.
- Subs: a comma list of languages is cached under the first one, so an English fallback can be served as Arabic later (current callers pass one code).
- Subs: voice capture is handed the session's subtitle file directly, outside the playback binding (not tested).
- Tests: the subtitle binding tests check source text, not runtime interleavings.

## Lifecycle, main-thread and memory audit follow-ups (2026-12-23)
- HIGH trakt: a Trakt renewal refusal arriving late can cancel a fresh sign-in in progress (TraktSession renewal, TraktLogin clearRefused); fence on the renewal's own generation.
- MEDIUM player: a freshly resolved same-title launch with cached English subtitle is treated as inherited and a downloaded Arabic one overrides it (PlaybackBound).
- MEDIUM grid: recommendation grids for one heading share a screen identity, so a late key read can act on a different grid (OffMainReads).
- Kids Mode (held): viewer content can survive a Kids toggle; Movie Night generation is captured too late; phone magnet orders show unrated titles to a Kids viewer; a deferred deep link survives a profile switch.
- Needs a TV: MPV main-thread native calls lack the native gate lock; track list may lag quick track cycling.
- Watch Party: hosting and clearing Real-Debrid auth still read the key store on the main thread.
- Player: exit position can be about 250 ms stale because the old engine is released before it is captured.
- Pairing: the QR bitmap is larger than needed.
- Audit scope: phone/ and shared/ were not covered by the lifecycle, main-thread and memory audit.
