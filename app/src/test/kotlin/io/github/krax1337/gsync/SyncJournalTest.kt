package io.github.krax1337.gsync

import io.github.krax1337.gsync.watch.SyncJournal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncJournalTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `unfinished automatic connection survives reopening and manual connections are separate`() = runTest {
        val dir = temp.newFolder()
        var now = 100L
        val journal = SyncJournal(dir) { now }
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
        assertEquals(report, SyncJournal(dir) { now }.snapshot())
        repeat(10) { journal.begin("more watches $it") }
        assertEquals(8, journal.snapshot().lines().count { it == "Connection history" })
    }
}
