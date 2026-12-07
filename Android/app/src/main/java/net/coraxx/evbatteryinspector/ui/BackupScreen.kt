package net.coraxx.evbatteryinspector.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.Backup
import java.io.File

/**
 * Writes everything into one file for the share sheet and reads such a file back,
 * so cars, history and recordings move to a new phone.
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val model = AppModel
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val blocked = model.sessionActive || working

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        working = true
        scope.launch {
            message = try {
                val entries = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { Backup.read(it) } ?: throw Backup.Failure()
                }
                val done = model.restoreBackup(entries)
                L.backupRestored(done.vehicles, done.recordings)
            } catch (e: Backup.Failure) {
                if (e.newer) L.backupNewer else L.backupInvalid
            } catch (_: Exception) {
                L.backupInvalid
            }
            working = false
        }
    }

    fun create() {
        working = true
        val settings = model.backupSettings()
        val recordings = model.recordings.recordings
        val out = File(model.cacheDir, Backup.fileName())
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    Backup.create(out, settings, model.garage.folder, recordings, model.recordings)
                    true
                } catch (_: Exception) {
                    false
                }
            }
            working = false
            if (ok) share(context, out) else message = L.backupFailed
        }
    }

    Screen(L.backupTitle, onBack = onBack) {
        item {
            Section(
                footer = if (model.sessionActive) L.backupDisconnectFirst else L.backupCreateHint,
                info = L.backupInfo,
            ) {
                LabeledRow(L.backupTitle, L.backupContents(model.garage.vehicles.size, model.recordings.recordings.size))
                HorizontalDivider(color = Theme.neutral.copy(alpha = 0.5f))
                BackupAction(Icons.Default.Upload, L.backupCreate, enabled = !blocked) { create() }
            }
        }
        item {
            Section(footer = L.backupRestoreHint) {
                BackupAction(Icons.Default.Download, L.backupRestore, enabled = !blocked) { pick.launch(arrayOf("*/*")) }
                if (working) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp), color = Theme.accent, strokeWidth = 2.dp)
                    }
                }
            }
        }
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

@Composable
private fun BackupAction(icon: ImageVector, text: String, enabled: Boolean, onClick: () -> Unit) {
    val color = if (enabled) Theme.accent else Theme.tertiary
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = color)
        Spacer(Modifier.width(12.dp))
        Text(text, color = color)
    }
}
