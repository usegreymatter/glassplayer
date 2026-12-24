package com.glassplayer.tv

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.glassplayer.tv.hub.data.ProfileChanges
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.ui.HubShape
import com.glassplayer.tv.hub.ui.LocalHubThemeMode
import com.glassplayer.tv.hub.ui.PinEntryModal
import com.glassplayer.tv.hub.ui.hubThemePalette
import com.glassplayer.tv.hub.ui.pinLockoutText

/** What the other app asked for. Built only once the gate has allowed it. */
internal class ExternalLaunch(
    val rawTitles: List<String?>,
    val title: String,
    val startPosMs: Long,
    val subs: List<String>,
    val mimeType: String?
)

internal fun externalLaunch(
    intent: Intent?,
    allowedUri: (String?) -> Boolean,
    clean: (String?) -> String
): ExternalLaunch {
    android.util.Log.i("GlassPlayerIntent", "Extra keys: ${intent?.extras?.keySet().orEmpty()}")

    val rawTitles = listOf(
        intent?.getStringExtra("title"),
        intent?.getStringExtra(Intent.EXTRA_TITLE),
        intent?.getStringExtra("name"),
        intent?.getStringExtra("filename"),
        intent?.getStringExtra("video_title"),
        intent?.getStringExtra("org.videolan.vlc.title")
    )
    val title = rawTitles.map(clean).firstOrNull { it.isNotBlank() }.orEmpty()

    @Suppress("DEPRECATION")
    val startPosMs = (intent?.extras?.get("position") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L

    val subs = mutableListOf<String>()
    intent?.getStringExtra("subtitles_location")?.let { subs.add(it) }
    intent?.getStringArrayExtra("subs")?.let { subs.addAll(it) }
    @Suppress("DEPRECATION")
    intent?.getParcelableArrayExtra("subs")?.forEach { item ->
        if (item is Uri) subs.add(item.toString())
    }
    return ExternalLaunch(rawTitles, title, startPosMs, subs.distinct().filter { allowedUri(it) }, intent?.type)
}

/** Composes [content] only while [gate] allows it, under a key that is new for every request. */
@Composable
internal fun ExternalVideoGateHost(
    gate: ExternalVideoGate,
    onShown: () -> Unit,
    onBack: () -> Unit,
    content: @Composable () -> Unit
) {
    RevalidateViewerOnResume()
    key(gate.token) {
        val state by gate.state.collectAsState()
        val current = state
        if (current != GateState.Checking) LaunchedEffect(Unit) { onShown() }
        when (current) {
            is GateState.Allowed -> content()
            GateState.Checking -> {
                BackHandler(onBack = onBack)
                Box(Modifier.fillMaxSize().background(Color.Black))
            }
            GateState.Refused -> ExternalRefusal(onBack)
            is GateState.AskPin -> ExternalPinPrompt(current, gate::submit, onBack)
        }
    }
}

/** Coming back to the front reads the viewer again, for the gate and for the standalone Kids flag. */
@Suppress("DEPRECATION") // the replacement needs the lifecycle-runtime-compose dependency
@Composable
private fun RevalidateViewerOnResume() {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) ProfileChanges.revalidate()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun ExternalPinPrompt(ask: GateState.AskPin, onSubmit: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val name = if (ask.adultId == ProfileStore.DEFAULT_PROFILE_ID && ask.adultName == ProfileStore.DEFAULT_PROFILE_NAME) {
        stringResource(R.string.profile_default_family)
    } else {
        ask.adultName
    }
    val error = when {
        ask.lockedMs > 0L -> pinLockoutText(context, ask.lockedMs)
        ask.wrong -> stringResource(R.string.profile_pin_incorrect)
        else -> null
    }
    Box(Modifier.fillMaxSize().background(hubThemePalette(LocalHubThemeMode.current).canvas)) {
        PinEntryModal(
            title = stringResource(R.string.profile_pin_enter_title, name),
            subtitle = stringResource(R.string.external_gate_pin_subtitle),
            errorMessage = error,
            onSubmitPin = onSubmit,
            onDismiss = onBack
        )
    }
}

@Composable
private fun ExternalRefusal(onBack: () -> Unit) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val backFocus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { SafeFocus.requestWhenAttached(backFocus) }
    BackHandler(onBack = onBack)
    Column(
        modifier = Modifier.fillMaxSize().background(palette.canvas).padding(40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
    ) {
        Text(
            text = stringResource(R.string.external_gate_refused_title),
            color = palette.textPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.external_gate_refused_body),
            color = palette.textSecondary,
            fontSize = 16.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 640.dp)
        )
        Text(
            text = stringResource(R.string.external_gate_back),
            color = if (focused) palette.canvas else palette.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(HubShape.Sheet)
                .background(if (focused) palette.textPrimary else palette.surface)
                .focusRequester(backFocus)
                .onFocusChanged { focused = it.isFocused }
                .clickable(onClick = onBack)
                .padding(horizontal = 28.dp, vertical = 14.dp)
        )
    }
}
