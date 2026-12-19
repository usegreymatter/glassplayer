package com.glassplayer.phone.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.glassplayer.phone.auth.AuthRepository
import com.glassplayer.phone.auth.SignInState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Sign-in and sign-out. Polling lives here, so it carries on while the user is in the browser. */
class SignInViewModel(private val auth: AuthRepository) : ViewModel() {
    private val _state = MutableStateFlow<SignInState>(SignInState.Requesting)
    val state: StateFlow<SignInState> = _state.asStateFlow()
    private var job: Job? = null

    /** Goes up with every sign-in, so one account's screens are never reused for the next. */
    var session = 0
        private set

    /** Call when the sign-in page appears. A failed attempt stays on screen until [retry]. */
    fun start() {
        if (job == null || _state.value == SignInState.SignedIn) retry()
    }

    fun retry() {
        job?.cancel()
        session++
        _state.value = SignInState.Requesting
        job = viewModelScope.launch { auth.signIn().collect { _state.value = it } }
    }

    fun signOut() {
        viewModelScope.launch { auth.signOut() }
    }
}
