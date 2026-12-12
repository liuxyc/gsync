package io.github.krax1337.gsync

import io.github.krax1337.gsync.protocol.Trigger
import io.github.krax1337.gsync.diagnostics.SyncTrace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.IOException
import java.time.Instant

class SyncTraceTest {
    @Test
    fun `a timeout keeps the final writes and their order using elapsed time`() {
        var now = 100L
        val trace = SyncTrace(Instant.EPOCH) { now }
        trace.trigger = Trigger.AUTO_SYNC
        repeat(32) { trace.event("earlier operation $it") }
        trace.event("write callback char=002d status=0")
        now += 670
        trace.event("submit char=002d opcode=09 bytes=11")
        trace.event("submit result=0 busy_wait_ms=0")
        now += 5000
        trace.event("write callback timeout")

        val lines = trace.failure(IOException()).lines()
        assertEquals("Last failed sync: 1970-01-01T00:00:00Z trigger=AUTO_SYNC", lines.first())
        assertEquals(17, lines.size)
        assertFalse(lines.contains("+0ms earlier operation 0"))
        assertEquals(
            listOf(
                "+0ms write callback char=002d status=0",
                "+670ms submit char=002d opcode=09 bytes=11",
                "+670ms submit result=0 busy_wait_ms=0",
                "+5670ms write callback timeout",
                "+5670ms failed IOException",
            ),
            lines.takeLast(5),
        )
    }
}
