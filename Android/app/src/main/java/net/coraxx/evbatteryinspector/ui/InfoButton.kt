package net.coraxx.evbatteryinspector.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import net.coraxx.evbatteryinspector.i18n.L

/** A small ⓘ that shows a longer explanation in a dialog, so screens can stay short. */
@Composable
fun InfoButton(text: String, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(false) }
    IconButton(onClick = { shown = true }, modifier = modifier.size(32.dp)) {
        Icon(Icons.Outlined.Info, L.commonInfo, tint = Theme.accent, modifier = Modifier.size(20.dp))
    }
    if (shown) {
        AlertDialog(
            onDismissRequest = { shown = false },
            confirmButton = { TextButton(onClick = { shown = false }) { Text(L.commonOk, color = Theme.accent) } },
            text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
            containerColor = Theme.card,
        )
    }
}

/** One short line and, if there is more to say, an ⓘ. */
@Composable
fun HintRow(hint: String, info: String? = null, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(hint, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Theme.secondary)
        if (info != null) InfoButton(info)
    }
}
