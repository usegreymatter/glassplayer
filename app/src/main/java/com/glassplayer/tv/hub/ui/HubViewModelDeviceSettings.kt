package com.glassplayer.tv.hub.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.DeviceSettingGate
import com.glassplayer.tv.hub.data.DeviceSettingRefusedException
import com.glassplayer.tv.hub.data.ProfileStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/*
 * Device settings (app update and install, Real-Debrid and Trakt connections) are off for Kids. Every operation is
 * admitted first; what it saves or launches later goes through the same attempt.
 */

/** All attempts share one APK file, so a later one waits until a cancelled one has let go of it. */
private val updateFileLock = Mutex()

/** One admitted device-setting change. */
internal class DeviceAttempt(private val epoch: Long, private val profiles: ProfileStore) {
    /** Runs [effect] only while no Kids viewer has come in since admission. Null means refused. */
    fun <T : Any> commit(effect: () -> T): T? =
        DeviceSettingGate.PROCESS.commit(epoch, profiles::isStoredActiveAdult, effect)
}

/** Null when this viewer, or the stored one, may not change device settings. Main only. */
internal fun HubViewModel.admitDeviceSetting(): DeviceAttempt? {
    if (!viewerAllows(KidsFeature.DEVICE_SETTINGS)) return null
    val epoch = DeviceSettingGate.PROCESS.admit(profileStore::isStoredActiveAdult) ?: return null
    return DeviceAttempt(epoch, profileStore)
}

/** For the viewer boundary into Kids: pending sign-ins and downloads end, and nothing of them stays on screen. */
internal fun HubViewModel.stopDeviceSettingWork() {
    rdPollJob?.cancel()
    traktPollJob?.cancel()
    updateDownloadJob?.cancel()
    _settingsState.update {
        it.copy(isPollingRd = false, rdDeviceCode = null, isPollingTrakt = false, traktDeviceCode = null)
    }
    _updateDownloadProgress.value = null
}

fun HubViewModel.downloadAndInstallUpdate(context: Context) {
    val attempt = admitDeviceSetting() ?: return
    val info = _availableUpdate.value ?: return
    if (updateDownloadJob?.isActive == true) return
    val stamp = viewerStamp() // only the viewer who tapped Install sees progress, messages and the installer
    updateDownloadJob = scope.launch {
        _updateDownloadProgress.value = 0
        updateFileLock.withLock {
            val destFile = File(File(appContext.cacheDir, "updates"), "glassplayer-${info.versionName}.apk")
            val result = updateChecker.downloadApk(info.apkDownloadUrl, destFile) { progress ->
                _updateDownloadProgress.value = (progress * 100f).toInt().coerceIn(0, 100)
                if (!stamp.isCurrent()) _updateDownloadProgress.value = null // asked after the write: no late bar
            }
            _updateDownloadProgress.value = null
            result.onSuccess { apkFile ->
                val signatureOk = withContext(Dispatchers.IO) {
                    updateChecker.verifyApkSignatureMatchesInstalled(appContext, apkFile)
                }
                if (!signatureOk) {
                    withContext(Dispatchers.IO) { runCatching { apkFile.delete() } }
                    showToastFor(stamp, str(R.string.home_toast_update_signature), 5_000L)
                    return@onSuccess
                }
                if (!stamp.isCurrent()) return@onSuccess // the downloaded file waits; no installer for someone else
                runCatching {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        apkFile
                    )
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    attempt.commit { context.startActivity(installIntent) }
                }.onFailure { err ->
                    showToastFor(stamp, str(R.string.home_toast_installer_error, errorText(err, R.string.home_allow_unknown_apps)), 5_000L)
                }
            }.onFailure { err ->
                showToastFor(stamp, errorText(err, R.string.home_toast_update_download_failed))
            }
        }
    }
}

internal fun HubViewModel.startRdDeviceAuthImpl() {
    val attempt = admitDeviceSetting() ?: return
    rdPollJob?.cancel()
    val stamp = viewerStamp()
    // The sign-in itself is device work and finishes; what it says is only for the viewer who started it.
    fun message(res: Int): String? = if (stamp.isCurrent()) str(res) else null
    rdPollJob = scope.launch {
        _settingsState.update { it.copy(isPollingRd = true, rdStatusMessage = str(R.string.home_rd_requesting_code)) }
        try {
            val code = realDebridClient.requestDeviceCode()
            if (!stamp.isCurrent()) { // nobody saw this code, so nobody can enter it
                _settingsState.update { it.copy(isPollingRd = false, rdStatusMessage = null) }
                return@launch
            }
            _settingsState.update {
                it.copy(
                    rdDeviceCode = code,
                    rdStatusMessage = str(R.string.home_auth_scan_qr, code.verificationUrl, code.userCode)
                )
            }
            val deadline = System.currentTimeMillis() + (code.expiresInSec * 1000L)
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(code.intervalSec * 1000L)
                val credsPair = runCatching { realDebridClient.pollCredentials(code.deviceCode) }.getOrNull()
                if (credsPair != null) {
                    realDebridClient.exchangeToken(credsPair.first, credsPair.second, code.deviceCode) { save ->
                        attempt.commit(save) != null
                    }
                    refreshCredentials()
                    _settingsState.update {
                        it.copy(
                            rdDeviceCode = null,
                            isPollingRd = false,
                            rdStatusMessage = message(R.string.home_rd_connected)
                        )
                    }
                    showToastFor(stamp, str(R.string.home_rd_connected))
                    return@launch
                }
            }
            _settingsState.update {
                it.copy(isPollingRd = false, rdStatusMessage = message(R.string.home_rd_code_expired))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: DeviceSettingRefusedException) {
            _settingsState.update { it.copy(rdDeviceCode = null, isPollingRd = false, rdStatusMessage = null) }
        } catch (e: Exception) {
            _settingsState.update {
                it.copy(isPollingRd = false, rdStatusMessage = errorText(e, R.string.home_rd_auth_failed).takeIf { stamp.isCurrent() })
            }
        }
    }
}

internal fun HubViewModel.disconnectRdImpl() {
    admitDeviceSetting() ?: return
    rdPollJob?.cancel()
    cloudOrderPollJob?.cancel()
    cloudOwner = Any()
    _detailState.update { it.copy(isOrderingStream = false) }
    multiDebridRouter.clearAllCaches()
    if (activeDebridProvider !== multiDebridRouter) {
        activeDebridProvider.clearAllCaches()
    }
    keyStore.clearRdAuth()
    refreshCredentials()
    _cloudState.value = RdCloudUiState()
    _settingsState.update {
        it.copy(rdDeviceCode = null, isPollingRd = false, rdStatusMessage = str(R.string.home_disconnected))
    }
}
