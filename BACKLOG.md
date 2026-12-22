# Backlog

- Viewport-aware player settings scroll. Fix direction from FINAL-MC.md: wait only on visibleItemsInfo.isNotEmpty() with an items-empty guard at the call site; needs an on-device remount test.
- WireByteBenchmarkTest single-flight case looks timing-sensitive (failed once, passed on rerun with no edits).
- A manual Trakt sync already running at Disconnect is not cancelled: a reply already received can still merge into local progress.
- A failed disk commit() when saving or clearing the Trakt login is not detected.
- Voice: a cancelled or superseded capture attempt logs voice_attempt before the capture unwinds, so its route diagnostics are lost.
- Trakt: Connect reads the key store on the main thread and can block behind a disk commit.
- Trakt: publishOrErase reads the key store before its generation check.
- Trakt: TraktDeviceCode, TraktTokenResponse and HubCredentials have unredacted toString().
