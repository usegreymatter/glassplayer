# GlassPlayer v8.9.0 audit fixes — summary (packet v890-r1)

Branch hermes/v8.9.0-audit-fixes (base origin/main 2f956ae, v8.8.4). Local commits only; not pushed.
Status: **BLOCKED at review gate (r1c)** — r1 MAJORs 1–7 fixed in source (r1c); the r1c Codex re-review found 0 BLOCKER / 4 new MAJOR (below). Not pushed. Do not push/merge until resolved or accepted by Yousef.
Builder: Claude (Sonnet). Reviewer: Codex (OpenAI). Tests: 329 baseline -> 395 (debug and release), 0 failures. assembleDebug and assembleRelease both build (no keystore needed locally).

## Per-item status (implemented + unit-tested)
- 1a MPV teardown: destroy/detach outside mpvLock, idempotent release (NativeTeardown.kt). removeObserver also moved outside the lock (bytecode showed it would still deadlock).
- 1b Duplicate frame-rate setter removed from MainActivity. 1c KEEP_SCREEN_ON only while playing/buffering. 1d Media3 buffer 160 MiB on <=4608 MiB RAM; KDoc fixed.
- 2a withTimeout 15 s, 8 s per provider, maxAttempts 4, user message, cancellation propagates. 2b RD/AD rethrow IOException/5xx. 2c one bounded retry on Media3 2000-2999 with link-cache invalidation. 2d AllDebrid /v4.1 status, wrong-title fallback removed (UNVERIFIED against live service; docs disagree on magnet/files path, used /v4/magnet/files). 2e Content-Range 0-0/* accepted, redirect target returned. 2f CancellationException rethrown.
- 3a STT failure -> Google recognizer fallback. 3b cancellable transcription, 10 s deadline, curatedTitles duplicate removed (old replies still parse). 3c franchise/genre no longer hijacked as actor; decade/era parsing.
- 4a overlay position isolated; 4b Home lastInteractionMs/hero focus not read at composition; 4c JSON-quoted secret redaction; 4d glassplayer://voice host removed (merged manifest verified: only `detail` BROWSABLE host remains, .VoiceLauncherActivity present).
- 5a versionCode 94 / versionName 8.9.0.
- r1b: crash on external link while on Home (F1) — conditional collectAsState in PlayerScreen made unconditional; source-level guard test added (no compose test infra); emulator gate G11 required. testDebugUnitTest+testReleaseUnitTest 397 each (395 + 2 new), 0 failures; assembleRelease OK.

## r1 findings 1–7 — FIXED in r1c (kept for history)
1. MAJOR: queued network error from source A can pass the recovery guard after the user switches to source B (needs a playback generation counter). PlaybackRecovery.kt:44
2. MAJOR: direct-link provenance lost; RD returning an addon direct URL gets credited, recovery then skips RD and TorBox misses the hash. RealDebridClient.kt:523, MultiDebridRouter.kt:100
3. MAJOR: Next Episode with no prefetch still calls smartPlay without the 15 s deadline. HubViewModelPlayback.kt:1376
4. MAJOR (fix-round regression): reconnect refuses a working URL after a transient outage when there is no alternate source (no same-URL bounded retry). PlaybackRecovery.kt:57
5. MAJOR: after STT fallback the intent can still hit OpenAI with a rejected key (Search path: dismissVoice clears the flag) or be treated as a literal title. HubViewModelVoiceAndAi.kt:837, GlassHubNavHost.kt:148
6. MAJOR (fix-round regression): in-player unsupported voice command after STT fallback becomes a SearchQuery and closes playback. LocalVoiceCommandParser.kt:146
7. MAJOR: with both keys set, submitting "horror movies from the 1990s" takes the Smart Brain branch and can bypass filtered discovery if OpenAI fails. HubViewModel.kt:1983

Fixed after round 1: RD cloud-lookup outage propagation, AllDebrid folder paths, single 10 s OpenAI deadline, franchise pagination query, cancellation test strength.

## BACKLOG (minor)
r1b review minors: gate hubVmForFlows on hubSession != null so external playback never reads outgoing Hub state (transient first-frame only); guard test is regex-level (G11 is the runtime gate); root-cause wording unconfirmed without emulator. Franchise list is hand-written (unlisted franchises e.g. "Bourne movies" still treated as a person). Genre discovery needs a TMDB key. Transcription retry on 429/502/503 still inside the 10 s deadline. Several files grew past 500 lines (HubViewModelPlayback.kt, AllDebridClient.kt). ViewModel wiring of new helpers has no JVM test (no Robolectric).

## Ratified non-changes
CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS kept (default asserted by test + comment). MainActivity onNewIntent ACTION_MAIN -> Voice Mic kept.

## Needs on-TV verification
MPV exit/engine swap; ambient mode while paused; Wi-Fi drop reconnect; Google voice prompt when OpenAI fails; player timeline/scrub/skip intro/up next; Home screensaver after 2 min and hero focus; Star button opens mic; AllDebrid resolve; 24p behaviour unchanged (seamless-only).

## Deferred
None by builder.

## r1c results (packet v890-r1c)
Builder: Claude Sonnet. Reviewer: Codex (OpenAI), 1 review + 1 fix round + 1 re-review. Tests 397 -> 415 (debug and release), 0 failures; testDebugUnitTest testReleaseUnitTest assembleRelease exit 0.
Fixed (none descoped): 1 playbackId carried by the player callback, recovery compares it (same-URL A/B safe); 2 provider not credited for addon direct links (id pattern *direct_N); 3 Next Episode without prefetch runs under ResolveDeadline; 4 one same-URL retry after 1.5 s backoff when no replacement; retry spent only after replay, reset on new playback; 5 OpenAI 401/403 remembered per key for the session, recorded against the key actually sent; 6 in-player unsupported command shows hint, "play X" leaves player only on a title match; 7 genre/decade queries go to filtered TMDB discovery before Smart Brain.
Review round 1 (6 MAJOR) fixed; re-review round 2 left 0 BLOCKER / 4 MAJOR — BLOCKED, not looped:
 R1. Next Episode: cloud-branch resolveAndLaunch drops the deadline; subtitle lookup can add ~1.5 s after the deadline (HubViewModelPlayback.kt:423, :1536).
 R2. "play it louder" with OpenAI on: Smart Brain parse failure -> title lookup can auto-play an unrelated single result (VoiceSessionController.kt:207, :847; LocalVoiceCommandParser.kt:148).
 R3. "recommend horror movies from the 1990s" on Home with both keys still goes to Smart Brain (TmdbClient.kt:1303); zero-result discovery also falls to Smart Brain (HubViewModel.kt:2027).
 R4. Pending voice lookup (searchJob) not cancelled when Next Episode replaces the player; delayed "play Dune" can start over episode B (HubViewModelVoiceAndAi.kt:841, :878; HubViewModelPlayback.kt:1382).
Minor backlog: key rejection compares raw strings (quoted vs unquoted key).
Needs on-TV check: Wi-Fi drop reconnect (same-URL retry), voice during playback, Next Episode timeout.
r1d: MPV switch ANR (F2) — mpv callbacks now only enqueue to NativeEventWorker; getPositionMs is lock/JNI-free. Not compiled or tested by builder; needs on-TV engine-switch check.
