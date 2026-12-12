package io.github.krax1337.gsync.diagnostics

import io.github.krax1337.gsync.protocol.Feature
import io.github.krax1337.gsync.protocol.Trigger
import io.github.krax1337.gsync.protocol.toHex
import io.github.krax1337.gsync.protocol.u
import java.time.Instant

/** The tail of one sync attempt. Android delivers GATT callbacks on another thread. */
internal class SyncTrace(private val startedAt: Instant, private val elapsedMs: () -> Long) {
    private val start = elapsedMs()
    private val events = ArrayDeque<String>()
    var trigger: Trigger? = null

    @Synchronized
    fun event(message: String) {
        if (events.size == 16) events.removeFirst()
        events.addLast("+${elapsedMs() - start}ms $message")
    }

    @Synchronized
    fun failure(error: Exception): String {
        event("failed ${error.message?.take(240) ?: error.javaClass.simpleName}")
        return (listOf("Last failed sync: $startedAt trigger=${trigger ?: "unknown"}") + events).joinToString("\n")
    }
}

/** Limit raw frames to the clock exchange and device error replies. */
internal fun frameSummary(bytes: ByteArray, feature: Boolean = true): String {
    if (!feature) return "bytes=${bytes.size}"
    val opcode = bytes.firstOrNull()?.toInt()?.and(255)
    val raw = when (opcode) {
        Feature.TRIGGER -> if (bytes.size > 8) " reason=${bytes.u(8)}" else ""
        Feature.TIME, Feature.AUTO_SYNC, Feature.DST_STATE, Feature.ZONE, Feature.CITY_NAME, Feature.ERROR ->
            " frame=" + bytes.take(32).toByteArray().toHex()
        else -> ""
    }
    return "opcode=${opcode?.toString(16)?.padStart(2, '0') ?: "-"} bytes=${bytes.size}$raw"
}
