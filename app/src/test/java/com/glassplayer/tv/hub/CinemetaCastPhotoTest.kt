package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CinemetaFallback
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CinemetaCastPhotoTest {
    private val fallback = CinemetaFallback()

    @Test
    fun appExtrasCast_carriesPhotoAndCharacter() {
        val obj = JSONObject(
            """{"cast":["Ignored"],"app_extras":{"cast":[
              {"name":"Adam Scott","character":"Mark","photo":"https://image.tmdb.org/t/p/w276_and_h350_face/a.jpg"},
              {"name":"Britt Lower","photo":"http://insecure.example/b.jpg"},
              {"name":"  "}
            ]}}"""
        )
        val cast = fallback.parseCastMembers(obj)
        assertEquals(2, cast.size)
        assertEquals("Adam Scott", cast[0].name)
        assertEquals("Mark", cast[0].character)
        assertEquals("https://image.tmdb.org/t/p/w276_and_h350_face/a.jpg", cast[0].profileUrl())
        assertNull(cast[1].profileUrl())
        assertEquals(setOf(-1, -2), cast.map { it.personId }.toSet())
    }

    @Test
    fun withoutAppExtras_fallsBackToNamesOnly() {
        val cast = fallback.parseCastMembers(JSONObject("""{"cast":["A","B"]}"""))
        assertEquals(listOf("A", "B"), cast.map { it.name })
        assertNull(cast[0].profileUrl())
    }

    @Test
    fun castIsCappedAtTen() {
        val arr = (1..15).joinToString(",") { """{"name":"N$it","photo":"https://x/$it.jpg"}""" }
        val cast = fallback.parseCastMembers(JSONObject("""{"app_extras":{"cast":[$arr]}}"""))
        assertEquals(10, cast.size)
    }
}
