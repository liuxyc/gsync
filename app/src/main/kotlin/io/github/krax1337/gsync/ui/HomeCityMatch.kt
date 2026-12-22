package io.github.krax1337.gsync.ui

import io.github.krax1337.gsync.protocol.WatchCities
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal enum class HomeCityMatch { MATCH, MISMATCH, UNKNOWN }

/**
 * A phone can set a city outside the watch's built-in picker. Compare standard offsets, as
 * the picker does, and leave an unfamiliar or ambiguous name unresolved.
 */
internal fun compareHomeCity(home: String?, zone: ZoneId, at: Instant): HomeCityMatch {
    if (home.isNullOrBlank()) return HomeCityMatch.UNKNOWN
    val name = home.trim().replace('_', ' ').uppercase(Locale.ROOT)
    if (isGeographic(zone.id) && cityName(zone.id) == name) return HomeCityMatch.MATCH

    val builtIn = WatchCities.ALL.firstOrNull { it.name == name }
    val minutes = builtIn?.offsetMinutes ?: zonesByCity[name]
        ?.map { ZoneId.of(it).rules.getStandardOffset(at).totalSeconds / 60 }
        ?.distinct()?.singleOrNull()
        ?: return HomeCityMatch.UNKNOWN
    return if (minutes == zone.rules.getStandardOffset(at).totalSeconds / 60) {
        HomeCityMatch.MATCH
    } else {
        HomeCityMatch.MISMATCH
    }
}

private fun cityName(id: String): String =
    id.substringAfterLast('/').replace('_', ' ').uppercase(Locale.ROOT)

// Limit the lookup to geographic IDs. Entries such as Etc/GMT+8 are not city names.
private fun isGeographic(id: String): Boolean = when (id.substringBefore('/')) {
    "Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific" -> true
    else -> false
}

private val zonesByCity by lazy {
    ZoneId.getAvailableZoneIds().filter(::isGeographic).groupBy(::cityName)
}
