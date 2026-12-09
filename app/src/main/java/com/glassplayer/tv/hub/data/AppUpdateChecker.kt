package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub Releases (`usegreymatter/glassplayer/releases/latest`) with a 12-hour in-memory cache
 * and downloads APK updates atomically to a local destination file.
 */
class AppUpdateChecker(
    private val releaseApiUrl: String = DEFAULT_RELEASE_API_URL,
    httpClient: OkHttpClient? = null,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS
) {
    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private data class CachedRelease(val info: AppUpdateInfo?, val storedAtMs: Long)

    @Volatile
    private var cachedRelease: CachedRelease? = null

    fun clearCache() {
        cachedRelease = null
    }

    /**
     * Returns [AppUpdateInfo] if a newer GitHub release with an `.apk` asset is available,
     * or `null` if [currentVersionName] is already up to date.
     */
    suspend fun checkForUpdate(
        currentVersionName: String,
        forceRefresh: Boolean = false
    ): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        try {
            val now = System.currentTimeMillis()
            val cached = cachedRelease
            if (!forceRefresh && cached != null && now - cached.storedAtMs < cacheTtlMs) {
                val candidate = cached.info
                return@withContext Result.success(
                    candidate?.takeIf { isNewerVersion(it.versionName, currentVersionName) }
                )
            }

            val request = Request.Builder()
                .url(releaseApiUrl)
                .get()
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "GlassPlayerTV/$currentVersionName")
                .build()

            val body = client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("GitHub release check failed (HTTP ${resp.code})")
                }
                text
            }

            val json = JSONObject(body)
            val versionTag = json.optString("tag_name").trim()
            val versionName = normalizeVersion(versionTag)
            val releaseNotes = json.optString("body").trim()
            val assets = json.optJSONArray("assets")
            var apkUrl: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").trim()
                    val downloadUrl = asset.optString("browser_download_url").trim()
                    if (name.endsWith(".apk", ignoreCase = true) && isTrustedApkUrl(downloadUrl, releaseApiUrl)) {
                        apkUrl = downloadUrl
                        break
                    }
                }
            }

            val parsedInfo = if (versionName.isNotEmpty() && !apkUrl.isNullOrBlank()) {
                AppUpdateInfo(
                    versionTag = versionTag,
                    versionName = versionName,
                    apkDownloadUrl = apkUrl,
                    releaseNotes = releaseNotes
                )
            } else {
                null
            }

            cachedRelease = CachedRelease(parsedInfo, now)
            Result.success(parsedInfo?.takeIf { isNewerVersion(it.versionName, currentVersionName) })
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Streams an APK from [url] to [destFile] via a temporary file and atomic rename,
     * invoking [onProgress] with `0f..1f` when Content-Length is known.
     */
    suspend fun downloadApk(
        url: String,
        destFile: File,
        onProgress: ((Float) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val tmpFile = File(destFile.parentFile ?: File("."), "${destFile.name}.tmp")
        try {
            destFile.parentFile?.mkdirs()
            val request = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "GlassPlayerTV")
                .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("APK download failed (HTTP ${resp.code})")
                }
                val body = resp.body ?: throw IOException("Empty APK response body")
                val totalBytes = body.contentLength()
                var downloaded = 0L
                val buf = ByteArray(16 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                onProgress?.invoke((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                        output.flush()
                    }
                }
            }

            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress?.invoke(1f)
            Result.success(destFile)
        } catch (ce: CancellationException) {
            runCatching { tmpFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            Result.failure(t)
        }
    }

    companion object {
        const val DEFAULT_RELEASE_API_URL = "https://api.github.com/repos/usegreymatter/glassplayer/releases/latest"
        const val DEFAULT_CACHE_TTL_MS = 12L * 60L * 60L * 1000L // 12 hours

        fun isTrustedApkUrl(downloadUrl: String, apiUrl: String = DEFAULT_RELEASE_API_URL): Boolean {
            val lower = downloadUrl.trim().lowercase()
            if (lower.startsWith("https://github.com/usegreymatter/glassplayer/")) return true
            if (lower.startsWith("https://objects.githubusercontent.com/")) return true
            // Allow loopback URLs strictly when the release API itself is loopback (local unit tests)
            val apiLower = apiUrl.trim().lowercase()
            val isLocalTestApi = apiLower.startsWith("http://127.0.0.1:") || apiLower.startsWith("http://localhost:")
            return isLocalTestApi && (lower.startsWith("http://127.0.0.1:") || lower.startsWith("http://localhost:"))
        }

        fun normalizeVersion(raw: String): String =
            raw.trim().removePrefix("v").removePrefix("V").trim()

        /**
         * Semver comparison: returns `true` iff [latest] is strictly newer than [current].
         * Handles optional leading `v`/`V` and pre-release suffixes (`-rc1`, `-beta`, etc.).
         */
        fun isNewerVersion(latest: String, current: String): Boolean {
            val cleanLatest = normalizeVersion(latest)
            val cleanCurrent = normalizeVersion(current)
            if (cleanLatest.isEmpty() || cleanCurrent.isEmpty()) return false

            val latestCore = cleanLatest.substringBefore('-').substringBefore('+')
            val currentCore = cleanCurrent.substringBefore('-').substringBefore('+')
            val latestPre = '-' in cleanLatest
            val currentPre = '-' in cleanCurrent

            val latestParts = latestCore.split('.').map { it.toIntOrNull() ?: 0 }
            val currentParts = currentCore.split('.').map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(latestParts.size, currentParts.size)
            for (i in 0 until maxLen) {
                val l = latestParts.getOrElse(i) { 0 }
                val c = currentParts.getOrElse(i) { 0 }
                if (l != c) return l > c
            }
            // Same core version: stable release is newer than a pre-release
            return !latestPre && currentPre
        }
    }
}
