package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.ui.collectAfterQuiet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class QuietPeriodTest {

    @Test
    fun onlyTheLastValueOfABurstFires() = runBlocking {
        val fired = mutableListOf<Int>()
        flow {
            emit(1)
            delay(5)
            emit(2)
            delay(5)
            emit(3)
        }.collectAfterQuiet(300) { fired += it }
        assertEquals(listOf(3), fired)
    }

    @Test
    fun valuesSeparatedByAQuietPeriodEachFire() = runBlocking {
        val fired = mutableListOf<Int>()
        flow {
            emit(1)
            delay(400)
            emit(2)
        }.collectAfterQuiet(20) { fired += it }
        assertEquals(listOf(1, 2), fired)
    }
}
