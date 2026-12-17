package com.glassplayer.tv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs submitted tasks strictly one at a time in submission order (e.g. Trakt scrobble requests,
 * so a pause can never overtake a later start). A failing task does not stop the queue.
 */
internal class SerialTaskQueue(scope: CoroutineScope, dispatcher: CoroutineDispatcher) {
    private val channel = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch(dispatcher) {
            for (task in channel) {
                try {
                    task()
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    // Rethrow only when the consumer itself is cancelled; a task's own cancellation is swallowed
                    if (!currentCoroutineContext().isActive) throw ce
                } catch (_: Exception) {
                }
            }
        }
    }

    fun submit(task: suspend () -> Unit) {
        channel.trySend(task)
    }
}
