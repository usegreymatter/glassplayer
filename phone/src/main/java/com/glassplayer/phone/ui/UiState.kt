package com.glassplayer.phone.ui

import com.glassplayer.phone.SignedOutException
import com.glassplayer.tv.hub.data.TraktException
import kotlinx.coroutines.CancellationException
import java.io.IOException

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Ready<T>(val data: T) : UiState<T>

    sealed interface Failure : UiState<Nothing>
    data object NoConnection : Failure
    data object SignedOut : Failure
    data object Error : Failure
}

fun Throwable.toFailure(): UiState.Failure = when (this) {
    is SignedOutException -> UiState.SignedOut
    is TraktException -> UiState.Error // an IOException too, but the server did answer
    is IOException -> UiState.NoConnection
    else -> UiState.Error
}

suspend fun <T> uiStateOf(block: suspend () -> T): UiState<T> = try {
    UiState.Ready(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    e.toFailure()
}
