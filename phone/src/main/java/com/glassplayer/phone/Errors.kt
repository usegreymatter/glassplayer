package com.glassplayer.phone

import java.io.IOException

// No causes and fixed messages: nothing here can carry a token, a key or a URL.

/** The request never got an answer. */
class NoConnectionException : IOException("No connection")

/** There is no usable Trakt session; the user has to sign in again. */
class SignedOutException : Exception("Signed out")

/** The build has no keys, so no request was made. */
class NotConfiguredException : Exception("Not configured")

/** A server answered with something unusable. */
class ApiException(val httpCode: Int) : Exception("HTTP $httpCode")
