package com.glassplayer.tv.hub.data

/** A device-setting change was refused at its last step: nothing was saved. */
class DeviceSettingRefusedException : Exception("Device settings are off for this viewer")

/**
 * Orders every device-setting change (sign-in, installer) and phone setup write against every change of the
 * active profile. An attempt takes the epoch when it starts; entering Kids moves it on for good, so work begun
 * by an adult stays dead after Kids, even once an adult is back.
 *
 * Lock order: Trakt session mutex or [SettingsWriteLock], then this gate, then any store or login lock. Never
 * take the session mutex or [SettingsWriteLock] anew, suspend or dispatch to Main while holding it.
 */
internal class DeviceSettingGate {
    val lock = Any()
    private var epoch = 0L

    inline fun <T> locked(block: () -> T): T = synchronized(lock, block)

    fun enteredKids(): Unit = locked { epoch++ }

    /** The epoch of a new attempt, or null when [allowed] refuses it. */
    fun admit(allowed: () -> Boolean): Long? = locked { if (allowed()) epoch else null }

    /** Runs [effect] unless Kids came in since [admittedAt] or [allowed] refuses now. Null means refused. */
    fun <T : Any> commit(admittedAt: Long, allowed: () -> Boolean, effect: () -> T): T? =
        locked { if (epoch == admittedAt && allowed()) effect() else null }

    companion object {
        /** One for the process: every view model and profile store shares it. */
        val PROCESS = DeviceSettingGate()
    }
}
