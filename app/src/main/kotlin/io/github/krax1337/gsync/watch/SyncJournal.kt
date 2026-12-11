package io.github.krax1337.gsync.watch

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.Executors

/** Append as the exchange happens. One writer keeps Bluetooth callbacks free of file I/O. */
internal class SyncJournal(private val directory: File, private val elapsed: () -> Long) {
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    private var storageError: String? = null

    private fun persist(block: () -> Unit) {
        executor.execute {
            try {
                directory.mkdirs()
                block()
            } catch (error: IOException) {
                storageError = error.message
            }
        }
    }

    fun listener(message: String) {
        val line = "${OffsetDateTime.now()} elapsed=${elapsed()} $message"
        persist { append(File(directory, "listener.log"), line) }
    }

    fun begin(label: String): (String) -> Unit {
        val file = File(directory, "session-${System.currentTimeMillis()}-${UUID.randomUUID()}.log")
        val start = elapsed()
        val header = "${OffsetDateTime.now()} elapsed=$start $label"
        persist {
            append(file, header)
            sessions().drop(8).forEach { it.delete() }
        }
        return { message ->
            val line = "+${elapsed() - start}ms $message"
            persist { if (file.exists()) append(file, line) }
        }
    }

    private fun sessions() = directory.listFiles().orEmpty()
        .filter { it.name.startsWith("session-") && it.extension == "log" }.sortedByDescending { it.name }

    private fun append(file: File, line: String) {
        if (file.length() > 24 * 1024) {
            val previous = file.readLines()
            val compact = File(directory, "compact.tmp")
            compact.writeText((previous.take(8) + "[older events omitted]" + previous.joinToString("\n").takeLast(12 * 1024).substringAfter('\n')).joinToString("\n", postfix = "\n"))
            Files.move(compact.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        file.appendText(line.take(480).replace('\n', ' ') + "\n")
    }

    suspend fun snapshot(): String = withContext(dispatcher) {
        buildString {
            storageError?.let { appendLine("Journal write error: $it") }
            try {
                val listener = File(directory, "listener.log")
                if (listener.isFile) appendLine("Listener history\n" + listener.readText())
                for (file in sessions()) appendLine("Connection history\n" + file.readText())
            } catch (error: IOException) {
                appendLine("Journal read error: ${error.message}")
            }
        }
    }
}
