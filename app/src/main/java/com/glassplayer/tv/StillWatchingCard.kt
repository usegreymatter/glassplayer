package com.glassplayer.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.ui.HubFocus
import com.glassplayer.tv.hub.ui.HubShape
import com.glassplayer.tv.hub.ui.HubStroke

/** Calm "Still watching?" prompt; [keepFocused] picks which pill the D-pad currently highlights. */
@Composable
fun StillWatchingCard(
    showTitle: String,
    keepFocused: Boolean,
    accent: Color,
    onKeepWatching: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .widthIn(max = 420.dp)
            .clip(HubShape.Sheet)
            .background(Color(0xEB0E1016))
            .border(HubStroke.Hairline, accent.copy(alpha = 0.45f), HubShape.Sheet)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Letter spacing breaks the joining of Arabic letters, so it is Latin-only.
        val spacing = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0.sp else 1.4.sp
        Text(stringResource(R.string.still_watching_eyebrow), color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = spacing)
        Text(
            text = if (showTitle.isBlank()) stringResource(R.string.still_watching_title) else stringResource(R.string.still_watching_show, showTitle),
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(stringResource(R.string.still_watching_keep), keepFocused, onKeepWatching, Modifier.weight(1f))
            Pill(stringResource(R.string.still_watching_stop), !keepFocused, onStop, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Pill(label: String, focused: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier = modifier
            .clip(HubShape.Pill)
            .background(if (focused) Color.White else Color.White.copy(alpha = 0.08f))
            .border(if (focused) HubFocus.OutlineWidth else HubStroke.Hairline, if (focused) Color.White else Color.White.copy(alpha = 0.24f), HubShape.Pill)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (focused) Color.Black else Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
