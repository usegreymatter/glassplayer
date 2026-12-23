package com.glassplayer.tv.hub.ui

import android.content.Context
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ONBOARDING_PREFS = "glassplayer_onboarding"
private const val KEY_FIRST_RUN_SEEN = "first_run_seen"
private const val LINK_REFRESH_MS = 5_000L

internal fun HubViewModel.createFirstRun(): FirstRunController {
    val prefs = appContext.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
    return FirstRunController(
        seen = prefs.getBoolean(KEY_FIRST_RUN_SEEN, false),
        markSeen = { prefs.edit().putBoolean(KEY_FIRST_RUN_SEEN, true).apply() },
        hasSource = FirstRunFlow.hasSource(keyStore.getCredentials())
    )
}

/**
 * The phone link changes by itself (expiry, or a submit that used it up). Keep every QR on the TV pointing
 * at the live one. Runs inside the LAN server job, so stopping the server cancels it.
 */
internal suspend fun HubViewModel.keepPhoneLinkFresh(server: LanConfigServer) {
    while (server.isRunning) {
        delay(LINK_REFRESH_MS)
        if (!server.isRunning) return
        val url = server.localUrl()
        withContext(Dispatchers.Main) {
            synchronized(lanLock) {
                // A stop and restart during localUrl() leaves this server without the right to publish
                if (lanConfigServer === server) {
                    _settingsState.update { if (it.lanServerUrl == null) it else it.copy(lanServerUrl = url) }
                }
            }
        }
    }
}

/** A start that failed reports it only while its job was not stopped or replaced; checked on Main. */
internal suspend fun HubViewModel.publishLanServerFailure(error: Throwable) = withContext(Dispatchers.Main) {
    synchronized(lanLock) {
        if (isActive) {
            val reason = error.message ?: error.javaClass.simpleName
            _settingsState.update {
                it.copy(
                    lanServerUrl = null,
                    lanServerError = str(R.string.home_error_lan_server, LanConfigServer.DEFAULT_PORT, reason)
                )
            }
        }
    }
}

/** A phone submit landed (save, restore or source build): show it on the TV without any remote press. */
internal fun HubViewModel.onPhoneSetupSaved(updated: HubCredentials) {
    scope.launch {
        syncCloudAccount()
        val hadSource = FirstRunFlow.hasSource(_homeState.value.credentials) ||
            FirstRunFlow.hasSource(_settingsState.value.credentials)
        val url = lanConfigServer?.localUrl() // the submit rotated the link
        _settingsState.update { it.copy(credentials = traktLogin.overlay(updated), lanServerUrl = url ?: it.lanServerUrl) }
        _homeState.update { it.copy(credentials = traktLogin.overlay(updated)) }
        if (firstRun.onPhoneSaved(hadSource, FirstRunFlow.hasSource(updated), currentRoute.value)) {
            navigateTo(HubRoute.Home)
        } else {
            showToast(str(R.string.home_toast_settings_from_phone))
        }
        if (updated.hasRdAuth) refreshRdAccountStatus(forceRefresh = true) else _rdAccountInfo.value = null
        refreshHome()
        checkAddonsHealth()
    }
}
