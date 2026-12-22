package io.github.krax1337.gsync

import io.github.krax1337.gsync.protocol.ClockBlocks
import io.github.krax1337.gsync.protocol.WatchCities
import io.github.krax1337.gsync.protocol.hexToFrame
import io.github.krax1337.gsync.ui.HomeCityMatch
import io.github.krax1337.gsync.ui.compareHomeCity
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeCityMatchTest {
    private val winter = Instant.parse("2026-12-15T10:34:34Z")
    private val shanghai = ZoneId.of("Asia/Shanghai")

    app/src/test/kotlin/io/github/krax1337/gsyncest
    fun `Shanghai from the home slot matches without changing the watch picker`() {
        val block = "0614001F005348414E4748414900000000000000000000".hexToFrame().copyOf(ClockBlocks.CITY_SIZE)
        val home = ClockBlocks.cityNames(block)[0]
        assertEquals("SHANGHAI", home)
        assertEquals(HomeCityMatch.MATCH, compareHomeCity(home, shanghai, winter))
        assertEquals(listOf("SIN", "HKG", "BJS", "TPE"), WatchCities.matching(shanghai, winter).map { it.code })
    }

    app/src/test/kotlin/io/github/krax1337/gsyncest
    fun `geographic names tolerate spaces and case and retain their offset when travelling`() {
        assertEquals(HomeCityMatch.MATCH, compareHomeCity(" Ho Chi Minh ", ZoneId.of("Asia/Ho_Chi_Minh"), winter))
        assertEquals(HomeCityMatch.MATCH, compareHomeCity("Shanghai", ZoneId.of("Asia/Singapore"), winter))
        assertEquals(HomeCityMatch.MISMATCH, compareHomeCity("Shanghai", ZoneId.of("Asia/Tokyo"), winter))
    }

    app/src/test/kotlin/io/github/krax1337/gsyncest
    fun `built-in cities still compare by standard time including during summer`() {
        val summer = Instant.parse("2026-07-01T12:00:00Z")
        val berlin = ZoneId.of("Europe/Berlin")
        assertEquals(HomeCityMatch.MATCH, compareHomeCity("BEIJING", shanghai, winter))
        assertEquals(HomeCityMatch.MATCH, compareHomeCity("PARIS", berlin, summer))
        assertEquals(HomeCityMatch.MISMATCH, compareHomeCity("ATHENS", berlin, summer))
        assertEquals(HomeCityMatch.MISMATCH, compareHomeCity("TOKYO", shanghai, winter))
    }

    app/src/test/kotlin/io/github/krax1337/gsyncest
    fun `a custom or missing name does not imply a mismatch`() {
        for (home in listOf(null, "", "  ", "CUSTOM", "HAI", "SHANGHAI WEST")) {
            assertEquals(HomeCityMatch.UNKNOWN, compareHomeCity(home, shanghai, winter))
        }
    }
}
