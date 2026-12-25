# GlassPlayer — System Map (`docs/CONTEXT.md`)

Lifecycle: living

> Layer 2 of the ICM hierarchy. Start at [CLAUDE.md](../CLAUDE.md), use this map to orient across modules and swarm ownership zones, then drill into `docs/icm/*.md`.

## System Architecture

```mermaid
flowchart LR
    UI["Hub UI (Compose)\nHome / Spatial Stage / Search\nDetail / Settings / VoiceOverlay"]
    VM["HubViewModel\n+ GlassHubNavHost"]
    DATA["Hub Data Clients\nTmdb · MultiDebrid · Scraper\nRanker · Subs · IntroDb\nFamilySkip · Progress · LAN"]
    ACT["MainActivity\nACTION_VIEW · PiP · 24Hz\nAuto-Subs · Family Runner"]
    ENG["Playback Engines\nMedia3Engine <-> MpvEngine\n(EngineHandoff · AudioSync)"]
    HUD["MinimalGlassOverlay\nD-pad Scrub · Touch Gestures\nSoft-HDR Subs · Panic Skip"]

    UI <--> VM
    VM <--> DATA
    VM --> ACT
    ACT --> ENG
    ACT <--> HUD
    ENG --> HUD
    DATA -. "Progress / Prefs / Subs / EDL" .-> ACT
```

## Domain Guides (`docs/icm/`)
- **[playback-and-hud.md](icm/playback-and-hud.md)** — Engines, `EngineHandoff`, PiP, 24Hz matching, HUD gestures, Family Skip & Auto-Subs, resume/MPVLib/RTL invariants.
- **[hub-and-data.md](icm/hub-and-data.md)** — Data clients, `FamilySkipEngine` / `PlayerPrefs` APIs, caching, persistence, and threading rules.
- **[ui-and-navigation.md](icm/ui-and-navigation.md)** — Compose TV/Phone screens, Spatial Stage, Search, themes, 0-byte scroll, `<600dp` layout, D-pad focus.
- **[security-and-ci.md](icm/security-and-ci.md)** — Clean-Shell policy, signed [source-config.md](source-config.md), LAN/APK/ZIP security invariants, and GitHub Actions build/sign/release runbook.

Module contracts: [`../app/CONTEXT.md`](../app/CONTEXT.md) · [`../app/src/main/java/com/glassplayer/tv/hub/CONTEXT.md`](../app/src/main/java/com/glassplayer/tv/hub/CONTEXT.md) · [`../shared/CONTEXT.md`](../shared/CONTEXT.md) · [architecture-and-ownership.md](icm/architecture-and-ownership.md).
