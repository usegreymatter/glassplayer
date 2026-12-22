package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.AutoSourceLinks
import com.glassplayer.tv.hub.data.SourceConfig
import com.glassplayer.tv.hub.data.SourceConfigRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Pushes freshly stored credentials (e.g. auto-built film sources) into view-model state. */
internal fun HubViewModel.publishStoredCredentials() {
    val updated = keyStore.getCredentials()
    _settingsState.update { it.copy(credentials = traktLogin.overlay(updated)) }
    _homeState.update { it.copy(credentials = traktLogin.overlay(updated)) }
    checkAddonsHealth()
}

/** Refresh the signed source config once per launch (off the main thread); keeps auto-built links current. */
internal fun HubViewModel.startSourceConfigSync() {
    scope.launch(Dispatchers.IO) {
        val outcome = runCatching { SourceConfigRuntime.onLaunch(appContext.filesDir, keyStore) }.getOrNull()
        if (outcome != null && AutoSourceLinks.changed(outcome)) publishStoredCredentials()
    }
}

/** Cached, already verified source config for the phone page; never touches the network. */
internal fun HubViewModel.cachedSourceConfig(): SourceConfig? =
    SourceConfigRuntime.manager(appContext.filesDir).cached()

/** After the phone saved a new RD key: refresh the config once and publish any auto-built links. */
internal fun HubViewModel.refreshSourcesAfterRdKeySaved() {
    scope.launch(Dispatchers.IO) {
        val outcome = runCatching { SourceConfigRuntime.onRdKeySaved(appContext.filesDir, keyStore) }.getOrNull()
        if (outcome != null && AutoSourceLinks.changed(outcome)) publishStoredCredentials()
    }
}
