package com.glassplayer.tv.hub.data

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Root cause: the default profile's name was the English literal "Main", written to disk and shown as is,
 * so it could not follow the UI language.
 */
class DefaultProfileNameTest {

    private class Store : CredentialStore {
        override fun getCredentials() = HubCredentials()
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
    }

    private val index = File(Files.createTempDirectory("gp_default_name").toFile(), ProfileStore.INDEX_FILE_NAME)

    @Test
    fun newInstall_showsTheLocalisedName_butStoresTheNeutralOne() {
        val store = ProfileStore(index, Store()) { "العائلة" }
        assertEquals("العائلة", store.getProfiles().single().name)
        assertEquals("العائلة", store.getActiveProfile().name)
        store.updateProfile(ProfileStore.DEFAULT_PROFILE_ID, isKids = false)
        assertTrue(index.readText().contains("\"Family\""))
        assertFalse(index.readText().contains("العائلة"))
        assertEquals("Family", ProfileStore(index, Store()).getProfiles().single().name)
    }

    @Test
    fun existingAndRenamedDefaultProfiles_keepTheirName() {
        for (kept in listOf("Main", "Yara")) {
            index.writeText("""[{"id":"default","name":"$kept"}]""")
            assertEquals(kept, ProfileStore(index, Store()) { "العائلة" }.getProfiles().single().name)
        }
    }
}
