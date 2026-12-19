package com.glassplayer.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.phone.R
import com.glassplayer.phone.auth.SignInError
import com.glassplayer.phone.auth.SignInState

/** Codes, addresses and property names read left to right in both languages. */
private val Ltr = TextStyle(textDirection = TextDirection.Ltr, fontFamily = FontFamily.Monospace)

@Composable
fun SignInScreen(state: SignInState, onOpenBrowser: (String) -> Unit, onRetry: () -> Unit) {
    CenteredPage {
        Heading(stringResource(R.string.sign_in))
        when (state) {
            is SignInState.AwaitingUser -> {
                Body(stringResource(R.string.sign_in_steps))
                Text(
                    state.userCode,
                    style = Ltr.copy(fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                    textAlign = TextAlign.Center
                )
                Text(state.verificationUrl, style = Ltr.copy(fontSize = 13.sp), textAlign = TextAlign.Center)
                PrimaryButton(stringResource(R.string.open_activate)) { onOpenBrowser(state.verificationUrl) }
                Body(stringResource(R.string.waiting_approval))
            }
            is SignInState.Failed -> {
                Body(stringResource(signInErrorLine(state.error)))
                PrimaryButton(stringResource(R.string.try_again), onRetry)
            }
            // SignedIn shows for a moment before the tabs replace this page.
            SignInState.Requesting, SignInState.SignedIn -> Body(stringResource(R.string.getting_code))
        }
    }
}

@Composable
fun SetupNeededScreen() {
    CenteredPage {
        Heading(stringResource(R.string.setup_needed))
        Body(stringResource(R.string.setup_needed_steps))
        Text(stringResource(R.string.setup_property_names), style = Ltr.copy(fontSize = 13.sp))
    }
}

private fun signInErrorLine(error: SignInError): Int = when (error) {
    SignInError.NO_CONNECTION -> R.string.no_connection_retry
    SignInError.EXPIRED -> R.string.code_expired
    SignInError.DENIED -> R.string.sign_in_denied
    SignInError.NOT_CONFIGURED -> R.string.setup_needed
    SignInError.INVALID_CODE, SignInError.ALREADY_USED, SignInError.SERVER -> R.string.sign_in_failed
}

@Composable
private fun CenteredPage(content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Column(
            Modifier
                .fillMaxSize()
                .background(PhoneTokens.BackgroundBrush)
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
}

@Composable
private fun Body(text: String) {
    Text(text, color = PhoneTokens.TextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
}

@Composable
private fun PrimaryButton(label: String, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(10.dp)) {
        Text(label)
    }
}
