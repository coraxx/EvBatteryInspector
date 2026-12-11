package net.coraxx.evbatteryinspector.app

import net.coraxx.evbatteryinspector.model.RoutePoint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.roundToLong

/** Reading the route line and the speed of each stretch from a Valhalla answer (Android only; iOS uses Apple's route). */
class ValhallaTest {
    private fun encode(points: List<RoutePoint>, precision: Int): String {
        val factor = Math.pow(10.0, precision.toDouble())
        val out = StringBuilder()
        var lastLat = 0L
        var lastLon = 0L
        fun put(value: Long) {
            var v = if (value < 0) (value shl 1).inv() else value shl 1
            while (v >= 0x20) {
                out.append(((0x20 or (v and 0x1f).toInt()) + 63).toChar())
                v = v shr 5
            }
            out.append((v + 63).toInt().toChar())
        }
        for (p in points) {
            val lat = (p.lat * factor).roundToLong()
            val lon = (p.lon * factor).roundToLong()
            put(lat - lastLat)
            put(lon - lastLon)
            lastLat = lat
            lastLon = lon
        }
        return out.toString()
    }

    @Test
    fun decodesGooglesExample() {
        assertEquals(listOf(RoutePoint(38.5, -120.2), RoutePoint(40.7, -120.95), RoutePoint(43.252, -126.453)),
            Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5))
    }

    @Test
    fun readsLineAndSpeeds() {
        val line = listOf(RoutePoint(46.5, 11.3), RoutePoint(46.509, 11.3), RoutePoint(46.527, 11.3))
        val maneuvers = JSONArray()
            .put(JSONObject().put("begin_shape_index", 0).put("end_shape_index", 1).put("length", 1.0).put("time", 60.0))
            .put(JSONObject().put("begin_shape_index", 1).put("end_shape_index", 2).put("length", 2.0).put("time", 60.0))
            .put(JSONObject().put("begin_shape_index", 2).put("end_shape_index", 2).put("length", 0.0).put("time", 0.0))
        val answer = JSONObject().put("trip", JSONObject()
            .put("legs", JSONArray().put(JSONObject().put("shape", encode(line, 6)).put("maneuvers", maneuvers)))
            .put("summary", JSONObject().put("length", 3.0).put("time", 120.0)))
        val route = Valhalla.parse(answer).single()
        assertEquals(line, route.line)
        assertEquals(listOf(60.0, 120.0, 0.0), route.speeds)
        assertEquals(90.0, route.speedKmh, 1e-9)
        assertEquals(120.0, route.seconds, 1e-9)
    }

    private fun trip(line: List<RoutePoint>, km: Double, seconds: Double): JSONObject = JSONObject()
        .put("legs", JSONArray().put(JSONObject().put("shape", encode(line, 6)).put("maneuvers", JSONArray())))
        .put("summary", JSONObject().put("length", km).put("time", seconds))

    @Test
    fun readsAlternativesBestFirstAndSkipsBrokenOnes() {
        val main = listOf(RoutePoint(46.5, 11.3), RoutePoint(46.6, 11.3))
        val other = listOf(RoutePoint(46.5, 11.3), RoutePoint(46.55, 11.4), RoutePoint(46.6, 11.3))
        val alternates = JSONArray()
            .put(JSONObject().put("trip", trip(other, 15.0, 900.0)))
            .put(JSONObject().put("trip", trip(listOf(RoutePoint(46.5, 11.3)), 0.0, 0.0)))
            .put(JSONObject().put("trip", trip(other, 16.0, 960.0)))
            .put(JSONObject().put("trip", trip(other, 17.0, 1020.0)))
        val routes = Valhalla.parse(JSONObject().put("trip", trip(main, 11.0, 600.0)).put("alternates", alternates))
        assertEquals(listOf(600.0, 900.0, 960.0), routes.map { it.seconds })
        assertEquals(main, routes[0].line)
        assertEquals(other, routes[1].line)
    }
}
