package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.HubCredentials

/*
 * A tracked cloud order belongs to the profile and primary provider account it was made under. Every
 * producer takes [cloudOwnerToken] before it suspends and asks [ownsCloud] on Main before it acts.
 */

/** The only place cloud tracking is dropped: poller, tracked ids, failure counters, visible state and tokens. */
internal fun HubViewModel.releaseCloudOwner() {
    cloudOwner++
    cloudAccount = null
    cloudOrderPollJob?.cancel()
    cloudOrderPollJob = null
    trackedOrderingIds.clear()
    cloudLookupFailures.clear()
    _cloudState.value = RdCloudUiState()
}

/** Releases the owner when the primary provider, or its account or key, is not the one last seen. */
internal fun HubViewModel.syncCloudAccount() {
    val account = primaryCloudAccount(keyStore.getCredentials())
    val changed = cloudAccount != null && cloudAccount != account
    if (changed) releaseCloudOwner()
    cloudAccount = account
    // Only after the new account is recorded: the refresh takes a token, which must not release again.
    if (changed && _currentRoute.value == HubRoute.Cloud) refreshCloudTorrents()
}

internal fun HubViewModel.cloudOwnerToken(): Long {
    syncCloudAccount()
    return cloudOwner
}

internal fun HubViewModel.ownsCloud(token: Long): Boolean = cloudOwnerToken() == token

/** Same priority as the router. A Real-Debrid OAuth access token rotates, so its client id names the account. */
private fun primaryCloudAccount(c: HubCredentials): String = when {
    c.hasRdAuth -> "rd:" + (c.rdClientId?.takeIf { it.isNotBlank() && !c.rdRefreshToken.isNullOrBlank() } ?: c.rdAccessToken)
    c.hasTorBoxKey -> "torbox:" + c.torBoxApiKey
    c.hasAllDebridKey -> "alldebrid:" + c.allDebridApiKey
    c.hasPremiumizeKey -> "premiumize:" + c.premiumizeApiKey
    else -> ""
}
