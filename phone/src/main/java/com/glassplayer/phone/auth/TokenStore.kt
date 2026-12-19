package com.glassplayer.phone.auth

class Tokens(val accessToken: String, val refreshToken: String, val expiresAtMs: Long) {
    override fun toString() = "Tokens(redacted)"
}

interface TokenStore {
    fun load(): Tokens?

    /** Replaces the whole pair in one write, durable when it returns. */
    fun save(tokens: Tokens)

    fun clear()
}
