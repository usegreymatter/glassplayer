package com.glassplayer.phone.auth

enum class SignInError { NOT_CONFIGURED, NO_CONNECTION, INVALID_CODE, ALREADY_USED, EXPIRED, DENIED, SERVER }

sealed interface SignInState {
    data object Requesting : SignInState
    data class AwaitingUser(val userCode: String, val verificationUrl: String) : SignInState
    data object SignedIn : SignInState
    data class Failed(val error: SignInError) : SignInState
}
