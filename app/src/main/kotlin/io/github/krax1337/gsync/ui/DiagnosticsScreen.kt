package io.github.krax1337.gsync.ui

import android.content.ClipData
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.krax1337.gsync.watch.WatchActions
import kotlinx.coroutines.launch

/** Sync diagnostics to copy into a bug report. */
@Composable
internal fun DiagnosticsScreen(padding: PaddingValues, diagnostics: String?, actions: WatchActions, onBack: () -> Unit) {
    val expanded = remember { mutableStateOf(false) }
    val history = produceState("", expanded.value, diagnostics) {
        if (expanded.value) value = actions.diagnosticHistory()
    }
    Column(modifier = Modifier.fillMaxSize().padding(padding)) {
        PageTopBar(title = "Diagnostics", onBack = onBack)
        ScreenColumn(PaddingValues(0.dp)) {
            Text(
                text = "Reports include phone details, listener events and up to eight connections across paired watches. " +
                    "Clock tables include the home city coordinates.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Gap()
            CopyButton {
                listOfNotNull(diagnostics, actions.diagnosticHistory()).joinToString("\n\n")
            }
            Gap()
            Button(onClick = { expanded.value = !expanded.value }) {
                Text(if (expanded.value) "Hide connection history" else "Show connection history")
            }
            if (expanded.value) {
                history.value.lines().chunked(32).forEach { lines ->
                    Text(lines.joinToString("\n"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
            val preview = diagnostics.orEmpty()
            if (preview.isBlank()) {
                EmptyCard(title = "No sync summary yet", text = "Background listener events are saved automatically.")
            } else {
                Panel {
                    SelectionContainer {
                        Text(
                            text = preview,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Puts [text] on the clipboard. The system shows its own confirmation, so the app adds none. */
@Composable
private fun CopyButton(report: suspend () -> String) {
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Button(
        onClick = {
            haptics.confirm()
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("G-Sync diagnostics", report())))
            }
        },
    ) {
        Text("Copy")
    }
}
