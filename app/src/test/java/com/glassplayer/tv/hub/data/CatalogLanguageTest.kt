package com.glassplayer.tv.hub.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The no-TMDB catalogue asks for the app UI language and never shows a recognisably foreign title. */
class CatalogLanguageTest {
    private val asked = mutableListOf<String>()

    private fun metas(vararg rows: Triple<String, String, String>) = rows.joinToString(",", "{\"metas\":[", "]}") {
        """{"imdb_id":"${it.first}","type":"movie","name":"${it.second}","country":"${it.third}"}"""
    }

    private fun catalogue(language: String, body: (String) -> String): List<String> {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val q = chain.request().url.queryParameter("language").orEmpty()
            asked += q
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body(q).toResponseBody("application/json".toMediaType())).build()
        }.build()
        return CinemetaFallback("https://catalogue.test", http) { language }.trending("movie").map { it.title }
    }

    @Test
    fun requestCarriesEnOrAr_andUnsupportedUiLanguagesBecomeEnglish() {
        for (tag in listOf("en-US", "ar", "es-ES", "fr")) catalogue(tag) { metas() }
        assertEquals(listOf("en", "ar", "en", "en"), asked)
    }

    @Test
    fun foreignTitlesAreNotShownInAnEnglishUi() {
        val titles = catalogue("en-US") {
            metas(
                Triple("tt1", "Example Film", "United States"),
                Triple("tt2", "El Ejemplo", "Spain"),
                Triple("tt3", "¿Ejemplo?", ""),
                Triple("tt4", "예시", "South Korea"),
                Triple("tt5", "La La Land", "United States"),
                Triple("tt6", "The Platform", "Spain")
            )
        }
        assertEquals(listOf("Example Film", "La La Land", "The Platform"), titles)
    }

    @Test
    fun arabicUiPrefersTheEnglishTitleOverAThirdLanguage() {
        val titles = catalogue("ar") { q ->
            if (q == "ar") metas(Triple("tt1", "مثال", "Egypt"), Triple("tt2", "El Ejemplo", "Spain"))
            else metas(Triple("tt1", "Example", "Egypt"), Triple("tt2", "The Example", "Spain"))
        }
        assertEquals(listOf("مثال", "The Example"), titles)
        assertEquals(listOf("ar", "en"), asked)
    }

    @Test
    fun scriptRules() {
        assertTrue(CatalogLanguage.titleAllowed("Amélie", "France", "en"))
        assertTrue(CatalogLanguage.titleAllowed("مثال", "", "ar"))
        assertFalse(CatalogLanguage.titleAllowed("مثال", "", "en"))
        assertFalse(CatalogLanguage.titleAllowed("Пример", "", "ar"))
    }
}
