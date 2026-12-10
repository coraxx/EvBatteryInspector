package net.coraxx.evbatteryinspector.ui

import net.coraxx.evbatteryinspector.i18n.L
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.model.RecordingMeta
import net.coraxx.evbatteryinspector.model.Vehicle
import net.coraxx.evbatteryinspector.vehicles.ProfileInfo

/** Screens that open on top of a tab. */
sealed class Route {
    object History : Route()
    data class Playback(val meta: RecordingMeta) : Route()
    data class Points(val vehicle: Vehicle) : Route()
    object Report : Route()
    object Diagnostics : Route()
    object About : Route()
    object Backup : Route()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // Once per process: a recreated activity (rotation, theme) must not start again, but a
        // new process restored from saved state still should.
        if (!launchHandled) {
            launchHandled = true
            handleDemo(intent)
            handleOpen(intent)
        }
        setContent { InspectorTheme { Root() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDemo(intent)
        handleOpen(intent)
    }

    /** A backup or recording opened from another app ("Open with"). */
    private fun handleOpen(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) intent.data?.let { OpenedFile.pending = it }
    }

    /** Lets screenshots and UI checks start straight in demo mode: `--ez demo true [--es profile tesla]`. */
    private fun handleDemo(intent: Intent?) {
        intent ?: return
        intent.getStringExtra("profile")?.let { id ->
            if (ProfileInfo.all.any { it.id == id }) {
                AppModel.profileID = id
                AppModel.saveSettings()
            }
        }
        if (intent.getBooleanExtra("demo", false)) {
            AppModel.showTour = false
            AppModel.start(demo = true)
        }
    }

    override fun onStart() {
        super.onStart()
        AppModel.inForeground = true
        AppModel.onForeground()
    }

    override fun onStop() {
        AppModel.inForeground = false
        AppModel.onBackground()
        super.onStop()
    }

    companion object {
        private var launchHandled = false
    }

    fun setKeepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

internal data class TabItem(val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

/** The tabs in the order of the navigation bar; the tour shows the same ones. */
internal val tabs get() = listOf(
    TabItem(L.tabOverview, Icons.Default.GridView),
    TabItem(L.tabDetails, Icons.Default.ViewList),
    TabItem(L.tabTrend, Icons.AutoMirrored.Filled.ShowChart),
    TabItem(L.tabRecordings, Icons.Default.FiberManualRecord),
    TabItem(L.connectionTitle, Icons.Default.Sensors),
)

@Composable
private fun Root() {
    val activity = androidx.activity.compose.LocalActivity.current as MainActivity
    var tab by remember { mutableIntStateOf(0) }
    val stacks = remember { List(tabs.size) { mutableStateListOf<Route>() } }
    val stack = stacks[tab]

    // Keep the screen on while connected (setting) or while a scan runs.
    val screenOn = AppModel.screenOn
    LaunchedEffect(screenOn) { activity.setKeepScreenOn(screenOn) }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // Without the permission start() says why it cannot connect, so it runs either way.
    val bluetoothThenConnect = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        AppModel.refreshDevices()
        AppModel.start(demo = false)
    }
    val bluetoothOnly = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        AppModel.refreshDevices()
        if (AppModel.adapterKind == "ble" && AppModel.hasBlePermission() && AppModel.bleAddress.isEmpty()) AppModel.scanBLE()
    }
    val startAdapter: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        val missing = AppModel.missingPermissions()
        if (missing.isNotEmpty()) bluetoothThenConnect.launch(missing) else AppModel.start(demo = false)
    }
    // Ask for the Bluetooth permission when the connection tab is shown (or the adapter kind
    // changes), so the dongle shows up there; not at app start, where demo users would get it for nothing.
    val askBluetooth: () -> Unit = {
        val missing = AppModel.missingPermissions()
        if (missing.isNotEmpty()) bluetoothOnly.launch(missing)
    }

    BackHandler(enabled = stack.isNotEmpty()) { stack.removeAt(stack.lastIndex) }
    val pop: () -> Unit = { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }

    OpenedFileHandler(showRecordings = { stacks[tab].clear(); tab = 3 })

    if (AppModel.showTour) {
        TourScreen(showOverview = { stacks[tab].clear(); tab = 0 })
        return
    }

    Column(Modifier.fillMaxSize().background(Theme.background)) {
        Box(Modifier.weight(1f).statusBarsPadding()) {
            when (val route = stack.lastOrNull()) {
                Route.History -> HistoryScreen(onBack = pop)
                is Route.Playback -> PlaybackScreen(route.meta, onBack = pop)
                is Route.Points -> PointListScreen(route.vehicle, onBack = pop, openRecording = { stack.add(Route.Playback(it)) })
                Route.Report -> ReportScreen(onBack = pop)
                Route.Diagnostics -> DiagnosticsScreen(onBack = pop)
                Route.About -> AboutScreen(onBack = pop)
                Route.Backup -> BackupScreen(onBack = pop)
                null -> when (tab) {
                    0 -> OverviewScreen(showConnection = { tab = 4 }, startAdapter = startAdapter, openReport = { stack.add(Route.Report) })
                    1 -> DetailsScreen()
                    2 -> TrendScreen(openPoints = { stack.add(Route.Points(it)) })
                    3 -> RecordingsScreen(openHistory = { stack.add(Route.History) }, openRecording = { stack.add(Route.Playback(it)) })
                    else -> ConnectionScreen(startAdapter = startAdapter, askBluetooth = askBluetooth, openReport = { stack.add(Route.Report) }, openDiagnostics = { stack.add(Route.Diagnostics) },
                        openBackup = { stack.add(Route.Backup) }, openAbout = { stack.add(Route.About) }, openTour = { AppModel.showTour = true })
                }
            }
        }
        // Playback has its own controls at the bottom, like iOS hides the tab bar there.
        if (stack.lastOrNull() !is Route.Playback) {
            NavigationBar(containerColor = Theme.card) {
                tabs.forEachIndexed { i, item ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { if (tab == i) stacks[i].clear() else tab = i },
                        icon = { Icon(item.icon, item.title) },
                        label = { Text(item.title, fontSize = 10.sp, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Theme.accent, selectedTextColor = Theme.accent,
                            indicatorColor = Color.Transparent, unselectedIconColor = Theme.secondary, unselectedTextColor = Theme.secondary),
                    )
                }
            }
        }
    }
}
