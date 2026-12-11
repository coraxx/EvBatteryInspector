package net.coraxx.evbatteryinspector.app

import net.coraxx.evbatteryinspector.i18n.L
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.coraxx.evbatteryinspector.model.ArrivalForecast
import net.coraxx.evbatteryinspector.model.Backup
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.ChargeAnalysis
import net.coraxx.evbatteryinspector.model.ChargeInput
import net.coraxx.evbatteryinspector.model.ChargeMark
import net.coraxx.evbatteryinspector.model.ChargeSession
import net.coraxx.evbatteryinspector.model.GarageStore
import net.coraxx.evbatteryinspector.model.PointKind
import net.coraxx.evbatteryinspector.model.Recorder
import net.coraxx.evbatteryinspector.model.RecordingMeta
import net.coraxx.evbatteryinspector.model.ReportData
import net.coraxx.evbatteryinspector.model.ReportSituation
import net.coraxx.evbatteryinspector.model.ReportValues
import net.coraxx.evbatteryinspector.model.RecordingStore
import net.coraxx.evbatteryinspector.model.Sample
import net.coraxx.evbatteryinspector.model.SessionSummary
import net.coraxx.evbatteryinspector.model.fileStamp
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.model.hex
import net.coraxx.evbatteryinspector.model.isoDate
import net.coraxx.evbatteryinspector.model.plain
import net.coraxx.evbatteryinspector.obd.BleDevice
import net.coraxx.evbatteryinspector.obd.BleScanner
import net.coraxx.evbatteryinspector.obd.BleTransport
import net.coraxx.evbatteryinspector.obd.BluetoothTransport
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError
import net.coraxx.evbatteryinspector.obd.ObdTransport
import net.coraxx.evbatteryinspector.obd.PairedDevice
import net.coraxx.evbatteryinspector.obd.SampleTransport
import net.coraxx.evbatteryinspector.obd.SimulatedCar
import net.coraxx.evbatteryinspector.obd.SimulatedTransport
import net.coraxx.evbatteryinspector.model.CellAnomalies
import net.coraxx.evbatteryinspector.model.CellAnomaly
import net.coraxx.evbatteryinspector.obd.WifiTransport
import net.coraxx.evbatteryinspector.vehicles.AdapterOnlyProfile
import net.coraxx.evbatteryinspector.vehicles.ProfileInfo
import net.coraxx.evbatteryinspector.vehicles.VehicleProfile
import java.io.File
import kotlin.math.roundToInt
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class Phase {
    object Idle : Phase()
    data class Connecting(val step: String) : Phase()
    object Live : Phase()
    data class Failed(val why: String) : Phase()
}

/** One model for the whole app; everything runs on the main thread. */
@SuppressLint("StaticFieldLeak")    // holds the application context only
object AppModel {
    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    lateinit var recordings: RecordingStore
        private set
    lateinit var garage: GarageStore
        private set
    /** The arrival forecast (opt-in): destination, route and the charge on arrival. */
    lateinit var trip: TripPlanner
        private set
    /** Logs and recordings live here; reachable with adb under Android/data/<app>/files. */
    lateinit var baseDir: File
        private set
    val cacheDir: File get() = context.cacheDir

    var phase by mutableStateOf<Phase>(Phase.Idle)
    var isDemo by mutableStateOf(false)
    var snapshot by mutableStateOf<BatterySnapshot?>(null)
    val history = mutableStateListOf<Sample>()
    /** The charge of this session, running or just finished; null once the car drives again. */
    var charge by mutableStateOf<ChargeSession?>(null)
    /** The moments since the car last drove or drew power, so the list only ever holds one charge. */
    private val chargeInputs = mutableListOf<ChargeInput>()
    /**
     * Charge mode: the user said a charge starts (milliseconds since 1970). Everything from then on
     * is one charge (see ChargeAnalysis.sessions), the screen stays on and a silent car is asked
     * again instead of the session ending.
     */
    var chargeModeSince by mutableStateOf<Long?>(null)
        private set
    /** The charge mode stretches belonging to [chargeInputs]. */
    private val chargeMarks = mutableStateListOf<ChargeMark>()
    /** The mark of the running charge mode. */
    val activeChargeMark: ChargeMark? get() = if (chargeModeSince == null) null else chargeMarks.lastOrNull()
    /**
     * Charge mode: tell the user at this state of charge (%), and when the power falls below
     * [chargeAlarmKW] (0 = off). Kept for the next charge.
     */
    var chargeTarget by mutableDoubleStateOf(80.0)
    var chargeAlarmKW by mutableDoubleStateOf(0.0)
    private var targetNotified = false
    private var alarmNotified = false
    private var belowAlarmSince: Double? = null
    private var serviceText: String? = null
    private var serviceTextTime = 0L
    var pairedDevices by mutableStateOf(listOf<PairedDevice>())
    val logTail = mutableStateListOf<String>()
    var pollingPaused by mutableStateOf(false)
    /** Short hint shown while connected, e.g. when the car stops answering for a while. */
    var notice by mutableStateOf<String?>(null)
    var scanRunning by mutableStateOf(false)
    var scanProgress by mutableDoubleStateOf(0.0)
    val scanResults = mutableStateListOf<String>()
    var scanPhase by mutableStateOf("")
    var fullScanRunning by mutableStateOf(false)
    var reportRunning by mutableStateOf(false)
    var reportStep by mutableStateOf("")
    /** The last report collected in this session; its text is written when shown or sent. */
    var report by mutableStateOf<ReportData?>(null)
    /** The guided test: the situation being read, and whether the thorough search should stop. */
    var situationRunning by mutableStateOf<String?>(null)
        private set
    var situationStop by mutableStateOf(false)
    /** "Other car": the identifiers that answered at the start of the guided test. */
    private var situationTargets: List<SituationReader.Target> = emptyList()
    var sessionActive by mutableStateOf(false)
        private set
    var logFile by mutableStateOf<File?>(null)
        private set
    /** Set by the activity; the background rules only apply while nobody looks. */
    var inForeground = true

    /** The app tour has been seen or skipped once; it is not offered again at start. */
    var tourSeen by mutableStateOf(false)
        private set
    /** The app tour is on screen: at the first start, or opened again from Connection. */
    var showTour by mutableStateOf(false)

    // Settings
    var keepAwake by mutableStateOf(true)
    /** Opt-in: the phone's air pressure sensor records the height change during a session. No location. */
    var recordAltitude by mutableStateOf(false)
    /**
     * Opt-in: recordings keep the phone's position while connected to a real car, for a map of
     * the drive. Shared without it unless the user picks otherwise.
     */
    var recordLocation by mutableStateOf(false)
    var extendedScanNext by mutableIntStateOf(0)
    var profileID by mutableStateOf("ec3")
    var nominalKWh by mutableDoubleStateOf(79.0)
    /** Heatmap voltage cells show their distance from the median in mV. */
    var heatmapShowsDelta by mutableStateOf(false)
    /** "bt" for a classic Bluetooth dongle (OBDLink MX+, ELM327), "ble" for Bluetooth LE, "wifi" for a Wi-Fi adapter. */
    var adapterKind by mutableStateOf("bt")
    var btAddress by mutableStateOf("")
    var bleAddress by mutableStateOf("")
    var bleName by mutableStateOf("")
    var wifiHost by mutableStateOf("192.168.0.10")
    var wifiPort by mutableIntStateOf(35000)

    val profileInfo: ProfileInfo get() = ProfileInfo.find(profileID)
    val isConnected: Boolean get() = phase == Phase.Live

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recorder: Recorder? = null
    private var summary = SessionSummary()
    private var sessionProfile: ProfileInfo? = null
    private var client: ElmClient? = null
    private var profile: VehicleProfile? = null
    private var pollJob: Job? = null
    private var busy = false
    private var scanCancelled = false
    private var logOut: FileOutputStream? = null
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.GERMANY)

    fun init(appContext: Context) {
        if (::context.isInitialized) return
        context = appContext.applicationContext
        L.res = context.resources
        val assets = context.assets
        ProfileInfo.load(assets.list("")?.toList() ?: emptyList()) { name ->
            assets.open(name).bufferedReader().use { it.readText() }
        }
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        keepAwake = prefs.getBoolean("keepAwake", true)
        recordAltitude = prefs.getBoolean("recordAltitude", false)
        recordLocation = prefs.getBoolean("recordLocation", false)
        altimeter = Altimeter(context)
        extendedScanNext = prefs.getInt("extendedScanNext", 0)
        profileID = prefs.getString("profileID", "ec3") ?: "ec3"
        nominalKWh = prefs.getFloat("nominalKWh", 79f).toDouble()
        heatmapShowsDelta = prefs.getBoolean("heatmapShowsDelta", false)
        adapterKind = prefs.getString("adapterKind", "bt") ?: "bt"
        btAddress = prefs.getString("btAddress", "") ?: ""
        bleAddress = prefs.getString("bleAddress", "") ?: ""
        bleName = prefs.getString("bleName", "") ?: ""
        wifiHost = prefs.getString("wifiHost", "192.168.0.10") ?: "192.168.0.10"
        wifiPort = prefs.getInt("wifiPort", 35000)
        chargeTarget = prefs.getFloat("chargeTarget", 80f).toDouble()
        chargeAlarmKW = prefs.getFloat("chargeAlarmKW", 0f).toDouble()
        recordings = RecordingStore(baseDir)
        garage = GarageStore(baseDir)
        trip = TripPlanner(context, prefs, scope)
        garage.importRecordings(recordings) { ProfileInfo.find(it) }
        // Someone who already used the app before the tour existed does not need it at start.
        tourSeen = prefs.getBoolean("tourSeen", false) || recordings.recordings.isNotEmpty()
        showTour = !tourSeen
        refreshDevices()
    }

    /** The settings a backup takes to another phone; adapter pairings belong to this one. */
    fun backupSettings() = Backup.Settings(profileID, nominalKWh, keepAwake, wifiHost, wifiPort)

    /** Takes in recordings shared from the list on this or another phone; returns how many were new. */
    fun importRecordings(files: List<ByteArray>): Int {
        val imported = files.count { Backup.importRecording(it, recordings) }
        // The car's history gets a point for each new recording.
        if (imported > 0) garage.importRecordings(recordings) { ProfileInfo.find(it) }
        return imported
    }

    /** Takes an unpacked backup into the stores and applies its settings; on the main thread. */
    fun restoreBackup(entries: Map<String, ByteArray>): Backup.Restored {
        val (done, s) = Backup.restore(entries, garage, recordings)
        // Recordings whose car file was missing still give their point.
        garage.importRecordings(recordings) { ProfileInfo.find(it) }
        s.profileID?.let { id -> if (ProfileInfo.all.any { it.id == id }) profileID = id }
        s.nominalKWh?.let { if (it > 0) nominalKWh = it }
        s.keepAwake?.let { keepAwake = it }
        s.wifiHost?.let { if (it.isNotEmpty()) wifiHost = it }
        s.wifiPort?.let { if (it in 1..65535) wifiPort = it }
        saveSettings()
        return done
    }

    /** Closes the app tour; it is not offered at start again. */
    fun finishTour() {
        showTour = false
        tourSeen = true
        prefs.edit().putBoolean("tourSeen", true).apply()
    }

    /** Stores the settings; called by the screens after a change. */
    fun saveSettings() {
        prefs.edit()
            .putBoolean("keepAwake", keepAwake)
            .putBoolean("recordAltitude", recordAltitude)
            .putBoolean("recordLocation", recordLocation)
            .putInt("extendedScanNext", extendedScanNext)
            .putString("profileID", profileID)
            .putFloat("nominalKWh", nominalKWh.toFloat())
            .putBoolean("heatmapShowsDelta", heatmapShowsDelta)
            .putString("adapterKind", adapterKind)
            .putString("btAddress", btAddress)
            .putString("bleAddress", bleAddress)
            .putString("bleName", bleName)
            .putString("wifiHost", wifiHost)
            .putInt("wifiPort", wifiPort)
            .putFloat("chargeTarget", chargeTarget.toFloat())
            .putFloat("chargeAlarmKW", chargeAlarmKW.toFloat())
            .apply()
    }

    /** Whether the screen should stay on right now. */
    val screenOn: Boolean get() = sessionActive &&
        (keepAwake || chargeModeSince != null || fullScanRunning || scanRunning || reportRunning)

    fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Observable copy of [hasBluetoothPermission], refreshed with the device list. */
    var bluetoothAllowed by mutableStateOf(false)
        private set

    /** Runtime permissions Bluetooth LE needs: scanning and connecting, or location before Android 12. */
    val blePermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasBlePermission(): Boolean = blePermissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /** Permissions the chosen adapter still needs; empty when it can go. */
    fun missingPermissions(): Array<String> = when (adapterKind) {
        "ble" -> blePermissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()
        "bt" -> if (hasBluetoothPermission()) emptyArray() else arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
        else -> emptyArray()
    }

    // Bluetooth LE search
    var bleDevices by mutableStateOf(listOf<BleDevice>())
        private set
    var bleScanning by mutableStateOf(false)
        private set
    var bleProblem by mutableStateOf<String?>(null)
        private set
    private val bleScanner by lazy {
        BleScanner(context).also {
            it.onChange = { devices, scanning, problem ->
                bleDevices = devices
                bleScanning = scanning
                if (problem != null || scanning) bleProblem = problem
            }
        }
    }

    fun scanBLE() {
        refreshDevices()
        if (!hasBlePermission()) {
            bleProblem = L.permScan
            return
        }
        bleProblem = null
        bleScanner.scan()
    }

    fun stopBLEScan() = bleScanner.stop()

    fun chooseBLE(device: BleDevice) {
        bleAddress = device.address
        bleName = device.name
        saveSettings()
        bleScanner.stop()
    }

    fun refreshDevices() {
        bluetoothAllowed = if (adapterKind == "ble") hasBlePermission() else hasBluetoothPermission()
        pairedDevices = if (hasBluetoothPermission()) BluetoothTransport.pairedDevices(context) else emptyList()
        if (btAddress.isEmpty() || pairedDevices.none { it.address == btAddress }) {
            pairedDevices.firstOrNull { BluetoothTransport.looksLikeDongle(it.name) }?.let {
                btAddress = it.address
                saveSettings()
            }
        }
    }

    fun onBackground() {
        if (!sessionActive) return
        log("# App in the background")
        recorder?.checkpoint()
        saveLogPoint()
        try { logOut?.fd?.sync() } catch (_: Exception) {}
    }

    fun onForeground() {
        if (sessionActive) log("# App back in the foreground")
    }

    // Connection

    fun start(demo: Boolean) {
        stop()
        isDemo = demo
        notice = null
        snapshot = null
        history.clear()
        chargeInputs.clear()
        chargeMarks.clear()
        chargeModeSince = null
        charge = null
        scanResults.clear()
        report = null
        pollingPaused = false
        val info = profileInfo

        val transport: ObdTransport = when {
            demo -> (info.demo as? SimulatedCar.Sample)?.let { sample ->
                SampleTransport(try { context.assets.open(sample.file).bufferedReader().use { it.readText() } } catch (e: Exception) { "" })
            } ?: SimulatedTransport(info.demo)
            adapterKind == "wifi" -> WifiTransport(context, wifiHost.trim(), wifiPort)
            adapterKind == "ble" -> when {
                !hasBlePermission() -> {
                    phase = Phase.Failed(L.permBluetooth)
                    return
                }
                bleAddress.isEmpty() -> {
                    phase = Phase.Failed(L.appNoBleAdapter)
                    return
                }
                else -> {
                    bleScanner.stop()
                    BleTransport(context, bleAddress, bleName.ifEmpty { L.bleChosen })
                }
            }
            !hasBluetoothPermission() -> {
                phase = Phase.Failed(L.permBluetooth)
                return
            }
            btAddress.isEmpty() -> {
                phase = Phase.Failed(L.appNoBtAdapter)
                return
            }
            else -> BluetoothTransport(context, btAddress)
        }

        openLog(info, demo)
        val client = ElmClient(transport)
        client.log = { log(it) }
        this.client = client
        val profile = info.make(if (info.nominalOptions.isEmpty()) null else nominalKWh)
        this.profile = profile
        recorder = Recorder(recordings, info, demo)
        summary = SessionSummary()
        sessionProfile = info
        sessionActive = true
        demoAltitudeStart = System.currentTimeMillis()
        updateAltimeter()
        SessionService.start(context)

        pollJob = scope.launch { run(client, profile) }
    }

    /**
     * Keeps the charge of this session up to date; driving or drawing power starts afresh.
     * In charge mode drawing power (e.g. warming the battery before the plug goes in) does not,
     * driving ends the charge mode.
     */
    private fun trackCharge(s: BatterySnapshot, asked: Long) {
        val input = ChargeInput(s)
        val moving = (input.speedKmh ?: 0.0) > ChargeAnalysis.MOVING_KMH
        // A reading asked for before the charge mode began can still show the last metres of the
        // drive; it must not end the charge mode the user has just started. The next one counts.
        val since = chargeModeSince
        if (moving && since != null && asked < since) return
        if (moving) {
            endChargeMode("ended: the car is moving")
            chargeInputs.clear()
            chargeMarks.clear()
        } else if (chargeModeSince == null && (input.powerKW ?: 0.0) >= ChargeAnalysis.DRAIN_KW) {
            chargeInputs.clear()
            chargeMarks.clear()
        }
        chargeInputs += input
        charge = ChargeAnalysis.sessions(chargeInputs, chargeMarks).lastOrNull()
        checkChargeMode()
    }

    /** Suggests AC or DC once current flows and tells the user about the target and the power alert. */
    private fun checkChargeMode() {
        if (chargeModeSince == null) return
        val c = charge?.takeIf { it.marked && it.ongoing } ?: return
        val last = c.points.lastOrNull() ?: return
        if (c.mark?.kind == null) ChargeAnalysis.suggestedKind(c)?.let { kind -> updateChargeMark { it.copy(kind = kind) } }
        val status = "${fmt(c.socEnd, 0, "%")} · ${fmt(c.nowKW, 1, "kW")}"
        val start = c.socStart
        val soc = c.socEnd
        if (!targetNotified && start != null && soc != null && start < chargeTarget && soc >= chargeTarget) {
            targetNotified = true
            notify(L.chargeNotifyTarget("${chargeTarget.toInt()} %"), status)
        }
        // Once the power was above the alert, it must stay below it for half a minute.
        if (chargeAlarmKW > 0 && !alarmNotified && (c.maxKW ?: 0.0) > chargeAlarmKW) {
            if ((c.nowKW ?: 0.0) < chargeAlarmKW) {
                val since = belowAlarmSince ?: last.time
                belowAlarmSince = since
                if (last.time - since >= 30) {
                    alarmNotified = true
                    notify(L.chargeNotifyPower("${chargeAlarmKW.toInt()} kW"), status)
                }
            } else {
                belowAlarmSince = null
            }
        }
        // The session notification shows the charge, at most every 10 seconds.
        val to = c.minutesTo(chargeTarget, nominalKWh)?.let { " · ${L.chargeTo("${chargeTarget.toInt()} %")} ≈ ${it.roundToInt()} min" } ?: ""
        val text = status + to
        val now = System.currentTimeMillis()
        if (text != serviceText && now - serviceTextTime >= 10_000) {
            serviceText = text
            serviceTextTime = now
            SessionService.update(context, text)
        }
    }

    private fun notify(title: String, body: String) {
        log("# Notification: $title")
        SessionService.alert(context, title, body)
    }

    fun setChargeKind(kind: String?) = updateChargeMark { it.copy(kind = kind) }

    fun setChargePlace(place: String) {
        val name = place.trim().take(60)
        updateChargeMark { it.copy(place = name.ifEmpty { null }) }
    }

    private fun updateChargeMark(change: (ChargeMark) -> ChargeMark) {
        if (chargeModeSince == null || chargeMarks.isEmpty()) return
        val mark = change(chargeMarks.last())
        chargeMarks[chargeMarks.size - 1] = mark
        recorder?.updateChargeMark(mark)
        charge = ChargeAnalysis.sessions(chargeInputs, chargeMarks).lastOrNull()
    }

    // Charge mode

    /**
     * The user is about to charge: from now on everything is one charge, from plugging in to
     * "End charge". A charge already running a moment ago belongs to it as well.
     */
    fun startChargeMode() {
        if (phase != Phase.Live || chargeModeSince != null || profileInfo.adapterOnly) return
        val now = System.currentTimeMillis()
        chargeModeSince = now
        (client?.transport as? SimulatedTransport)?.plugged = true
        targetNotified = false
        alarmNotified = false
        belowAlarmSince = null
        chargeMarks += ChargeMark(now / 1000.0)
        recorder?.startChargeMark(now)
        log("# Charge mode started")
        charge = ChargeAnalysis.sessions(chargeInputs, chargeMarks).lastOrNull()
    }

    fun endChargeMode(reason: String = "ended") {
        if (chargeModeSince == null) return
        val now = System.currentTimeMillis()
        chargeModeSince = null
        (client?.transport as? SimulatedTransport)?.plugged = false
        if (chargeMarks.isNotEmpty()) chargeMarks[chargeMarks.size - 1] = chargeMarks.last().copy(end = now / 1000.0)
        serviceText = null
        if (sessionActive) SessionService.update(context, null)
        recorder?.endChargeMark(now)
        log("# Charge mode $reason")
        charge = ChargeAnalysis.sessions(chargeInputs, chargeMarks).lastOrNull()
    }

    private lateinit var altimeter: Altimeter
    private var demoAltitudeStart = 0L

    /** Whether this phone has an air pressure sensor for "Record altitude". */
    val altimeterAvailable: Boolean get() = ::altimeter.isInitialized && altimeter.isAvailable

    /**
     * Runs the barometer while a real car session records with "Record altitude" on, and the
     * location while it records with "Record position" on.
     */
    fun updateAltimeter() {
        if (::trip.isInitialized) trip.keepPosition(recordLocation && sessionActive && !isDemo)
        if (!::altimeter.isInitialized) return
        if (recordAltitude && sessionActive && !isDemo) altimeter.start() else altimeter.stop()
    }

    /**
     * Metres above the start of the session, null while "Record altitude" is off. The demo has
     * no real drive, so it shows a made-up gentle hill instead.
     */
    /** The recording being written now, if any. */
    val recordingID: String? get() = recorder?.id

    /** Recordings of the same car with a charge in them, newest first, to compare a charge with. */
    fun comparableCharges(vin: String?, profileID: String, excluding: String?): List<RecordingMeta> =
        recordings.recordings
            .filter { m -> m.id != excluding && (m.chargedKWh ?: 0.0) >= 0.5 && (if (vin != null) m.vin == vin else m.profileID == profileID) }
            .sortedByDescending { it.start }

    /** The charge that took in the most energy in a recording. */
    fun largestCharge(meta: RecordingMeta): ChargeSession? =
        ChargeAnalysis.sessions(recordings.load(meta).map(::ChargeInput), meta.chargeMarks.orEmpty()).maxByOrNull { it.energyKWh }

    /** Cells of the connected car that stood out in several sessions, the farthest first. */
    val cellAnomalies: List<CellAnomaly>
        get() {
            val s = snapshot ?: return emptyList()
            val vin = s.vin ?: return emptyList()
            if (s.cellVoltages.isEmpty()) return emptyList()
            garage.revision     // read, so that the screen follows new points
            return CellAnomalies.find(garage.points(vin), s.cellVoltages.size,
                CellAnomalies.limitMV(ProfileInfo.chemistry(profileID)))
        }

    /**
     * The pretend car's position: a made-up loop of about 6 km that follows the distance it drove,
     * so that recordings in demo mode show a route. Not the phone's position.
     */
    private fun demoPosition(): Pair<Double, Double>? {
        val d = (client?.transport as? SimulatedTransport)?.metres ?: return null
        val a = d / 900
        val x = 900 * kotlin.math.sin(a) + 120 * kotlin.math.sin(3 * a)
        val y = 600 * (1 - kotlin.math.cos(a)) + 90 * kotlin.math.sin(5 * a)
        val lat = 46.5 + y / 110_540
        return lat to 11.3 + x / (kotlin.math.cos(lat * kotlin.math.PI / 180) * 111_320)
    }

    private fun currentAltitude(): Double? {
        if (!recordAltitude) return null
        if (isDemo) {
            // The pretend car's hills follow the distance it drove, so it stays level while charging.
            (client?.transport as? SimulatedTransport)?.metres?.let { d ->
                return 25 * kotlin.math.sin(d / 300) + 5 * kotlin.math.sin(d / 80)
            }
            val t = (System.currentTimeMillis() - demoAltitudeStart) / 1000.0
            return 25 * kotlin.math.sin(t / 40) + 5 * kotlin.math.sin(t / 11)
        }
        return altimeter.metres
    }

    fun stop() {
        endChargeMode("ended with the session")
        saveLogPoint()
        recorder?.finish()
        recorder = null
        pollJob?.cancel()
        pollJob = null
        client?.transport?.close()
        client = null
        profile = null
        busy = false
        scanRunning = false
        sessionActive = false
        trip.clear()
        updateAltimeter()
        SessionService.stop(context)
        try { logOut?.close() } catch (_: Exception) {}
        logOut = null
        if (phase != Phase.Idle) phase = Phase.Idle
    }

    private suspend fun run(client: ElmClient, profile: VehicleProfile) {
        try {
            phase = Phase.Connecting(L.appOpening)
            client.transport.open()
            phase = Phase.Connecting(L.appQuerying)
            profile.setup(client)
            if (profile is AdapterOnlyProfile) {
                // "Other car": the adapter answered; ask the car nothing until a report is made.
                phase = Phase.Live
                log("# Other car: adapter connected, no vehicle file")
                while (true) delay(500)
            }
            var cycle = 0
            var failures = 0
            var needsSetup = false
            var lastData = System.currentTimeMillis()
            while (currentCoroutineContext().isActive) {
                if (pollingPaused || scanRunning) {
                    needsSetup = true
                    delay(200)
                    continue
                }
                busy = true
                try {
                    if (needsSetup) {
                        profile.setup(client)
                        needsSetup = false
                    }
                    val fix = trip.lastFix?.takeIf { recordLocation && !isDemo && System.currentTimeMillis() - it.time < 30_000 }
                    val demoFix = if (recordLocation && isDemo) demoPosition() else null
                    val asked = System.currentTimeMillis()
                    val next = profile.poll(client, snapshot ?: BatterySnapshot(), cycle)
                        .copy(altitudeM = currentAltitude(), latitude = fix?.latitude ?: demoFix?.first,
                            longitude = fix?.longitude ?: demoFix?.second)
                    snapshot = next
                    recorder?.append(next)
                    summary.add(next)
                    if (summary.samples == 3 || summary.samples % 30 == 0) saveLogPoint()
                    history.add(Sample(next))
                    if (history.size > 3000) history.removeRange(0, history.size - 3000)
                    trackCharge(next, asked)
                    trip.update(next, next.capacityKWh ?: nominalKWh)
                    phase = Phase.Live
                    notice = null
                    failures = 0
                    lastData = System.currentTimeMillis()
                    cycle++
                } catch (e: ObdError) {
                    if (e !is ObdError.NoData && e !is ObdError.Timeout) throw e
                    failures++
                    log("! ${e.message}")
                    if (failures >= 3) {
                        // Before any data arrived this is a setup problem; afterwards the car is
                        // probably just refusing for a while, so keep trying.
                        if (snapshot == null) {
                            throw ObdError.NotConnected(L.appNoResponse)
                        }
                        notice = L.appNotResponding
                        // In the background the session only lives for the recording. Once the
                        // car has been silent for two minutes (ignition off, parked), end it.
                        // In charge mode keep asking, slower: some cars fall silent for a while
                        // during a charge.
                        val silent = System.currentTimeMillis() - lastData > 120_000
                        if (silent && chargeModeSince == null && !inForeground) {
                            log("# Vehicle silent for 2 minutes, background recording stopped")
                            stop()
                            return
                        }
                        delay(if (silent) 15_000 else 1500)
                    }
                }
                busy = false
                delay(400)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            busy = false
            endChargeMode("ended with the session")
            saveLogPoint()
            recorder?.finish()
            recorder = null
            log("! ${e.message}")
            client.transport.close()
            sessionActive = false
            trip.clear()
            updateAltimeter()
            SessionService.stop(context)
            phase = Phase.Failed(e.message ?: e.toString())
        }
    }

    /** Plans the route to a destination with this car's mass and its last drives. */
    fun planTrip(place: TripPlanner.Place, appVersion: String) {
        val drives = (snapshot?.vin?.let { garage.points(it) } ?: emptyList())
            .filter { it.kind == PointKind.Drive }
            .sortedBy { it.date }
            .mapNotNull { p ->
                val km = p.kmDriven ?: return@mapNotNull null
                val e = p.energyKWh ?: return@mapNotNull null
                ArrivalForecast.PastDrive(km, e, p.duration / 3600)
            }
        trip.go(place, drives, ProfileInfo.massKg(profileID) ?: ArrivalForecast.DEFAULT_MASS_KG, appVersion)
    }

    /** Keeps the long-term view up to date; called now and then so a killed app loses little. */
    private fun saveLogPoint() {
        val recorder = recorder ?: return
        val vin = snapshot?.vin ?: return
        if (summary.samples < 3) return
        val point = summary.point(recorder.id) ?: return
        garage.record(point, vin, sessionProfile ?: return, isDemo)
    }

    // Diagnostics

    private suspend fun waitUntilIdle() {
        while (busy) delay(50)
    }

    /** Runs one terminal command. Only works while live polling is paused. */
    suspend fun terminal(command: String): String {
        val client = client
        if (client == null || !pollingPaused) return L.appTerminalNeedsPause
        if (!ElmClient.isReadOnly(command)) return L.appTerminalBlocked
        waitUntilIdle()
        busy = true
        return try {
            client.send(command, timeout = 6.0).replace("\r", "\n").trim()
        } catch (e: ObdError) {
            e.message ?: e.toString()
        } finally {
            busy = false
        }
    }

    /** Reads every identifier in a range from one control unit and records the ones that answer. */
    suspend fun scanIdentifiers(protocolNumber: String, tx: String, rx: String, from: Int, to: Int) {
        val client = client ?: return
        if (scanRunning || from > to) return
        scanRunning = true
        scanProgress = 0.0
        waitUntilIdle()
        busy = true
        try {
            log("# Scan $tx/$rx ${String.format("%04X–%04X", from, to)}")
            try {
                client.reset()
                client.at("ATSP$protocolNumber")
                client.target(tx, rx)
                // A control unit that is not there would cost a timeout per identifier, so check first.
                val alive = try { client.request("22F190"); true } catch (e: ObdError.Negative) { true } catch (e: ObdError) { false }
                if (!alive) {
                    scanResults.add(L.scanNoAnswer(tx))
                    log("# $tx no answer, skipped")
                    scanProgress = 1.0
                    return
                }
                val total = (to - from + 1).toDouble()
                for (did in from..to) {
                    if (!scanRunning) break
                    scanProgress = (did - from) / total
                    val data = try { client.readDID(did) } catch (e: ObdError) { null } ?: continue
                    val line = tx + String.format(" %04X  %d B  ", did, data.size) + data.hex
                    scanResults.add(line)
                    log("# $line")
                }
            } catch (e: ObdError) {
                scanResults.add(L.scanStopped(e.message ?: ""))
            }
            scanProgress = 1.0
        } finally {
            busy = false
            scanRunning = false
        }
    }

    /** Asks every 11-bit diagnostic address for its identification and lists who answers. */
    suspend fun scanControlUnits(protocolNumber: String) {
        val client = client ?: return
        if (scanRunning) return
        scanRunning = true
        scanProgress = 0.0
        waitUntilIdle()
        busy = true
        try {
            log("# Control unit search 600–7FF")
            try {
                client.reset()
                client.at("ATSP$protocolNumber")
                client.at("ATH1")
                client.at("ATAR")
                client.at("ATAT0")
                client.at("ATST19")
                for (id in 0x600..0x7FF) {
                    if (!scanRunning) break
                    scanProgress = (id - 0x600) / 512.0
                    client.at(String.format("ATSH%03X", id))
                    val text = client.send("22F190", timeout = 3.0).replace("\r", " ").trim()
                    if (text.isNotEmpty() && !text.uppercase().contains("NO DATA") && !text.contains("?")) {
                        val line = String.format("%03X  → ", id) + text
                        scanResults.add(line)
                        log("# $line")
                    }
                }
            } catch (e: ObdError) {
                scanResults.add(L.scanStopped(e.message ?: ""))
            }
            scanProgress = 1.0
        } finally {
            busy = false
            scanRunning = false
        }
    }

    /**
     * Reads every identifier of the vehicle control unit outside the range the quick scan
     * already covers. Takes over an hour, so it remembers its position and can continue.
     */
    suspend fun extendedScan() {
        val client = client ?: return
        if (scanRunning || fullScanRunning) return
        fullScanRunning = true
        scanRunning = true
        scanCancelled = false
        scanResults.clear()
        val wasPaused = pollingPaused
        pollingPaused = true
        waitUntilIdle()
        busy = true
        var did = if (extendedScanNext > 0xFFFF) 0 else extendedScanNext
        try {
            log(String.format("# Extended scan 6A2/682 from %04X", did))
            try {
                client.reset()
                client.at("ATSP6")
                client.target("6A2", "682")
                var silent = 0
                while (did <= 0xFFFF) {
                    if (did in 0xD000..0xDFFF) {
                        did = 0xE000
                        continue
                    }
                    if (!scanRunning || scanCancelled) break
                    if (did % 64 == 0) {
                        scanProgress = did / 65536.0
                        scanPhase = L.scanExtendedProgress(String.format("%04X", did))
                        extendedScanNext = did
                        saveSettings()
                    }
                    try {
                        val data = client.readDID(did)
                        silent = 0
                        val line = String.format("6A2 %04X  %d B  ", did, data.size) + data.hex
                        scanResults.add(line)
                        log("# $line")
                    } catch (e: ObdError.Negative) {
                        silent = 0
                    } catch (e: ObdError.Malformed) {
                        silent = 0
                    } catch (e: ObdError) {
                        // No answer at all: the unit has probably gone to sleep. Stop and keep the place.
                        silent++
                        if (silent >= 15) {
                            did -= silent - 1
                            scanResults.add(L.scanUnitSilent)
                            log("# Extended scan interrupted: no answer")
                            break
                        }
                    }
                    did++
                }
            } catch (e: ObdError) {
                scanResults.add(L.scanStopped(e.message ?: ""))
            }
            extendedScanNext = maxOf(0, did)
            saveSettings()
            log(if (did > 0xFFFF) "# Extended scan done" else String.format("# Extended scan paused at %04X", did))
        } finally {
            busy = false
            scanRunning = false
            fullScanRunning = false
            pollingPaused = wasPaused
            scanPhase = ""
        }
    }

    fun cancelScan() {
        scanCancelled = true
        scanRunning = false
    }

    /**
     * One-tap survey of an unknown car: who is on the bus, then every D-range identifier of
     * the battery and the vehicle control unit. Everything lands in the log.
     */
    suspend fun fullScan() {
        if (client == null || scanRunning || fullScanRunning) return
        fullScanRunning = true
        scanCancelled = false
        scanResults.clear()
        val wasPaused = pollingPaused
        pollingPaused = true
        try {
            scanPhase = L.scanStep1
            scanControlUnits("6")
            for ((step, unit) in listOf(L.scanStep2 to ("6B4" to "694"), L.scanStep3 to ("6A2" to "682"))) {
                if (scanCancelled || client == null) break
                scanPhase = step
                scanIdentifiers("6", unit.first, unit.second, 0xD000, 0xDFFF)
            }
            log(if (scanCancelled) "# Full scan cancelled" else "# Full scan done")
        } finally {
            pollingPaused = wasPaused
            fullScanRunning = false
            scanPhase = ""
        }
    }

    // Report

    /** How the adapter is connected, in words for the report (never its name or address). */
    private val connectionText: String
        get() = if (isDemo) "Demo (simulated adapter)" else when (adapterKind) {
            "ble" -> "Bluetooth LE"
            "wifi" -> "Wi-Fi"
            else -> "Bluetooth (classic)"
        }

    /** Checks the adapter and reads the car once for a report. Live reading pauses meanwhile. */
    suspend fun createReport(car: String, battery: String, note: String, appVersion: String) {
        val client = client ?: return
        val profile = profile ?: return
        val info = sessionProfile ?: return
        if (scanRunning || fullScanRunning || reportRunning) return
        reportRunning = true
        report = null
        situationTargets = emptyList()
        val wasPaused = pollingPaused
        pollingPaused = true
        waitUntilIdle()
        busy = true
        try {
            log("# Report: start")
            val data = ReportRunner.run(client, info, profile, connectionText, isDemo, appVersion) { reportStep = it }
            data.car = car
            data.battery = battery
            data.note = note
            report = data
            log("# Report: done, adapter ${data.verdict.name}")
        } finally {
            busy = false
            pollingPaused = wasPaused
            reportRunning = false
            reportStep = ""
        }
    }

    /**
     * The guided test: reads the car in one situation and adds it to the report. For "Other car"
     * the first situation ("parked") finds the identifiers that answer, quickly or thoroughly.
     */
    suspend fun readSituation(id: String, thorough: Boolean) {
        val client = client ?: return
        val profile = profile ?: return
        val info = sessionProfile ?: return
        val data = report ?: return
        if (scanRunning || fullScanRunning || reportRunning) return
        reportRunning = true
        situationRunning = id
        situationStop = false
        val wasPaused = pollingPaused
        pollingPaused = true
        waitUntilIdle()
        busy = true
        try {
            log("# Report: situation $id")
            reportStep = L.situationReading
            var situation = ReportSituation(id = id)
            if (info.adapterOnly) {
                if (id == "parked" || situationTargets.isEmpty()) {
                    reportStep = L.situationSearching
                    var targets = SituationReader.discover(client, SituationReader.quickTargets(
                        ProfileInfo.all, data.obdProtocol, data.obdLines))
                    var search = "quick: the identifiers the vehicle files read, standard OBD-II values"
                    if (thorough) {
                        val units = SituationReader.thoroughUnits(data.units)
                        val found = SituationReader.search(client, units, { situationStop }) { unit, count, at ->
                            reportStep = L.situationSearchUnit(unit, count) + " · " + at
                        }
                        targets = targets + found.filter { it !in targets }
                        search = "thorough: " + search.removePrefix("quick: ") + ", and " + SituationReader.THOROUGH_TEXT +
                            " on " + (if (units.isEmpty()) "no unit" else units.joinToString(", ") { it.tx })
                        if (situationStop) search += " (stopped early)"
                    }
                    situationTargets = targets
                    data.situationSearch = search
                    reportStep = L.situationReading
                }
                situation = situation.copy(answers = SituationReader.read(client, situationTargets))
            } else {
                try {
                    profile.setup(client)
                    situation = situation.copy(values = ReportValues.of(profile.poll(client, BatterySnapshot(), 0)))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    log("# Report: situation $id failed: ${ReportRunner.describe(e)}")
                }
            }
            val order = ReportSituation.ORDER
            report = data.copy(situations = (data.situations.filter { it.id != id } + situation)
                .sortedBy { order.indexOf(it.id).let { i -> if (i < 0) 9 else i } })
        } finally {
            busy = false
            pollingPaused = wasPaused
            reportRunning = false
            situationRunning = null
            reportStep = ""
        }
    }

    fun launch(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    // Log and export

    private fun openLog(info: ProfileInfo, demo: Boolean) {
        val file = File(baseDir, "obd-log-${info.id}-${fileStamp(System.currentTimeMillis())}.txt")
        logOut = try { FileOutputStream(file, true) } catch (_: Exception) { null }
        logFile = file
        logTail.clear()
        log("# EV Battery Inspector (Android) · ${info.name}${if (demo) " · DEMO" else ""}")
    }

    fun log(line: String) {
        val stamped = clock.format(Date()) + " " + line
        logTail.add(stamped)
        if (logTail.size > 400) logTail.removeRange(0, logTail.size - 400)
        try { logOut?.write((stamped + "\n").toByteArray()) } catch (_: Exception) {}
    }

    /** Writes the session history and the latest cell values to a CSV file and returns it. */
    fun exportCSV(): File? {
        val text = StringBuilder("Time;SOC %;Power kW;Voltage V;Current A;Cell min V;Cell max V;Delta mV;Temp min °C;Temp max °C\n")
        for (s in history) {
            text.append(listOf(isoDate(s.time), plain(s.soc, 1), plain(s.powerKW, 2), plain(s.packVoltage, 1), plain(s.current, 1),
                plain(s.cellMin, 3), plain(s.cellMax, 3), plain(s.deltaMV, 0), plain(s.tempMin, 1), plain(s.tempMax, 1))
                .joinToString(";")).append("\n")
        }
        snapshot?.let { snap ->
            text.append("\nCell;Voltage V\n")
            snap.cellVoltages.forEachIndexed { i, v -> text.append("${i + 1};${plain(v, 3)}\n") }
            text.append("\nSensor;Temperature °C\n")
            snap.temperatures.forEachIndexed { i, t -> text.append("${i + 1};${plain(t, 1)}\n") }
        }
        val file = File(context.cacheDir, "ev-battery-$profileID.csv")
        return try { file.writeText(text.toString()); file } catch (_: Exception) { null }
    }
}
