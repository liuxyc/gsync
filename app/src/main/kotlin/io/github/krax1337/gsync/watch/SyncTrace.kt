package io.github.krax1337.gsync.watch

import io.github.krax1337.gsync.protocol.Trigger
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
