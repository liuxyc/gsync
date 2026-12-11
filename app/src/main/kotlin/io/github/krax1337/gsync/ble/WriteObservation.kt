package io.github.krax1337.gsync.ble

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Observe a single outstanding write. Checkpoints never dequeue a callback or resubmit the frame. */
internal suspend fun observeTimeWrite(event: (String) -> Unit, receive: suspend () -> Int): Int? = coroutineScope {
    val checkpoints = launch {
        delay(5000)
        event("time write pending at 5s")
        delay(5000)
        event("time write pending at 10s")
        delay(20000)
        event("time write pending at 30s")
    }
    try {
        withTimeoutOrNull(35_000) { receive() }
    } finally {
        checkpoints.cancel()
    }
}
