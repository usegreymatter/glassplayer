package com.glassplayer.tv.hub.voice

import com.glassplayer.tv.hub.ui.resolveVoiceSearchRoute
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiVoiceIntentAndRoutingTest {

    private val client = OpenAiVoiceClient(apiKeyProvider = { "sk-test-key" })

    @Test
    fun intentSystemPrompt_includesCurrentYearAndActorTimeframeRules() {
        val prompt = client.buildIntentSystemPrompt(
            activeMovieContext = null,
            candidates = emptyList(),
            currentYear = 2026
        )

        assertTrue(prompt.contains("Current year: 2026"))
        assertTrue(prompt.contains("minYear=2022"))
        assertTrue(prompt.contains("NEVER use play_title for plural browsing"))
        assertTrue(prompt.contains("Show me all the movies by Daniel Radcliffe"))
        assertTrue(prompt.contains("Show me other movies by Brad Pitt"))
        assertTrue(prompt.contains("Show me Daniel Radcliffe movies in the last 4 years"))
    }

    @Test
    fun intentResponseFormat_satisfiesStrictJsonSchemaContract() {
        val format = client.buildIntentResponseFormat()
        assertEquals("json_schema", format.getString("type"))

        val jsonSchema = format.getJSONObject("json_schema")
        assertTrue(jsonSchema.getBoolean("strict"))

        val rootSchema = jsonSchema.getJSONObject("schema")
        assertFalse(rootSchema.getBoolean("additionalProperties"))

        val props = rootSchema.getJSONObject("properties")
        val required = rootSchema.getJSONArray("required")
        val requiredSet = (0 until required.length()).map { required.getString(it) }.toSet()
        val propKeys = props.keys().asSequence().toSet()

        assertEquals("Every root schema property must be in required for strict mode", propKeys, requiredSet)

        val curatedItemSchema = props.getJSONObject("curated_titles").getJSONObject("items")
        assertFalse(curatedItemSchema.getBoolean("additionalProperties"))
        val itemProps = curatedItemSchema.getJSONObject("properties").keys().asSequence().toSet()
        val itemReqArr = curatedItemSchema.getJSONArray("required")
        val itemReq = (0 until itemReqArr.length()).map { itemReqArr.getString(it) }.toSet()
        assertEquals("Every curated_titles item property must be in required", itemProps, itemReq)
    }

    @Test
    fun decodeVoiceIntent_curatedList_enforcesTimeframeAndMediaType() {
        val json = JSONObject()
            .put("intentType", "curated_list")
            .put("query", "Daniel Radcliffe")
            .put("mediaType", "movie")
            .put("heading", "Daniel Radcliffe · Movies · Last 4 Years")
            .put("minYear", 2022)
            .put("maxYear", 2026)
            .put("only_in_cloud", false)
            .put(
                "curated_titles",
                JSONArray()
                    .put(JSONObject().put("title", "Harry Potter and the Sorcerer's Stone").put("year", 2001).put("media_type", "movie"))
                    .put(JSONObject().put("title", "Weird: The Al Yankovic Story").put("year", 2022).put("media_type", "movie"))
                    .put(JSONObject().put("title", "The Lost City").put("year", 2022).put("media_type", "movie"))
                    .put(JSONObject().put("title", "Miracle Workers").put("year", 2023).put("media_type", "tv"))
            )

        val decoded = client.decodeVoiceIntent(json) as VoiceIntent.CuratedList
        assertEquals("Daniel Radcliffe · Movies · Last 4 Years", decoded.heading)
        assertEquals(
            listOf("Weird: The Al Yankovic Story", "The Lost City"),
            decoded.titles.map { it.title }
        )
    }

    @Test
    fun decodeVoiceIntent_curatedList_fallsBackGracefullyWhenAllYearsOutsideRange() {
        val json = JSONObject()
            .put("intentType", "curated_list")
            .put("query", "Daniel Radcliffe")
            .put("mediaType", "movie")
            .put("heading", "Daniel Radcliffe · Movies")
            .put("minYear", 2025)
            .put("maxYear", 2026)
            .put("only_in_cloud", false)
            .put(
                "curated_titles",
                JSONArray()
                    .put(JSONObject().put("title", "Weird: The Al Yankovic Story").put("year", 2022).put("media_type", "movie"))
            )

        val decoded = client.decodeVoiceIntent(json) as VoiceIntent.CuratedList
        assertEquals(1, decoded.titles.size)
        assertEquals("Weird: The Al Yankovic Story", decoded.titles.first().title)
    }

    @Test
    fun decodeVoiceIntent_discoverProvider_supportsConstraintOnlySmartQuery() {
        val json = JSONObject()
            .put("intentType", "discover_provider")
            .put("query", JSONObject.NULL)
            .put("mediaType", "movie")
            .put("providerHint", JSONObject.NULL)
            .put("genre", "Science Fiction")
            .put("minYear", 2022)
            .put("maxYear", 2026)
            .put("maxRuntimeMin", 110)
            .put("originalLanguage", "ko")

        val decoded = client.decodeVoiceIntent(json) as VoiceIntent.DiscoverProvider
        assertEquals("All", decoded.providerName)
        assertEquals("Science Fiction", decoded.genre)
        assertEquals(2022, decoded.minYear)
        assertEquals(2026, decoded.maxYear)
        assertEquals(110, decoded.maxRuntimeMin)
        assertEquals("ko", decoded.originalLanguage)
        assertEquals(MediaKind.MOVIE, decoded.mediaType)
    }

    @Test
    fun resolveVoiceSearchRoute_routesActorAndTimeframeQueriesCleanly() {
        val allRadcliffe = resolveVoiceSearchRoute(
            transcript = "Show me all the movies by Daniel Radcliffe",
            isOnSearchScreen = false,
            isInPlayer = false,
            hasOpenAiKey = true
        )
        assertNotNull(allRadcliffe)
        assertEquals("Show me all the movies by Daniel Radcliffe", allRadcliffe!!.first)
        assertEquals("Daniel Radcliffe", allRadcliffe.second)

        val otherPitt = resolveVoiceSearchRoute(
            transcript = "Show me other movies by Brad Pitt",
            isOnSearchScreen = true,
            isInPlayer = false,
            hasOpenAiKey = true
        )
        assertNotNull(otherPitt)
        assertEquals("Show me other movies by Brad Pitt", otherPitt!!.first)
        assertEquals("Brad Pitt", otherPitt.second)

        val recentRadcliffe = resolveVoiceSearchRoute(
            transcript = "Show me Daniel Radcliffe movies in the last 4 years",
            isOnSearchScreen = true,
            isInPlayer = false,
            hasOpenAiKey = true
        )
        assertNotNull(recentRadcliffe)
        assertEquals("Show me Daniel Radcliffe movies in the last 4 years", recentRadcliffe!!.first)
        assertEquals("Daniel Radcliffe · Last 4 Years", recentRadcliffe.second)
    }

    @Test
    fun resolveVoiceSearchRoute_preservesSmartQueriesAndRespectsPlayerRoute() {
        val smartOnSearch = resolveVoiceSearchRoute(
            transcript = "Show me sci-fi movies on Netflix",
            isOnSearchScreen = true,
            isInPlayer = false,
            hasOpenAiKey = true
        )
        assertNotNull(smartOnSearch)
        assertEquals("Show me sci-fi movies on Netflix", smartOnSearch!!.first)

        val literalOnSearch = resolveVoiceSearchRoute(
            transcript = "Search for Interstellar",
            isOnSearchScreen = true,
            isInPlayer = false,
            hasOpenAiKey = true
        )
        assertNotNull(literalOnSearch)
        assertEquals("Interstellar", literalOnSearch!!.first)

        val smartOnHome = resolveVoiceSearchRoute(
            transcript = "Show me movies similar to Interstellar",
            isOnSearchScreen = false,
            isInPlayer = false,
            hasOpenAiKey = true
        )
        assertNull(smartOnHome)

        val personInPlayer = resolveVoiceSearchRoute(
            transcript = "Show me all the movies by Daniel Radcliffe",
            isOnSearchScreen = false,
            isInPlayer = true,
            hasOpenAiKey = true
        )
        assertNull(personInPlayer)
    }
}
