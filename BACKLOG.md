# Backlog

- Viewport-aware player settings scroll. Fix direction from FINAL-MC.md: wait only on visibleItemsInfo.isNotEmpty() with an items-empty guard at the call site; needs an on-device remount test.
- WireByteBenchmarkTest single-flight case looks timing-sensitive (failed once, passed on rerun with no edits).
- A manual Trakt sync already running at Disconnect is not cancelled: a reply already received can still merge into local progress.
- A failed disk commit() when saving or clearing the Trakt login is not detected.
