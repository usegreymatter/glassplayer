# Backlog

- Viewport-aware player settings scroll. Fix direction from FINAL-MC.md: wait only on visibleItemsInfo.isNotEmpty() with an items-empty guard at the call site; needs an on-device remount test.
- WireByteBenchmarkTest single-flight case looks timing-sensitive (failed once, passed on rerun with no edits).
- A manual Trakt sync already running at Disconnect is not cancelled: a reply already received can still merge into local progress.
- A failed disk commit() when saving or clearing the Trakt login is not detected.
- Voice: a cancelled or superseded capture attempt logs voice_attempt before the capture unwinds, so its route diagnostics are lost.
- Trakt: Connect reads the key store on the main thread and can block behind a disk commit.
- Trakt: publishOrErase reads the key store before its generation check.
- Trakt: TraktDeviceCode, TraktTokenResponse and HubCredentials have unredacted toString().
- Trakt: other calls (not the watchlist) can read a new token with the old login generation.
- Trakt: if reading the stored login throws just after a new token is written, the old account's queued taps could go to the new account.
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
- Trakt: a delayed Watchlist removal can be recorded into a newer sign-in's sync folder.
- Trakt: a token renewal started by an earlier screen instance can save again after a later instance disconnected.
- Subs: online subtitle cache file names can collide for ID-less titles that differ only in punctuation (for example A:B and A?B).
- Player: activePlayerChapters is not tied to a playback, and AI chapter generation is not cancelled on a Player-to-Player handoff (from reading, not tested).
- Subs: a source switch or reconnect of the same title drops a downloaded or translated subtitle path and falls back to the session's own file.
