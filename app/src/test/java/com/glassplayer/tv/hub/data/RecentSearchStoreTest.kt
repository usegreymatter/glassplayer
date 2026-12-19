package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentSearchStoreTest {

    private val saved = HashMap<String, String>()
    private fun store() = RecentSearchStore(
        read = { saved[it] },
        write = { key, value -> if (value == null) saved.remove(key) else saved[key] = value }
    )

    @Test
    fun newestFirstAndCaseInsensitiveDedupe() {
        val store = store()
        listOf("Dune", "Alien", "  dune ", "").forEach { store.add("main", it) }
        assertEquals(listOf("dune", "Alien"), store.list("main"))
    }

    @Test
    fun keepsTheLastTwenty() {
        val store = store()
        (1..25).forEach { store.add("main", "q$it") }
        assertEquals((25 downTo 6).map { "q$it" }, store.list("main"))
    }

    @Test
    fun kidsNeverSeesMain() {
        val store = store()
        store.show("main")
        store.add("main", "Alien")
        store.show("kids")
        assertTrue(store.recents.value.isEmpty())
        assertTrue(store.list("kids").isEmpty())
        store.add("kids", "Bluey")
        assertEquals(listOf("Bluey"), store.recents.value)
        assertEquals(listOf("Alien"), store.list("main"))
    }

    @Test
    fun aLateAddForAnotherProfileDoesNotChangeWhatIsShown() {
        val store = store()
        store.show("kids")
        store.add("main", "Alien")
        assertTrue(store.recents.value.isEmpty())
    }

    @Test
    fun clearRemovesOnlyThatProfileAndSurvivesRestart() {
        val store = store()
        store.add("main", "Alien")
        store.add("kids", "Bluey")
        store.show("kids")
        store.clear("kids")
        assertTrue(store.recents.value.isEmpty())
        assertEquals(listOf("Alien"), store().list("main"))
    }

    @Test
    fun unreadableStorageIsAnEmptyList() {
        saved["recent_main"] = "not json"
        assertTrue(store().list("main").isEmpty())
    }
}
