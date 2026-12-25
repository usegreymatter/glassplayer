# GlassPlayer — Project Context

Lifecycle: living

GlassPlayer is a Clean-Shell 4K HDR media player for Android TV, Google TV, and Android phones/tablets (Kotlin + Jetpack Compose).
The repository comprises **2 Gradle modules**: **`:app`** (unified Android TV + Phone/Tablet APK) and **`:shared`** (Trakt sync, session, and shared media models library).

## Contracts & Navigation (`<=2` Hops)
- [CLAUDE.md](CLAUDE.md) — Root orientation, CodeGraph commands, and local/CI Gradle checks.
- [app/CONTEXT.md](app/CONTEXT.md) — Unified `:app` playback engines, HUD, manifests, and unit test contract.
- [app/src/main/java/com/glassplayer/tv/hub/CONTEXT.md](app/src/main/java/com/glassplayer/tv/hub/CONTEXT.md) — 8-subpackage Compose Hub UI, data, versions, focus, and voice map.
- [shared/CONTEXT.md](shared/CONTEXT.md) — `:shared` Trakt client, token session, library sync, and media models contract.
- [docs/CONTEXT.md](docs/CONTEXT.md) & [docs/icm/architecture-and-ownership.md](docs/icm/architecture-and-ownership.md) — System architecture and swarm file-ownership locks.
