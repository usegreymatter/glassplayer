package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

// Runs [action] for a value only after no newer one has arrived for [quietMs]. With snapshotFlow,
// this debounces fast-changing Compose state without reading it during composition.
internal suspend fun <T> Flow<T>.collectAfterQuiet(quietMs: Long, action: suspend (T) -> Unit) {
    collectLatest { value ->
        delay(quietMs)
        action(value)
    }
}
