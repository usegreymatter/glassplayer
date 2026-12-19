package com.glassplayer.tv.hub.data

/** PIN grace window persistence: the last unlock (boot count, time, profile id; never the PIN) and the chosen length. */
interface PinGraceStorage {
    fun getPinUnlock(): String? = null
    fun setPinUnlock(value: String?) {}
    fun getPinGraceWindow(): String? = null
    fun setPinGraceWindow(key: String) {}
}
