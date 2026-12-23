package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LruMapTest {
    @Test fun theLeastRecentlyUsedEntryIsDroppedAndReported() {
        val dropped = mutableListOf<Int>()
        val map = lruMap<String, Int>(2) { dropped.add(it) }
        map["a"] = 1
        map["b"] = 2
        map["a"]
        map["c"] = 3
        assertEquals(setOf("a", "c"), map.keys.toSet())
        assertEquals(listOf(2), dropped)
    }
}
