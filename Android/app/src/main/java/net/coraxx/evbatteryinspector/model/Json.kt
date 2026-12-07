package net.coraxx.evbatteryinspector.model

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Small helpers so the files match what the iOS app writes (JSONEncoder, ISO 8601 dates,
// missing values left out).

fun isoDate(ms: Long): String = Instant.ofEpochSecond(ms / 1000).toString()

fun parseIsoDate(text: String): Long? = try { Instant.parse(text).toEpochMilli() } catch (_: Exception) { null }

/** "2026-11-23T10-42-00" style stamp in local time for file names, like the iOS app. */
fun fileStamp(ms: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms))

fun JSONObject.putOpt(key: String, value: Double?): JSONObject {
    if (value != null && !value.isNaN() && !value.isInfinite()) put(key, value)
    return this
}

fun JSONObject.putOpt(key: String, value: String?): JSONObject {
    if (value != null) put(key, value)
    return this
}

fun JSONObject.double(key: String): Double? = if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null
fun JSONObject.string(key: String): String? = if (has(key) && !isNull(key)) optString(key) else null

fun JSONArray.ints(): List<Int> = (0 until length()).map { getInt(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
fun List<Int>.toJson(): JSONArray = JSONArray().also { a -> forEach { a.put(it) } }
