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
import kotlinx.coroutines.delay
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
 * "Arrival forecast" (opt-in): the user picks a destination, the routes from the OpenStreetMap
 * routing server (Valhalla) and the heights along them from Open-Meteo give a plan for each, and
 * the charge on arrival is worked out while driving. Up to three suggested routes: the first is
 * used, the others can be picked instead. The location is only used while a destination is set
 * (also in the background: the session's foreground service then has the location type) or while
 * "Record position" records a drive. When the car leaves the route, it changes to another suggested
 * route it is on, or a new one is worked out from where it is (without alternatives). What is sent
 * where is listed in PRIVACY.md. iOS has the same in TripPlanner.swift, with Apple's routes.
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

    /** One suggested route: evenly spaced points with their distance from the start and height, the duration and the energy plan. */
    class Route(val points: List<RoutePoint>, val km: List<Double>, val heights: List<Double>, val minutes: Double, val plan: ArrivalForecast.Plan) {
        val totalKm: Double get() = km.lastOrNull() ?: 0.0
    }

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
    /** The suggested routes; [chosen] is the one the forecast follows. */
    var routes by mutableStateOf(listOf<Route>())
        private set
    var chosen by mutableStateOf(0)
        private set
    /** The charge when the route was planned, and the battery's usable energy: the planned arrival of every suggested route is worked out from them. */
    var startSoc by mutableStateOf<Double?>(null)
        private set
    var usableKWh by mutableStateOf<Double?>(null)
        private set
    private val route: Route? get() = routes.getOrNull(chosen)
    val points: List<RoutePoint> get() = route?.points ?: emptyList()
    val km: List<Double> get() = route?.km ?: emptyList()
    val heights: List<Double> get() = route?.heights ?: emptyList()
    val minutes: Double get() = route?.minutes ?: 0.0
    /** A failed route can be tried again without searching for the destination again. */
    val canRetry: Boolean get() = target != null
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

    private var startEnergy: Double? = null
    private var lastReading: BatterySnapshot? = null
    private var routeJob: Job? = null
    private var target: Target? = null
    /** Valhalla's routes of the last try, kept for a few minutes: when only the heights failed, trying again does not ask for the route again. */
    private var found: List<Valhalla.Route>? = null
    private var foundAt = 0L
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

    /** Works out the routes to a place from where the phone is now. */
    fun go(place: Place, history: List<ArrivalForecast.PastDrive>, massKg: Double, appVersion: String) {
        routeJob?.cancel()
        clear()
        destination = place.title
        target = Target(place, history, massKg, appVersion)
        plan()
    }

    /** Tries a failed route again: only the heights when the routes are still fresh. */
    fun retry() {
        if (!canRetry || state == State.Routing) return
        routeJob?.cancel()
        plan()
    }

    private fun plan() {
        val t = target ?: return
        state = State.Routing
        routeJob = scope.launch {
            try {
                if (found != null && System.currentTimeMillis() - foundAt > 300_000) found = null
                val suggested = found ?: run {
                    val here = current()
                    Valhalla.route(RoutePoint(here.latitude, here.longitude), t.place.point, t.appVersion, alternatives = true).also {
                        found = it
                        foundAt = System.currentTimeMillis()
                    }
                }
                use(suggested)
                found = null
                updateLocation()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                state = State.Failed(e.message ?: L.tripNoRoute)
            }
        }
    }

    /** The heights and plans of the routes; the forecast starts again from the charge at the next reading. One height request for all of them ([RouteProfile.heightRequest]). */
    private suspend fun use(suggested: List<Valhalla.Route>) {
        val t = target ?: throw kotlinx.coroutines.CancellationException()
        val extra = ArrivalForecast.calibration(t.history, t.massKg)
        val lines = suggested.map { route ->
            var total = 0.0
            for (i in 1 until route.line.size) total += RouteProfile.distanceM(route.line[i - 1], route.line[i])
            RouteProfile.resample(route.line, route.speeds, route.speedKmh, RouteProfile.spacingM(total))
        }
        val request = RouteProfile.heightRequest(lines.map { it.points }, lines.map { it.km }, Elevation.LIMIT)
        val answers = try {
            Elevation.heights(request.asked, t.appVersion)
        } catch (e: Elevation.Busy) {
            throw e
        } catch (e: TripPlanner.Failure) {
            // A passing hiccup of the service: once more after a moment.
            delay(2_000)
            Elevation.heights(request.asked, t.appVersion)
        }
        val all = RouteProfile.heights(request, lines.map { it.km }, answers)
        routes = lines.indices.map { i ->
            val heights = RouteProfile.smooth(all[i])
            val plan = ArrivalForecast.plan(RouteProfile.segments(lines[i].km, heights, lines[i].speeds), t.massKg, extra)
            Route(lines[i].points, lines[i].km, heights, suggested[i].seconds / 60, plan)
        }
        chosen = 0
        drivenKm = 0.0
        startSoc = null
        startEnergy = null
        result = null
        offRoute = 0
        state = State.Ready
        val s = lastReading
        val u = usableKWh
        if (s != null && u != null) update(s, u)
    }

    /** Follows another of the suggested routes. All start at the same place, so the energy used since then still counts; the distance driven is taken from where the car is on it. */
    fun choose(index: Int) {
        if (index !in routes.indices || index == chosen) return
        chosen = index
        offRoute = 0
        drivenKm = 0.0
        lastFix?.let { p ->
            val (at, off) = RouteProfile.progress(RoutePoint(p.latitude, p.longitude), points, km)
            if (off < 300) drivenKm = at
        }
        val s = lastReading
        val u = usableKWh
        if (s != null && u != null) update(s, u) else result = null
    }

    /** The charge on arrival planned for a suggested route, from the charge when it was planned. */
    fun plannedSoc(index: Int): Double? {
        val r = routes.getOrNull(index) ?: return null
        val soc = startSoc ?: return null
        val u = usableKWh ?: return null
        return ArrivalForecast.forecast(r.plan, 0.0, null, soc, u).soc
    }

    /** The car left the route: a new one from here, at most once a minute, without alternatives. The old one stays until the new one is there, and stays if there is none. */
    private fun reroute(position: Location) {
        val t = target ?: return
        if (rerouting || System.currentTimeMillis() - lastReroute < 60_000) return
        rerouting = true
        lastReroute = System.currentTimeMillis()
        routeJob = scope.launch {
            try {
                use(Valhalla.route(RoutePoint(position.latitude, position.longitude), t.place.point, t.appVersion, alternatives = false))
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
        found = null
        rerouting = false
        offRoute = 0
        lastReroute = 0L
        state = State.None
        destination = null
        routes = emptyList()
        chosen = 0
        result = null
        startSoc = null
        startEnergy = null
        drivenKm = 0.0
        updateLocation()
    }

    /** A new reading from the car: the forecast follows the charge and the energy used since the route was planned. */
    fun update(s: BatterySnapshot, usableKWh: Double) {
        lastReading = s
        this.usableKWh = usableKWh
        val plan = route?.plan ?: return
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
        val here = RoutePoint(position.latitude, position.longitude)
        val (at, off) = RouteProfile.progress(here, points, km)
        // Never backwards by more than a little: a wrong fix near a hairpin must not undo the drive.
        if (off < 300 && at > drivenKm - 0.3) drivenKm = maxOf(drivenKm, at)
        // Three fixes in a row more than 150 m away: the car took another way.
        offRoute = if (off > ArrivalForecast.OFF_ROUTE_M) offRoute + 1 else 0
        if (offRoute < 3 || remainingKm <= 0.5) return
        // On one of the other suggested routes: follow that one instead of asking for a new route.
        val other = routes.indices.firstOrNull { i ->
            i != chosen && RouteProfile.progress(here, routes[i].points, routes[i].km).second <= ArrivalForecast.OFF_ROUTE_M
        }
        if (other != null) choose(other) else reroute(position)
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

/** Routes from the OpenStreetMap routing server run by FOSSGIS (Valhalla): their line, the speed of each stretch and the duration. With alternatives, up to three, the best first. */
object Valhalla {
    const val ENDPOINT = "https://valhalla1.openstreetmap.de/route"

    class Route(val line: List<RoutePoint>, val speeds: List<Double>, val speedKmh: Double, val seconds: Double)

    suspend fun route(from: RoutePoint, to: RoutePoint, appVersion: String, alternatives: Boolean): List<Route> = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("locations", JSONArray()
                .put(JSONObject().put("lat", from.lat).put("lon", from.lon))
                .put(JSONObject().put("lat", to.lat).put("lon", to.lon)))
            .put("costing", "auto")
            .put("directions_options", JSONObject().put("units", "kilometers").put("narrative", false))
            .apply { if (alternatives) put("alternates", 2) }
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

    /** The main route and its alternatives; an alternative that cannot be read is left out. */
    fun parse(answer: JSONObject): List<Route> {
        val routes = mutableListOf(parseTrip(answer.getJSONObject("trip")))
        val alternates = answer.optJSONArray("alternates") ?: JSONArray()
        for (i in 0 until alternates.length()) {
            if (routes.size >= 3) break
            runCatching { parseTrip(alternates.getJSONObject(i).getJSONObject("trip")) }.getOrNull()?.let { routes += it }
        }
        return routes
    }

    /** The line of all legs, with the speed of each stretch from the maneuvers' length and time. */
    fun parseTrip(trip: JSONObject): Route {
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
 * 100 points per request; nothing but the points is sent, with a fixed user agent. Every point
 * counts as one call against the free limit (about 600 a minute, 10,000 a day).
 */
object Elevation {
    const val ENDPOINT = "https://api.open-meteo.com/v1/elevation"
    /** Points asked for at most per route plan: the service allows about 600 a minute. */
    const val LIMIT = 500

    /** Too many points in the last minute: trying again right away does not help. */
    class Busy : Exception(L.tripHeightsBusy)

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
                if (connection.responseCode == 429) throw Busy()
                if (connection.responseCode != 200) throw TripPlanner.Failure(L.tripNoHeights)
                val values = JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getJSONArray("elevation")
                if (values.length() != chunk.size) throw TripPlanner.Failure(L.tripNoHeights)
                for (i in 0 until values.length()) out += values.getDouble(i)
            } catch (e: TripPlanner.Failure) {
                throw e
            } catch (e: Busy) {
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
