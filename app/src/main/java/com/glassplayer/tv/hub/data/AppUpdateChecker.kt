package com.glassplayer.tv.hub.data

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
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

    private val downloadClient: OkHttpClient = client
        .newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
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
        val parentDir = destFile.parentFile
            ?: return@withContext Result.failure(IOException("APK destination must have a parent directory"))
        var ownTmpFile: File? = null // never shared: a cancelled attempt can outlive the start of the next
        try {
            parentDir.mkdirs()
            val canonicalParent = parentDir.canonicalPath
            val canonicalDest = destFile.canonicalPath
            if (!canonicalDest.startsWith(canonicalParent + File.separator)) {
                throw IOException("Invalid APK destination path")
            }

            var currentUrl = url.trim()
            if (!isTrustedApkUrl(currentUrl, releaseApiUrl)) {
                throw IOException("Untrusted APK download URL")
            }

            var redirectCount = 0
            while (true) {
                val request = Request.Builder()
                    .url(currentUrl)
                    .get()
                    .header("User-Agent", "GlassPlayerTV")
                    .build()

                val nextRedirectUrl = downloadClient.newCall(request).execute().use { resp ->
                    if (resp.isRedirect) {
                        val location = resp.header("Location")?.trim()
                            ?: throw IOException("APK download redirect missing Location header")
                        val resolved = resp.request.url.resolve(location)?.toString()
                            ?: throw IOException("Invalid APK redirect Location")
                        redirectCount++
                        if (redirectCount > MAX_APK_REDIRECTS) {
                            throw IOException("Too many redirects while downloading APK")
                        }
                        if (!isTrustedApkUrl(resolved, releaseApiUrl)) {
                            throw IOException("Untrusted APK redirect URL")
                        }
                        return@use resolved
                    }
                    if (!resp.isSuccessful) {
                        throw IOException("APK download failed (HTTP ${resp.code})")
                    }
                    val body = resp.body ?: throw IOException("Empty APK response body")
                    val totalBytes = body.contentLength()
                    if (totalBytes > MAX_APK_BYTES) {
                        throw IOException("APK exceeds maximum allowed size of 150 MiB")
                    }
                    var downloaded = 0L
                    val buf = ByteArray(16 * 1024)
                    val tmpFile = File.createTempFile("${destFile.name}.", ".tmp", parentDir)
                    ownTmpFile = tmpFile
                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            while (true) {
                                val read = input.read(buf)
                                ensureActive() // the read blocks, so cancellation is only seen here
                                if (read < 0) break
                                downloaded += read
                                if (downloaded > MAX_APK_BYTES) {
                                    throw IOException("APK download exceeded maximum allowed size of 150 MiB")
                                }
                                output.write(buf, 0, read)
                                if (totalBytes > 0L) {
                                    onProgress?.invoke((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                            output.flush()
                        }
                    }
                    null
                }
                if (nextRedirectUrl != null) {
                    currentUrl = nextRedirectUrl
                } else {
                    break
                }
            }

            val tmpFile = ownTmpFile ?: throw IOException("Empty APK response body")
            ensureActive()
            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress?.invoke(1f)
            Result.success(destFile)
        } catch (ce: CancellationException) {
            runCatching { ownTmpFile?.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { ownTmpFile?.delete() }
            Result.failure(t)
        }
    }

    fun verifyApkSignatureMatchesInstalled(context: Context, apkFile: File): Boolean =
        Companion.verifyApkSignatureMatchesInstalled(context, apkFile)

    companion object {
        const val DEFAULT_RELEASE_API_URL = "https://api.github.com/repos/usegreymatter/glassplayer/releases/latest"
        const val DEFAULT_CACHE_TTL_MS = 12L * 60L * 60L * 1000L // 12 hours
        const val MAX_APK_BYTES = 150L * 1024L * 1024L // 150 MiB
        private const val MAX_APK_REDIRECTS = 5
        private val STRICT_VERSION_REGEX = Regex("^[0-9]+(\\.[0-9]+){1,3}(-[A-Za-z0-9.]+)?$")

        /**
         * Verifies that [apkFile]'s signing certificate SHA-256 digests match the currently installed package.
         * Returns `false` on any mismatch, missing signature, or archive parse failure.
         */
        @Suppress("DEPRECATION")
        fun verifyApkSignatureMatchesInstalled(context: Context, apkFile: File): Boolean {
            if (!apkFile.isFile) return false
            return try {
                val pm = context.packageManager
                val installedInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(
                        context.packageName,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                    )
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                } else {
                    pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                }

                val apkInfo: PackageInfo = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageArchiveInfo(
                        apkFile.absolutePath,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                    )
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                } else {
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
                }) ?: return false

                if (apkInfo.packageName != context.packageName) return false

                val installedDigests = extractCertSha256Digests(installedInfo)
                val apkDigests = extractCertSha256Digests(apkInfo)
                installedDigests.isNotEmpty() && apkDigests.isNotEmpty() && installedDigests == apkDigests
            } catch (_: Throwable) {
                false
            }
        }

        @Suppress("DEPRECATION")
        private fun extractCertSha256Digests(pkgInfo: PackageInfo): Set<String> {
            val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = pkgInfo.signingInfo
                if (signingInfo == null) {
                    null
                } else if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                pkgInfo.signatures
            }
            if (signatures.isNullOrEmpty()) return emptySet()
            val md = MessageDigest.getInstance("SHA-256")
            return signatures.mapTo(LinkedHashSet()) { sig ->
                md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }
        }

        fun isTrustedApkUrl(downloadUrl: String, apiUrl: String = DEFAULT_RELEASE_API_URL): Boolean {
            val parsed = downloadUrl.trim().toHttpUrlOrNull() ?: return false
            val host = parsed.host.lowercase()
            if (parsed.scheme == "https") {
                if (host == "objects.githubusercontent.com" ||
                    host == "release-assets.githubusercontent.com" ||
                    host == "github-releases.githubusercontent.com"
                ) return true
                if (host == "github.com" && parsed.pathSegments.size >= 3 &&
                    parsed.pathSegments[0].equals("usegreymatter", ignoreCase = true) &&
                    parsed.pathSegments[1].equals("glassplayer", ignoreCase = true)
                ) {
                    return true
                }
            }
            // Allow loopback URLs strictly when the release API itself is loopback (local unit tests)
            val apiParsed = apiUrl.trim().toHttpUrlOrNull()
            val isLocalTestApi = apiParsed?.scheme == "http" &&
                (apiParsed.host == "127.0.0.1" || apiParsed.host.equals("localhost", ignoreCase = true))
            return isLocalTestApi && parsed.scheme == "http" &&
                (host == "127.0.0.1" || host == "localhost")
        }

        fun normalizeVersion(raw: String): String {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V").trim()
            if (cleaned.contains('/') || cleaned.contains("..") || !STRICT_VERSION_REGEX.matches(cleaned)) {
                return ""
            }
            return cleaned
        }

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
