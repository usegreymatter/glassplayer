package com.glassplayer.tv.hub.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.ui.PinGraceWindow
import com.glassplayer.tv.hub.ui.PinUnlock
import com.glassplayer.tv.hub.ui.ProfilePinPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Multi-profile persistence with atomic JSON writes, Kids Mode flag, and salted SHA-256 4-digit PIN lock.
 * Always guarantees a `"default"` profile exists so existing installs migrate with zero data loss. New
 * installs store it as "Family" and show it in the UI language; a stored name from an older build or
 * one the user typed is shown as it is.
 */
class ProfileStore(
    private val indexFile: File,
    private val credentialStore: CredentialStore,
    /** Times the PIN grace window only. Never the wall clock, which can be set back. */
    private val clock: () -> Long = MonotonicClock::nowMs,
    /** Null = unknown, which never grants a PIN grace window. */
    private val bootCount: () -> Int? = { null },
    private val defaultDisplayName: () -> String = { DEFAULT_PROFILE_NAME }
) {
    constructor(context: Context, credentialStore: CredentialStore) : this(
        File(context.applicationContext.filesDir, INDEX_FILE_NAME),
        credentialStore,
        clock = SystemClock::elapsedRealtime, // counts standby too, which MonotonicClock does not on Android
        bootCount = { readBootCount(context.applicationContext) },
        defaultDisplayName = { context.applicationContext.getString(R.string.profile_default_family) }
    )

    private val profiles = LinkedHashMap<String, UserProfile>()
    private var loaded = false

    @Synchronized
    fun getProfiles(): List<UserProfile> {
        ensureLoaded()
        return profiles.values.map { present(it) }
    }

    @Synchronized
    fun getActiveProfile(): UserProfile {
        ensureLoaded()
        val activeId = credentialStore.getActiveProfileId()
        val found = profiles[activeId] ?: profiles[DEFAULT_PROFILE_ID] ?: ensureDefaultProfileLocked()
        return present(found)
    }

    @Synchronized
    fun setActiveProfile(id: String): UserProfile? {
        ensureLoaded()
        val target = profiles[id.trim()] ?: return null
        // A window ends when its profile is left. Cleared before the switch is saved, so neither another
        // profile nor a Kids one is ever active with a live window.
        if (target.isKids || target.id != credentialStore.getActiveProfileId()) clearPinUnlock()
        credentialStore.setActiveProfileId(target.id)
        return present(target)
    }

    @Synchronized
    fun createProfile(
        name: String,
        avatarColorHex: Long = DEFAULT_AVATAR_COLOR,
        isKids: Boolean = false
    ): UserProfile {
        ensureLoaded()
        val cleanName = name.trim().ifEmpty { "Profile ${profiles.size + 1}" }
        val id = generateUniqueId()
        val created = UserProfile(
            id = id,
            name = cleanName,
            avatarColorHex = avatarColorHex,
            isKids = isKids,
            hasPin = false,
            hasOwnRdKey = false,
            createdAt = System.currentTimeMillis()
        )
        profiles[id] = created
        persistLocked()
        return hydrate(created)
    }

    @Synchronized
    fun updateProfile(
        id: String,
        name: String? = null,
        isKids: Boolean? = null,
        avatarColorHex: Long? = null
    ): UserProfile? {
        ensureLoaded()
        val existing = profiles[id.trim()] ?: return null
        val updated = existing.copy(
            name = name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.name,
            isKids = isKids ?: existing.isKids,
            avatarColorHex = avatarColorHex ?: existing.avatarColorHex
        )
        if (updated.isKids && updated.id == credentialStore.getActiveProfileId()) clearPinUnlock()
        profiles[updated.id] = updated
        persistLocked()
        return present(updated)
    }

    @Synchronized
    fun deleteProfile(id: String): Boolean {
        ensureLoaded()
        val cleanId = id.trim()
        if (cleanId == DEFAULT_PROFILE_ID) return false
        if (profiles.remove(cleanId) == null) return false

        clearPinUnlockFor(cleanId)
        credentialStore.setProfilePinHash(cleanId, null)
        credentialStore.setProfileRdApiKey(cleanId, null)
        if (credentialStore.getActiveProfileId() == cleanId) {
            clearPinUnlock() // the fallback profile must ask for its own PIN
            credentialStore.setActiveProfileId(DEFAULT_PROFILE_ID)
        }
        // Best-effort cleanup of profile-isolated data directory
        runCatching {
            val profileDir = File(File(indexFile.parentFile ?: File("."), "profiles"), cleanId)
            if (profileDir.exists()) profileDir.deleteRecursively()
        }
        persistLocked()
        return true
    }

    @Synchronized
    fun setPin(profileId: String, pin4Digits: String) {
        val cleanId = profileId.trim()
        require(pin4Digits.length == 4 && pin4Digits.all { it.isDigit() }) {
            "PIN must be exactly 4 digits."
        }
        ensureLoaded()
        clearPinUnlockFor(cleanId) // a new PIN is asked for at the next launch
        val saltBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
        val saltHex = toHex(saltBytes)
        val digestHex = sha256Hex("$saltHex:$pin4Digits")
        credentialStore.setProfilePinHash(cleanId, "$saltHex:$digestHex")
        profiles[cleanId]?.let { existing ->
            profiles[cleanId] = existing.copy(hasPin = true)
            persistLocked()
        }
    }

    @Synchronized
    fun clearPin(profileId: String) {
        val cleanId = profileId.trim()
        ensureLoaded()
        clearPinUnlockFor(cleanId)
        credentialStore.setProfilePinHash(cleanId, null)
        profiles[cleanId]?.let { existing ->
            profiles[cleanId] = existing.copy(hasPin = false)
            persistLocked()
        }
    }

    @Synchronized
    fun verifyPin(profileId: String, attempt: String): Boolean {
        val stored = credentialStore.getProfilePinHash(profileId.trim()) ?: return false
        return pinMatches(stored, attempt)
    }

    // --- PIN grace window ---

    internal fun pinGraceWindow(): PinGraceWindow = PinGraceWindow.fromKey(credentialStore.getPinGraceWindow())

    /** The only way to change the window: it needs the PIN whenever one exists. [verify] is the limited check. */
    internal fun changePinGraceWindow(
        window: PinGraceWindow,
        pin: String?,
        verify: (profileId: String, pin: String) -> Boolean
    ): Boolean {
        val holder = ProfilePinPolicy.graceSettingPinHolder(getProfiles(), getActiveProfile().id)
        if (!ProfilePinPolicy.authorize(holder != null, pin) { verify(holder!!.id, it) }) return false
        credentialStore.setPinGraceWindow(window.key)
        // An unlock recorded under a longer window must not come back when one is chosen again.
        if (window == PinGraceWindow.EVERY_TIME) clearPinUnlock()
        return true
    }

    /** Call after a successful PIN entry. Only the active grown-up profile can start a window. */
    @Synchronized
    fun recordPinUnlock(profileId: String) {
        val active = getActiveProfile()
        // "Every time" stores nothing, so choosing a longer window later cannot revive an old entry.
        if (active.isKids || pinGraceWindow() == PinGraceWindow.EVERY_TIME) return clearPinUnlock()
        if (active.id != profileId || !active.hasPin) return
        val boot = bootCount() ?: return
        credentialStore.setPinUnlock("$boot|${clock()}|${active.id}")
    }

    /** True while the active profile may open without its PIN. A window that has ended is erased for good. */
    @Synchronized
    fun isPinGraceActive(): Boolean {
        val raw = credentialStore.getPinUnlock() ?: return false
        val active = getActiveProfile()
        val parts = raw.split('|', limit = 3)
        val boot = parts.getOrNull(0)?.toIntOrNull()
        val atMs = parts.getOrNull(1)?.toLongOrNull()
        val id = parts.getOrNull(2)
        val valid = boot != null && atMs != null && id != null && active.hasPin && !active.isKids &&
            ProfilePinPolicy.isUnlockValid(PinUnlock(id, atMs, boot), active.id, pinGraceWindow(), clock(), bootCount())
        if (!valid) clearPinUnlock()
        return valid
    }

    private fun clearPinUnlock() = credentialStore.setPinUnlock(null)

    private fun clearPinUnlockFor(profileId: String) {
        if (credentialStore.getPinUnlock()?.substringAfterLast('|') == profileId) clearPinUnlock()
    }

    /** For callers only. Persisting uses [hydrate], so a localised name is never written to disk. */
    private fun present(profile: UserProfile): UserProfile {
        val p = hydrate(profile)
        val untouchedDefault = p.id == DEFAULT_PROFILE_ID && p.name == DEFAULT_PROFILE_NAME
        return if (untouchedDefault) p.copy(name = defaultDisplayName()) else p
    }

    private fun hydrate(profile: UserProfile): UserProfile {
        val hasPin = !credentialStore.getProfilePinHash(profile.id).isNullOrBlank()
        val hasOwnRdKey = !credentialStore.getProfileRdApiKey(profile.id).isNullOrBlank()
        return if (profile.hasPin == hasPin && profile.hasOwnRdKey == hasOwnRdKey) {
            profile
        } else {
            profile.copy(hasPin = hasPin, hasOwnRdKey = hasOwnRdKey)
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (indexFile.exists()) {
            val raw = runCatching { indexFile.readText(Charsets.UTF_8) }.getOrNull()
            if (!raw.isNullOrBlank()) {
                val parsed = decodeProfilesJson(raw)
                profiles.clear()
                for (p in parsed) {
                    profiles[p.id] = p
                }
            }
        }
        if (DEFAULT_PROFILE_ID !in profiles) {
            ensureDefaultProfileLocked()
            persistLocked()
        }
    }

    private fun ensureDefaultProfileLocked(): UserProfile {
        val existing = profiles[DEFAULT_PROFILE_ID]
        if (existing != null) return existing
        val defaultProfile = UserProfile(
            id = DEFAULT_PROFILE_ID,
            name = DEFAULT_PROFILE_NAME,
            avatarColorHex = DEFAULT_AVATAR_COLOR,
            isKids = false,
            hasPin = !credentialStore.getProfilePinHash(DEFAULT_PROFILE_ID).isNullOrBlank(),
            hasOwnRdKey = !credentialStore.getProfileRdApiKey(DEFAULT_PROFILE_ID).isNullOrBlank(),
            createdAt = System.currentTimeMillis()
        )
        // Keep "default" first in insertion order
        val copy = LinkedHashMap<String, UserProfile>()
        copy[DEFAULT_PROFILE_ID] = defaultProfile
        copy.putAll(profiles)
        profiles.clear()
        profiles.putAll(copy)
        return defaultProfile
    }

    private fun generateUniqueId(): String {
        while (true) {
            val candidate = "p_${UUID.randomUUID().toString().replace("-", "").take(8)}"
            if (candidate !in profiles) return candidate
        }
    }

    private fun persistLocked() {
        val content = encodeProfilesJson(profiles.values.map { hydrate(it) })
        indexFile.parentFile?.mkdirs()
        val tmp = File(indexFile.parentFile, "${indexFile.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        const val INDEX_FILE_NAME = "profiles_index.json"
        const val DEFAULT_PROFILE_ID = CredentialStore.DEFAULT_PROFILE_ID
        const val DEFAULT_PROFILE_NAME = "Family"
        const val DEFAULT_AVATAR_COLOR = 0xFF4F8EF7L

        private val secureRandom = SecureRandom()

        private fun readBootCount(context: Context): Int? = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
        }.getOrNull()

        /** The one PIN check over a stored `salt:digest` record. Reads and writes nothing. */
        internal fun pinMatches(stored: String, attempt: String): Boolean {
            val sep = stored.indexOf(':')
            if (sep <= 0 || sep >= stored.length - 1) return false
            val saltHex = stored.substring(0, sep)
            val expectedHex = stored.substring(sep + 1)
            val actualHex = sha256Hex("$saltHex:$attempt")
            return MessageDigest.isEqual(
                expectedHex.toByteArray(StandardCharsets.UTF_8),
                actualHex.toByteArray(StandardCharsets.UTF_8)
            )
        }

        private fun sha256Hex(input: String): String {
            val md = MessageDigest.getInstance("SHA-256")
            return toHex(md.digest(input.toByteArray(StandardCharsets.UTF_8)))
        }

        private fun toHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format("%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }

        internal fun encodeProfilesJson(items: List<UserProfile>): String {
            val arr = JSONArray()
            for (p in items) {
                arr.put(
                    JSONObject().apply {
                        put("id", p.id)
                        put("name", p.name)
                        put("avatarColorHex", p.avatarColorHex)
                        put("isKids", p.isKids)
                        put("hasPin", p.hasPin)
                        put("hasOwnRdKey", p.hasOwnRdKey)
                        put("createdAt", p.createdAt)
                    }
                )
            }
            return arr.toString()
        }

        internal fun decodeProfilesJson(raw: String): List<UserProfile> {
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    add(
                        UserProfile(
                            id = id,
                            name = name,
                            avatarColorHex = obj.optLong("avatarColorHex", DEFAULT_AVATAR_COLOR),
                            isKids = obj.optBoolean("isKids", false),
                            hasPin = obj.optBoolean("hasPin", false),
                            hasOwnRdKey = obj.optBoolean("hasOwnRdKey", false),
                            createdAt = obj.optLong("createdAt", 0L)
                        )
                    )
                }
            }
        }
    }
}
