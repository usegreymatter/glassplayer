package com.glassplayer.tv.hub.versions

import android.content.Context
import com.glassplayer.tv.hub.data.ProfileStore
import java.io.File

/**
 * Per-profile persistence for [VersionFilterState], following the WatchProgressStore layout:
 * the default profile lives in [baseDir], every other profile in `baseDir/profiles/<id>/`.
 * The state is one plain string ([VersionFilterState.serialize]); no JSON, no secrets.
 * Never throws: an unreadable or corrupt file means "defaults".
 */
class VersionFilterStore(private val baseDir: File) {
    constructor(context: Context) : this(context.applicationContext.filesDir)

    private fun fileFor(profileId: String, name: String = FILE_NAME): File {
        val clean = profileId.trim().ifEmpty { DEFAULT_PROFILE_ID }.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val dir = if (clean == DEFAULT_PROFILE_ID) baseDir else File(File(baseDir, "profiles"), clean)
        return File(dir, name)
    }

    /** The remembered Simple/Full choice; Simple (the TV default) until the viewer picks Full. Never throws. */
    fun loadMode(profileId: String): VersionsViewMode =
        runCatching {
            val f = fileFor(profileId, MODE_FILE_NAME)
            if (f.isFile) VersionsViewMode.parse(f.readText()) else VersionsViewMode.DEFAULT
        }.getOrDefault(VersionsViewMode.DEFAULT)

    fun saveMode(profileId: String, mode: VersionsViewMode) {
        runCatching {
            val f = fileFor(profileId, MODE_FILE_NAME)
            if (mode == VersionsViewMode.DEFAULT) {
                f.delete()
                return@runCatching
            }
            f.parentFile?.mkdirs()
            f.writeText(mode.name)
        }
    }

    fun load(profileId: String): VersionFilterState =
        runCatching {
            val f = fileFor(profileId)
            if (f.isFile) VersionFilterState.parse(f.readText().trim()) else VersionFilterState.DEFAULT
        }.getOrDefault(VersionFilterState.DEFAULT)

    fun save(profileId: String, state: VersionFilterState) {
        runCatching {
            val f = fileFor(profileId)
            if (state.isDefault) {
                f.delete()
                return@runCatching
            }
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(state.serialize())
            if (!tmp.renameTo(f)) {
                f.writeText(state.serialize())
                tmp.delete()
            }
        }
    }

    companion object {
        const val FILE_NAME = "version_filters.txt"
        const val MODE_FILE_NAME = "version_view_mode.txt"
        private const val DEFAULT_PROFILE_ID = ProfileStore.DEFAULT_PROFILE_ID
    }
}
