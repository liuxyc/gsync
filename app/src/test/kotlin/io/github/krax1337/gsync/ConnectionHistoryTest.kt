package io.github.krax1337.gsync

import io.github.krax1337.gsync.diagnostics.frameSummary
import io.github.krax1337.gsync.protocol.hexToFrame
import io.github.krax1337.gsync.diagnostics.ConnectionHistory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConnectionHistoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `unfinished automatic connection survives reopening and manual connections are separate`() = runTest {
        val dir = temp.newFolder()
        var now = 100L
        val journal = ConnectionHistory(dir) { now }
        journal.listener("scan start")
        val first = journal.begin("first watch")
        first("trigger=AUTO_SYNC")
        now += 5000
        first("0x09 pending")
        val second = journal.begin("second watch")
        second("trigger=CONNECT")
        first("disconnected")
        val report = journal.snapshot()
        assertTrue(report.contains("+0ms trigger=AUTO_SYNC\n+5000ms 0x09 pending\n+5000ms disconnected"))
        assertTrue(report.contains("scan start") && report.contains("trigger=CONNECT"))
        assertEquals(report, ConnectionHistory(dir) { now }.snapshot())
        repeat(10) { journal.begin("more watches $it") }
        first("late callback on a pruned session")
        val retained = journal.snapshot()
        assertEquals(8, retained.lines().count { it == "Connection history" })
        assertTrue("late callback" !in retained && "more watches 9" in retained)
    }

    @Test
    fun `the report keeps timing frames without dumping identity or activity payloads`() {
        val frame = "09EA070C0C0A0310060001".hexToFrame()
        assertEquals("opcode=09 bytes=11 frame=09EA070C0C0A0310060001", frameSummary(frame))
        assertEquals("bytes=11", frameSummary(frame, feature = false))
        assertEquals("opcode=10 bytes=9 reason=4", frameSummary("100102030405060704".hexToFrame()))
        assertEquals("opcode=22 bytes=3", frameSummary("22AABB".hexToFrame()))
    }

    @Test
    fun `a long connection keeps its header and the most recent events`() = runTest {
        val journal = ConnectionHistory(temp.newFolder()) { 42L }
        val record = journal.begin("long session")
        repeat(100) { record("x".repeat(420)) }
        record("time outcome=unconfirmed")
        val report = journal.snapshot()
        assertTrue("long session" in report && "[older events omitted]" in report && "time outcome=unconfirmed" in report)
        assertTrue(report.length < 26 * 1024)
    }
}
