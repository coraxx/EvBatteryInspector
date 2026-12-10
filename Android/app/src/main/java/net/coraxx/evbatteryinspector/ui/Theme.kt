package net.coraxx.evbatteryinspector.ui

import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.Backup
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.text.DateFormat
import java.util.Date

object Theme {
    val accent = Color(0.30f, 0.88f, 0.66f)
    val background = Color(0.045f, 0.05f, 0.065f)
    val card = Color(0.10f, 0.11f, 0.135f)
    val low = Color(0.25f, 0.55f, 1.0f)
    val high = Color(1.0f, 0.62f, 0.22f)
    val neutral = Color(0.24f, 0.26f, 0.31f)
    val cool = Color(0.16f, 0.62f, 0.72f)
    val hot = Color(0.96f, 0.33f, 0.30f)
    val yellow = Color(1.0f, 0.84f, 0.04f)
    val red = Color(1.0f, 0.27f, 0.23f)
    val secondary = Color(0xFF9A9CA3)
    val tertiary = Color(0xFF5E6068)
}

private val colors = darkColorScheme(
    primary = Theme.accent,
    onPrimary = Color.Black,
    secondary = Theme.low,
    background = Theme.background,
    surface = Theme.background,
    surfaceContainer = Theme.card,
    surfaceContainerHigh = Theme.card,
    surfaceVariant = Theme.card,
    onSurface = Color.White,
    onSurfaceVariant = Theme.secondary,
    outline = Theme.neutral,
    error = Theme.red,
)

@Composable
fun InspectorTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalContentColor provides Color.White, content = content)
    }
}

/** Segmented control colours close to the iOS look: grey pill for the choice. */
val segmentColors
    @Composable get() = SegmentedButtonDefaults.colors(
        activeContainerColor = Theme.neutral, activeContentColor = Color.White, activeBorderColor = Theme.neutral,
        inactiveContainerColor = Color.Transparent, inactiveContentColor = Color.White, inactiveBorderColor = Theme.neutral,
    )

fun Color.mix(other: Color, by: Double): Color = lerp(this, other, by.coerceIn(0.0, 1.0).toFloat())

/** Numbers that line up in columns. */
val Tabular = TextStyle(fontFeatureSettings = "tnum")

/** Rounded dark panel used for every block of content. */
@Composable
fun Card(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Theme.card, RoundedCornerShape(22.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(16.dp),
        content = content,
    )
}

/** Screen with a title bar and a scrolling column of content on the dark background. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
    bottom: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    Column(Modifier.background(Theme.background)) {
        TopAppBar(
            title = { Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1) },
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, L.commonBack) }
                }
            },
            actions = { actions() },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Theme.background),
        )
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
        bottom()
    }
}

/** Grouped list section like the iOS settings lists: small header, card, optional footer. */
@Composable
fun Section(title: String? = null, footer: String? = null, info: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column {
        if (title != null) {
            // Without a footer the ⓘ sits next to the title.
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title.uppercase(), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = Theme.secondary)
                if (info != null && footer == null) InfoButton(info)
            }
        }
        Column(
            Modifier.fillMaxWidth().background(Theme.card, RoundedCornerShape(14.dp)).padding(horizontal = 16.dp, vertical = 6.dp),
            content = content,
        )
        if (footer != null) {
            HintRow(footer, info, Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp))
        }
    }
}

/** Label on the left, value on the right. */
@Composable
fun LabeledRow(label: String, value: String, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(value, style = Tabular, color = Color.White)
    }
}

@Composable
fun Badge(text: String, color: Color = Theme.yellow) {
    Box(Modifier.background(color, RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 2.dp)) {
        Text(text, color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

val accentButton
    @Composable get() = ButtonDefaults.buttonColors(containerColor = Theme.accent, contentColor = Color.Black)

fun dateTimeText(ms: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

fun dateText(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))

fun timeText(ms: Long): String = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(ms))

fun durationText(seconds: Double): String {
    val s = Math.round(seconds).toInt()
    if (s >= 3600) return "${s / 3600} h ${s % 3600 / 60} min"
    if (s >= 60) return "${s / 60} min ${s % 60} s"
    return "$s s"
}

/** Opens the Android share sheet for a file. */
/** Several files in one share sheet, e.g. the recordings marked in the list. */
fun shareAll(context: Context, files: List<File>) {
    if (files.size <= 1) return share(context, files.firstOrNull())
    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, context.packageName + ".files", it) })
    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "text/plain"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, null))
}

fun share(context: Context, file: File?) {
    file ?: return
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val type = when (file.extension) {
        "csv" -> "text/csv"
        "zip" -> "application/zip"
        Backup.FILE_EXTENSION -> "application/octet-stream"
        else -> "text/plain"
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        this.type = type
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, file.name))
}
