package com.glassplayer.tv.hub.data

/** A profile's PIN record. "Nothing stored" and "stored but unreadable" are never the same answer. */
sealed interface StoredPin {
    data object Absent : StoredPin
    /** A PIN is required, and no entry can succeed against it. */
    data object Unreadable : StoredPin
    class Readable(val record: String) : StoredPin {
        override fun toString(): String = "Readable" // never the PIN record
    }
}

/** The PIN part of [CredentialStore]. */
interface ProfilePinRecords {
    fun getProfilePinHash(profileId: String): String? = null
    fun setProfilePinHash(profileId: String, hash: String?) {}

    /** What every PIN decision reads. A store whose reads can fail must override this. */
    fun readProfilePin(profileId: String): StoredPin =
        getProfilePinHash(profileId)?.takeIf { it.isNotBlank() }?.let { StoredPin.Readable(it) } ?: StoredPin.Absent
}

private val PIN_RECORD = Regex("[0-9a-f]{32}:[0-9a-f]{64}")

/** The one strict reading, shared by the Hub's store and the external-video gate. [open] null = cannot be read. */
internal fun readStoredPin(stored: Boolean, open: () -> String?): StoredPin {
    if (!stored) return StoredPin.Absent
    val record = runCatching(open).getOrNull()?.takeIf { PIN_RECORD.matches(it) }
    return if (record != null) StoredPin.Readable(record) else StoredPin.Unreadable
}
