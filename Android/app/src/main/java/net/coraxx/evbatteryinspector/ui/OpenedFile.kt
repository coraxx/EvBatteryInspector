package net.coraxx.evbatteryinspector.ui

import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.Backup

/** A file another app handed over ("Open with"); set by [MainActivity], handled by [OpenedFileHandler]. */
object OpenedFile {
    var pending by mutableStateOf<Uri?>(null)
}

/**
 * Reads an opened file and decides by its content: a backup is restored after a yes, a shared
 * recording is imported straight away, anything else gets a short note.
 */
@Composable
fun OpenedFileHandler(showRecordings: () -> Unit) {
    val context = LocalContext.current
    val uri = OpenedFile.pending
    var backup by remember { mutableStateOf<Map<String, ByteArray>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(uri) {
        uri ?: return@LaunchedEffect
        val bytes = withContext(Dispatchers.IO) {
            try { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (_: Exception) { null }
        }
        when {
            bytes == null -> message = L.openUnknown
            Backup.isArchive(bytes) -> {
                val entries = withContext(Dispatchers.IO) {
                    try { Backup.read(bytes.inputStream()) } catch (_: Backup.Failure) { emptyMap() }
                }
                when {
                    Backup.MANIFEST !in entries -> message = L.backupInvalid
                    AppModel.sessionActive -> message = L.backupDisconnectFirst
                    else -> backup = entries
                }
            }
            AppModel.importRecordings(listOf(bytes)) > 0 -> {
                showRecordings()
                message = L.recImported(1, 1)
            }
            Backup.isRecording(bytes) -> message = L.recImportSkipped
            else -> message = L.openUnknown
        }
        OpenedFile.pending = null
    }

    backup?.let { entries ->
        AlertDialog(
            onDismissRequest = { backup = null },
            confirmButton = {
                TextButton(onClick = {
                    backup = null
                    message = try {
                        val done = AppModel.restoreBackup(entries)
                        L.backupRestored(done.vehicles, done.recordings)
                    } catch (e: Backup.Failure) {
                        if (e.newer) L.backupNewer else L.backupInvalid
                    }
                }) { Text(L.backupRestore, color = Theme.accent) }
            },
            dismissButton = { TextButton(onClick = { backup = null }) { Text(L.commonCancel, color = Theme.accent) } },
            text = { Text(L.backupRestoreAsk, style = MaterialTheme.typography.bodyMedium) },
            containerColor = Theme.card,
        )
    }
    message?.let { text ->
        AlertDialog(
            onDismissRequest = { message = null },
            confirmButton = { TextButton(onClick = { message = null }) { Text(L.commonOk, color = Theme.accent) } },
            text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
            containerColor = Theme.card,
        )
    }
}
