package io.github.krax1337.gsync.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.OffsetDateTime

/** Android context for interpreting time gaps in the connection history. */
internal suspend fun deviceReport(context: Context, bluetoothOn: Boolean, powerState: String): String =
    withContext(Dispatchers.IO) {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val exits = runCatching {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 4).joinToString("\n") {
                    "process exit ${Instant.ofEpochMilli(it.timestamp)} pid=${it.pid} reason=${it.reason} status=${it.status}"
                }
        }.getOrElse { "Process exit history unavailable" }
        listOf(
            "G-Sync $version pid=${Process.myPid()} sdk=${Build.VERSION.SDK_INT} device=${Build.MANUFACTURER} ${Build.MODEL}",
            "Report ${OffsetDateTime.now()} bt=$bluetoothOn $powerState",
            exits,
        ).filter { it.isNotBlank() }.joinToString("\n")
    }
