package net.coraxx.evbatteryinspector.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.ArrivalForecast
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.RouteProfile
import net.coraxx.evbatteryinspector.model.RoutePoint
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.resume

/**
 * "Arrival forecast" (opt-in): the user picks a destination, the route from the OpenStreetMap
 * routing server (Valhalla) and the heights along it from Open-Meteo give a plan, and the charge on
 * arrival is worked out from it while driving. The location is only used while a destination is
 * set (also in the background: the session's foreground service then has the location type) or
 * while "Record position" records a drive. When the car leaves the route, a new one is worked out
 * from where it is. What is sent where is listed in PRIVACY.md. iOS has the same in
 * TripPlanner.swift, with Apple's route.
 */
@SuppressLint("StaticFieldLeak")    // holds the application context only
class TripPlanner(private val context: Context, private val prefs: SharedPreferences, private val scope: CoroutineScope) {
    sealed class State {
        object None : State()
        object Routing : State()
        data class Failed(val why: String) : State()
        object Ready : State()
    }

    /** A place found by the search. */
    class Place(val title: String, val subtitle: String, val point: RoutePoint)

    class Failure(message: String) : Exception(message)

    /** The opt-in. Turning it off drops the destination and stops the location. */
    var enabled: Boolean
        get() = enabledState
        set(on) {
            enabledState = on
            prefs.edit().putBoolean("arrivalForecast", on).apply()
            if (!on) clear()
        }
    private var enabledState by mutableStateOf(prefs.getBoolean("arrivalForecast", false))
    var hasAccess by mutableStateOf(false)
        private set
    var state by mutableStateOf<State>(State.None)
        private set
    var destination by mutableStateOf<String?>(null)
        private set
    /** The route as evenly spaced points with their distance from the start and height. */
    var points by mutableStateOf(listOf<RoutePoint>())
        private set
    var km by mutableStateOf(listOf<Double>())
        private set
    var heights by mutableStateOf(listOf<Double>())
        private set
    var minutes by mutableStateOf(0.0)
        private set
    var drivenKm by mutableStateOf(0.0)
        private set
    var result by mutableStateOf<ArrivalForecast.Result?>(null)
        private set
    /** A new route is being worked out after the car left the old one. */
    var rerouting by mutableStateOf(false)
        private set
    val totalKm: Double get() = km.lastOrNull() ?: 0.0
    val remainingKm: Double get() = maxOf(totalKm - drivenKm, 0.0)
    /** The last good position while the location runs, for recordings with "Record position" on. */
    var lastFix: Location? = null
        private set
    /** The location runs now: the session's service adds the location type for it. */
    val tracking: Boolean get() = trackingNow

    private var plan: ArrivalForecast.Plan? = null
    private var startSoc: Double? = null
    private var startEnergy: Double? = null
    private var routeJob: Job? = null
    private var target: Target? = null
    private var offRoute = 0
    private var lastReroute = 0L
    /** Positions wanted for a recording, with or without a destination. */
    private var keep = false
    private val locations = context.getSystemService(LocationManager::class.java)
    private val tracker = LocationListener { moved(it) }
    private var trackingNow = false

    private class Target(val place: Place, val history: List<ArrivalForecast.PastDrive>, val massKg: Double, val appVersion: String)

    init { refreshAccess() }

    fun refreshAccess() {
        hasAccess = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        updateLocation()
    }

    /** Keeps the location running for a recording ("Record position"), also without a destination. */
    fun keepPosition(on: Boolean) {
        if (on == keep) return
        keep = on
        updateLocation()
    }

    private fun updateLocation() {
        if (state == State.Ready || keep) startTracking() else stopTracking()
    }

    /** Places for a search text, from the phone's geocoder. */
    suspend fun search(text: String): List<Place> {
        if (!Geocoder.isPresent()) throw Failure(L.tripSearchUnavailable)
        val geocoder = Geocoder(context)
        val found: List<Address> = if (Build.VERSION.SDK_INT >= 33) {
            suspendCancellableCoroutine { c ->
                geocoder.getFromLocationName(text, 8, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) { if (c.isActive) c.resume(addresses) }
                    override fun onError(errorMessage: String?) { if (c.isActive) c.resume(emptyList()) }
                })
            }
        } else {
            @Suppress("DEPRECATION")
            withContext(Dispatchers.IO) { geocoder.getFromLocationName(text, 8) ?: emptyList() }
        }
        return found.filter { it.hasLatitude() && it.hasLongitude() }.map { a ->
            val lines = (0..a.maxAddressLineIndex).mapNotNull { a.getAddressLine(it) }
            val title = a.featureName?.takeIf { it.isNotBlank() && it.any(Char::isLetter) } ?: lines.firstOrNull() ?: text
            Place(title, lines.joinToString(", ").takeIf { it != title } ?: "", RoutePoint(a.latitude, a.longitude))
        }
    }

    /** Works out the route to a place from where the phone is now. */
    fun go(place: Place, history: List<ArrivalForecast.PastDrive>, massKg: Double, appVersion: String) {
        routeJob?.cancel()
        clear()
        destination = place.title
        target = Target(place, history, massKg, appVersion)
        state = State.Routing
        routeJob = scope.launch {
            try {
                val here = current()
                route(RoutePoint(here.latitude, here.longitude))
                updateLocation()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                state = State.Failed(e.message ?: L.tripNoRoute)
            }
        }
    }

    /** The route from a point to the destination, its heights and the plan; the forecast starts again from the charge at the next reading. */
    private suspend fun route(start: RoutePoint) {
        val t = target ?: throw kotlinx.coroutines.CancellationException()
        val route = Valhalla.route(start, t.place.point, t.appVersion)
        var total = 0.0
        for (i in 1 until route.line.size) total += RouteProfile.distanceM(route.line[i - 1], route.line[i])
        val r = RouteProfile.resample(route.line, route.speeds, route.speedKmh, RouteProfile.spacingM(total))
        val smooth = RouteProfile.smooth(Elevation.heights(r.points, t.appVersion))
        val extra = ArrivalForecast.calibration(t.history, t.massKg)
        plan = ArrivalForecast.plan(RouteProfile.segments(r.km, smooth, r.speeds), t.massKg, extra)
        points = r.points
        km = r.km
        heights = smooth
        minutes = route.seconds / 60
        drivenKm = 0.0
        startSoc = null
        startEnergy = null
        result = null
        offRoute = 0
        state = State.Ready
    }

    /** The car left the route: a new one from here, at most once a minute. The old one stays until the new one is there, and stays if there is none. */
    private fun reroute(position: Location) {
        if (rerouting || System.currentTimeMillis() - lastReroute < 60_000) return
        rerouting = true
        lastReroute = System.currentTimeMillis()
        routeJob = scope.launch {
            try {
                route(RoutePoint(position.latitude, position.longitude))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Keep the old route; the next fixes off it try again in a minute.
            } finally {
                rerouting = false
            }
        }
    }

    /** Drops the destination and stops the location. */
    fun clear() {
        routeJob?.cancel()
        routeJob = null
        target = null
        rerouting = false
        offRoute = 0
        lastReroute = 0L
        state = State.None
        destination = null
        points = emptyList()
        km = emptyList()
        heights = emptyList()
        plan = null
        result = null
        startSoc = null
        startEnergy = null
        drivenKm = 0.0
        updateLocation()
    }

    /** A new reading from the car: the forecast follows the charge and the energy used since the route was planned. */
    fun update(s: BatterySnapshot, usableKWh: Double) {
        val plan = plan ?: return
        val soc = s.socDisplay ?: s.soc ?: return
        if (startSoc == null) {
            startSoc = soc
            startEnergy = s.energyRemainingKWh
        }
        val startE = startEnergy
        val nowE = s.energyRemainingKWh
        val used = when {
            startE != null && nowE != null -> startE - nowE
            else -> startSoc?.let { (it - soc) / 100 * usableKWh }
        }
        result = ArrivalForecast.forecast(plan, drivenKm, used, soc, usableKWh)
    }

    private fun moved(position: Location) {
        if (!position.hasAccuracy() || position.accuracy >= 100) return
        lastFix = position
        if (state != State.Ready) return
        val (at, off) = RouteProfile.progress(RoutePoint(position.latitude, position.longitude), points, km)
        // Never backwards by more than a little: a wrong fix near a hairpin must not undo the drive.
        if (off < 300 && at > drivenKm - 0.3) drivenKm = maxOf(drivenKm, at)
        // Three fixes in a row more than 150 m away: the car took another way.
        offRoute = if (off > ArrivalForecast.OFF_ROUTE_M) offRoute + 1 else 0
        if (offRoute >= 3 && remainingKm > 0.5) reroute(position)
    }

    private fun provider(): String? = when {
        locations.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
        locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
        else -> null
    }

    /** The position now, or an error after 20 seconds without one. */
    @SuppressLint("MissingPermission")
    private suspend fun current(): Location {
        refreshAccess()
        if (!hasAccess) throw Failure(L.tripNoLocation)
        val recent = listOfNotNull(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { locations.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 30_000 && it.accuracy < 200 }
            .maxByOrNull { it.time }
        if (recent != null) return recent
        val provider = provider() ?: throw Failure(L.tripNoLocation)
        return try {
            withTimeout(20_000) {
                suspendCancellableCoroutine { c ->
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            locations.removeUpdates(this)
                            if (c.isActive) c.resume(location)
                        }
                    }
                    locations.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    c.invokeOnCancellation { locations.removeUpdates(listener) }
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw Failure(L.tripNoLocation)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startTracking() {
        if (!hasAccess || trackingNow) return
        val provider = provider() ?: return
        locations.requestLocationUpdates(provider, 2_000L, 25f, tracker, Looper.getMainLooper())
        trackingNow = true
        // The session's service now also needs the location type, so it goes on in the background.
        SessionService.refresh(context)
    }

    private fun stopTracking() {
        if (!trackingNow) return
        locations.removeUpdates(tracker)
        trackingNow = false
        lastFix = null
        SessionService.refresh(context)
    }
}

/** A route from the OpenStreetMap routing server run by FOSSGIS (Valhalla): its line, the speed of each stretch and the duration. */
object Valhalla {
    const val ENDPOINT = "https://valhalla1.openstreetmap.de/route"

    class Route(val line: List<RoutePoint>, val speeds: List<Double>, val speedKmh: Double, val seconds: Double)

    suspend fun route(from: RoutePoint, to: RoutePoint, appVersion: String): Route = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("locations", JSONArray()
                .put(JSONObject().put("lat", from.lat).put("lon", from.lon))
                .put(JSONObject().put("lat", to.lat).put("lon", to.lon)))
            .put("costing", "auto")
            .put("directions_options", JSONObject().put("units", "kilometers").put("narrative", false))
            .toString().toByteArray()
        val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("Content-Type", "application/json")
            // A fixed user agent: the default one would add the device model and system build.
            connection.setRequestProperty("User-Agent", "EVBatteryInspector/$appVersion (Android)")
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != 200) throw TripPlanner.Failure(L.tripNoRoute)
            parse(JSONObject(connection.inputStream.bufferedReader().use { it.readText() }))
        } catch (e: TripPlanner.Failure) {
            throw e
        } catch (e: Exception) {
            throw TripPlanner.Failure(L.tripNoRoute)
        } finally {
            connection.disconnect()
        }
    }

    /** The line of all legs, with the speed of each stretch from the maneuvers' length and time. */
    fun parse(answer: JSONObject): Route {
        val trip = answer.getJSONObject("trip")
        val legs = trip.getJSONArray("legs")
        val line = mutableListOf<RoutePoint>()
        val speeds = mutableListOf<Double>()
        for (l in 0 until legs.length()) {
            val leg = legs.getJSONObject(l)
            val shape = Polyline.decode(leg.getString("shape"), 6)
            val legSpeeds = MutableList(shape.size) { 0.0 }
            val maneuvers = leg.optJSONArray("maneuvers") ?: JSONArray()
            for (m in 0 until maneuvers.length()) {
                val man = maneuvers.getJSONObject(m)
                val time = man.optDouble("time", 0.0)
                val length = man.optDouble("length", 0.0)
                if (time <= 0 || length <= 0) continue
                val speed = length / time * 3600
                val from = man.optInt("begin_shape_index", 0)
                val to = man.optInt("end_shape_index", from)
                for (i in from until minOf(to, shape.size)) legSpeeds[i] = speed
            }
            // The first point of a following leg repeats the last one of the leg before.
            val skip = if (line.isEmpty()) 0 else 1
            line += shape.drop(skip)
            speeds += legSpeeds.drop(skip)
        }
        val summary = trip.getJSONObject("summary")
        val seconds = summary.optDouble("time", 0.0)
        val length = summary.optDouble("length", 0.0)
        if (line.size < 2 || seconds <= 0) throw TripPlanner.Failure(L.tripNoRoute)
        return Route(line, speeds, length / seconds * 3600, seconds)
    }
}

/** Google's encoded polyline format, which Valhalla uses with 6 decimals. */
object Polyline {
    fun decode(text: String, precision: Int): List<RoutePoint> {
        val factor = Math.pow(10.0, precision.toDouble())
        val points = mutableListOf<RoutePoint>()
        var index = 0
        var lat = 0L
        var lon = 0L
        fun next(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = text[index++].code - 63
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
                if (b < 0x20) break
            }
            return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }
        while (index < text.length) {
            lat += next()
            lon += next()
            points += RoutePoint(lat / factor, lon / factor)
        }
        return points
    }
}

/**
 * Heights along the route from Open-Meteo's elevation service (Copernicus DEM, CC BY 4.0).
 * 100 points per request; nothing but the points is sent, with a fixed user agent.
 */
object Elevation {
    const val ENDPOINT = "https://api.open-meteo.com/v1/elevation"

    suspend fun heights(points: List<RoutePoint>, appVersion: String): List<Double> = withContext(Dispatchers.IO) {
        val out = mutableListOf<Double>()
        for (chunk in points.chunked(100)) {
            val lat = chunk.joinToString(",") { "%.5f".format(Locale.ROOT, it.lat) }
            val lon = chunk.joinToString(",") { "%.5f".format(Locale.ROOT, it.lon) }
            val url = URL("$ENDPOINT?latitude=${URLEncoder.encode(lat, "UTF-8")}&longitude=${URLEncoder.encode(lon, "UTF-8")}")
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.useCaches = false
                connection.setRequestProperty("User-Agent", "EVBatteryInspector/$appVersion (Android)")
                if (connection.responseCode != 200) throw TripPlanner.Failure(L.tripNoHeights)
                val values = JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getJSONArray("elevation")
                if (values.length() != chunk.size) throw TripPlanner.Failure(L.tripNoHeights)
                for (i in 0 until values.length()) out += values.getDouble(i)
            } catch (e: TripPlanner.Failure) {
                throw e
            } catch (e: Exception) {
                throw TripPlanner.Failure(L.tripNoHeights)
            } finally {
                connection.disconnect()
            }
        }
        out
    }
}
