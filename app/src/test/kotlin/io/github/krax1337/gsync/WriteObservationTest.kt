package io.github.krax1337.gsync

import io.github.krax1337.gsync.ble.LinkLostException
import io.github.krax1337.gsync.ble.observeTimeWrite
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WriteObservationTest {
    @Test
    fun `callback after both early checkpoints completes the same write`() = runTest {
        val events = mutableListOf<String>()
        var receives = 0
        val status = observeTimeWrite(events::add) {
            receives++
            delay(11_400)
            0
        }
        assertEquals(0, status)
        assertEquals(1, receives)
        assertEquals(listOf("time write pending at 5s", "time write pending at 10s"), events)
    }

    @Test
    fun `a silent link times out and a disconnect propagates immediately`() = runTest {
        val events = mutableListOf<String>()
        assertNull(observeTimeWrite(events::add) { delay(40_000); 0 })
        assertEquals(3, events.size)
        events.clear()
        val failure = runCatching { observeTimeWrite(events::add) { delay(200); throw LinkLostException("disconnected") } }
        assertEquals("disconnected", failure.exceptionOrNull()?.message)
        assertEquals(emptyList<String>(), events)
    }
}
