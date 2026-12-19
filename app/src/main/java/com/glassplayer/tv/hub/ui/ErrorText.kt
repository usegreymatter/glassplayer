package com.glassplayer.tv.hub.ui

import android.content.Context
import androidx.annotation.StringRes
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.RealDebridException
import com.glassplayer.tv.hub.data.TraktException
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException

/**
 * How a failure is worded on screen. Client exceptions carry English text meant for logs, so the wording comes from
 * their type and codes. [literal] is only used for text the app itself already localised.
 */
internal data class ErrorWording(@StringRes val res: Int = 0, val code: Int? = null, val literal: String? = null)

/** null = nothing specific is known: the caller's own fallback resource applies. */
internal fun errorWording(t: Throwable?): ErrorWording? = when (t) {
    null -> null
    is DebridException -> debridWording(t)
    is OpenAiVoiceClient.OpenAiApiException -> when (val c = t.statusCode) {
        401 -> ErrorWording(R.string.error_openai_key)
        429 -> ErrorWording(R.string.error_openai_rate)
        in 500..599 -> ErrorWording(R.string.error_openai_down, c)
        else -> ErrorWording(R.string.error_openai_failed, c)
    }
    is TraktException -> when (val c = t.httpCode) {
        null -> ErrorWording(R.string.error_trakt_creds)
        401 -> ErrorWording(R.string.error_trakt_auth)
        else -> ErrorWording(R.string.error_trakt_failed, c)
    }
    // SocketTimeoutException is an InterruptedIOException
    is UnknownHostException, is ConnectException, is InterruptedIOException -> ErrorWording(R.string.error_network)
    // The view models throw these with getString() messages
    is IllegalStateException -> t.message?.takeIf { it.isNotBlank() }?.let { ErrorWording(literal = it) }
    else -> null
}

private fun debridWording(e: DebridException): ErrorWording {
    val rd = e as? RealDebridException
    val http = e.httpCode
    return when {
        e.isSingleIpViolation ->
            ErrorWording(if (rd != null) R.string.error_rd_other_network else R.string.error_debrid_other_network)
        rd != null && (rd.errorCode == 8 || http == 401) -> ErrorWording(R.string.error_rd_reconnect)
        http == 401 -> ErrorWording(R.string.error_debrid_key)
        rd?.errorCode == 21 -> ErrorWording(R.string.error_rd_too_many)
        rd?.errorCode == 34 || http == 429 -> ErrorWording(R.string.error_debrid_rate)
        http == 408 -> ErrorWording(R.string.error_debrid_timeout)
        http == 404 -> ErrorWording(R.string.error_debrid_no_stream)
        http in 500..599 -> ErrorWording(R.string.error_debrid_down, http)
        else -> ErrorWording(R.string.error_debrid_failed, http)
    }
}

internal fun Context.errorText(t: Throwable?, @StringRes fallback: Int, vararg args: Any?): String {
    val wording = errorWording(t)
        ?: return if (args.isEmpty()) getString(fallback) else getString(fallback, *args)
    return wording.literal
        ?: wording.code?.let { getString(wording.res, it) }
        ?: getString(wording.res)
}

internal fun HubViewModel.errorText(t: Throwable?, @StringRes fallback: Int, vararg args: Any?): String =
    appContext.errorText(t, fallback, *args)

private val STREAM_COUNT = Regex("""(\d+)/(\d+)""")

/** "n of m" from a debrid client's English progress line, or null when it carries no count. */
internal fun streamProgressCount(status: String): Pair<Int, Int>? =
    STREAM_COUNT.find(status)?.let { m ->
        val n = m.groupValues[1].toIntOrNull()
        val total = m.groupValues[2].toIntOrNull()
        if (n != null && total != null) n to total else null
    }

internal fun Context.providerProgressText(status: String): String =
    streamProgressCount(status)?.let { (n, total) -> getString(R.string.status_checking_stream, n, total) }
        ?: getString(R.string.status_checking_services)
