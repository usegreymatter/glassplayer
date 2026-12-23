package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.PhoneLinkReset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update

/** Settings -> Phone setup -> "Reset phone link": revoke the old link/QR, show the new one. */
internal fun HubViewModel.resetPhoneLinkImpl() {
    val server = lanConfigServer
    val stamp = viewerStamp()
    scope.launch(Dispatchers.IO) {
        val url = PhoneLinkReset.rotate(server, keyStore)
        if (url != null) {
            _settingsState.update { it.copy(lanServerUrl = url, lanServerError = null) }
            withContext(Dispatchers.Main.immediate) { showToastFor(stamp, str(R.string.home_toast_phone_link_reset)) }
        } else {
            startLanConfigServer() // no server yet: the cleared session means the new one starts with a fresh token
        }
    }
}
