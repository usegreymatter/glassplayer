package com.glassplayer.tv

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.glassplayer.tv.hub.data.LanAction
import com.glassplayer.tv.hub.data.LanRefusal
import com.glassplayer.tv.hub.data.LanViewerGate
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.ProfileChanges
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.ui.HubPlaybackSession
import com.glassplayer.tv.hub.ui.LocalKidsViewer
import com.glassplayer.tv.hub.ui.kidsAllows
import com.glassplayer.tv.hub.ui.kidsFeature
import com.glassplayer.tv.hub.ui.viewerRefusal
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Kids Mode where there is no Hub view model to ask: the standalone external player and its phone server.
 * Also the small viewer rules the player shares with it.
 */

/**
 * The stored Kids flag of the active profile, read without [ProfileStore], which creates and saves a default
 * profile. Null = unknown; callers treat that as Kids. No index file under the default id means no profile
 * was ever stored, so there is no Kids profile.
 */
internal fun storedKidsViewer(index: File, activeId: String): Boolean? {
    if (!index.exists()) return if (activeId == ProfileStore.DEFAULT_PROFILE_ID) false else null
    val profiles = runCatching { ProfileStore.decodeProfilesJson(index.readText(Charsets.UTF_8)) }.getOrNull()
    return profiles?.firstOrNull { it.id == activeId }?.isKids
}

/** Disk and key-store reads: never call on the main thread. */
internal fun storedKidsViewer(context: Context): Boolean? = runCatching {
    val app = context.applicationContext
    storedKidsViewer(File(app.filesDir, ProfileStore.INDEX_FILE_NAME), SecureKeyStore(app).getActiveProfileId())
}.getOrNull()

/**
 * The standalone phone server's viewer check. An adult may do everything, a Kids viewer only what the Hub's
 * [kidsAllows] rule allows, and an unknown viewer nothing. Diagnostics stay hidden from Kids and unknown
 * viewers. There is no Hub to publish to and no viewer generation to go stale.
 */
internal class StandaloneViewerGate(
    private val storedKids: () -> Boolean?,
    private val storedLocked: () -> Boolean?
) : LanViewerGate {
    override fun generation(): Long = 0L

    override fun locked(): Boolean = storedLocked() != false

    override fun act(stamp: Long, action: LanAction, effect: () -> Unit): LanRefusal? {
        val allowed = when (storedKids()) {
            false -> true
            true -> kidsAllows(action.kidsFeature())
            null -> false
        }
        val refusal = viewerRefusal(allowed, current = true, locked = { locked() })
        if (refusal == null) effect()
        return refusal
    }

    override fun commitSetup(effect: () -> Unit): LanRefusal? = act(generation(), LanAction.SETUP, effect)

    override fun setupSaved(stamp: Long, publish: (HubCredentials) -> Unit) = Unit

    override fun diagnosticsHidden(): Boolean = storedKids() != false

    override fun adultViewer(): Boolean = storedKids() == false
}

/**
 * Composes [content] only once the stored flag is read, so no frame of it can show an adult view to Kids. The flag
 * is read again after every profile change and resume; [content] stays composed meanwhile.
 */
@Composable
internal fun StandaloneViewer(launchKey: Any, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val revision by ProfileChanges.revision.collectAsState()
    var kids by remember(launchKey) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(launchKey, revision) { kids = withContext(Dispatchers.IO) { storedKidsViewer(context) != false } }
    val read = kids
    if (read != null) CompositionLocalProvider(LocalKidsViewer provides read, content = content)
}

/** A player toast was worded for one viewer: a change of viewer, in either direction, drops it. */
@Composable
internal fun rememberViewerToast(kids: Boolean): MutableState<String?> {
    val toast = remember { mutableStateOf<String?>(null) }
    remember(kids) {
        toast.value = null // in composition, so the old text is never drawn for the new viewer
        kids
    }
    return toast
}

/** Title for a request that leaves the screen: the catalogue's, else the request's own name (adults only). */
internal fun outgoingSessionTitle(session: HubPlaybackSession, kids: Boolean, neutral: String): String =
    session.meta?.title?.takeIf { it.isNotBlank() } ?: kidsText(kids, session.request.title, neutral)
