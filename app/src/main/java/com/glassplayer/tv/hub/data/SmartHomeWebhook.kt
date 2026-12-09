package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Non-blocking smart-home lighting webhook client (Home Assistant, Philips Hue, Govee, Apple Shortcuts).
 * Fires a lightweight JSON POST {"event": "play"|"pause"|"stop", "title": "..."} on playback state changes.
 */
object SmartHomeWebhook {

    private val client: OkHttpClient by lazy {
        HubHttpClient.newBuilder()
            .cache(null)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    fun normalizeUrl(raw: String?): String {
        val trimmed = raw.orEmpty().trim()
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else ""
    }

    fun buildPayload(event: String, title: String): String = JSONObject()
        .put("app", "glassplayer")
        .put("event", event.trim().lowercase())
        .put("title", title.take(100))
        .put("timestampMs", System.currentTimeMillis())
        .toString()

    fun triggerAsync(
        scope: CoroutineScope,
        webhookUrl: String?,
        event: String,
        title: String = ""
    ) {
        val cleanUrl = normalizeUrl(webhookUrl)
        if (cleanUrl.isEmpty()) return
        val body = buildPayload(event, title)
        scope.launch(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url(cleanUrl)
                    .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                client.newCall(req).execute().close()
            }
        }
    }
}
