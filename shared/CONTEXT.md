# CONTEXT — shared (`:shared`)

Lifecycle: living

- **Inputs:** Trakt REST responses, OAuth refresh tokens, TMDB art callbacks, and `:shared/build.gradle.kts`.
- **Job:** Shared Android library (`package com.glassplayer.tv.hub.data`) providing platform-neutral Trakt API transport, token renewal serialization, delta library sync, and core media models consumed by `:app`.
- **Outputs:** `:shared` AAR compiled into `:app`, keeping TV-specific overloads (`app/.../hub/data/TraktClient.kt`) and token persistence (`app/.../hub/data/TraktLogin.kt`) cleanly isolated.
- **Human check:** `JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=~/Library/Android/sdk ./gradlew :shared:testDebugUnitTest --no-daemon --max-workers=2`.

## Module & Test Map (`4` main + `6` test `.kt` files)
- **Sources (`src/main/java/com/glassplayer/tv/hub/data/`):** `MediaModels.kt` (shared movie/show/episode value types), `TraktClient.kt` (HTTP client & pagination/empty-200 guards), `TraktSession.kt` (mutex-guarded OAuth token refresh), `LibrarySync.kt` (watched/watchlist merge & TMDB art hydration).
- **Unit tests (`src/test/java/com/glassplayer/tv/hub/data/`):** `TraktClientTest.kt`, `TraktClientStrictTest.kt`, `TraktSessionTest.kt`, `TraktDataSafetyTest.kt`, `LibrarySyncExtraTest.kt`, `LibrarySyncReviewTest.kt`.

Parent: [`../CONTEXT.md`](../CONTEXT.md) · Data invariants: [`../docs/icm/hub-and-data.md`](../docs/icm/hub-and-data.md).
