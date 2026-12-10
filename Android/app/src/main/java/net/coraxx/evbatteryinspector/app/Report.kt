package net.coraxx.evbatteryinspector.app

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.ReportData
import net.coraxx.evbatteryinspector.model.ReportText
import net.coraxx.evbatteryinspector.model.ReportUnit
import net.coraxx.evbatteryinspector.model.ReportValues
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError
import net.coraxx.evbatteryinspector.vehicles.ProfileInfo
import net.coraxx.evbatteryinspector.vehicles.VehicleProfile
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Collects a car report: adapter check, the standard OBD-II question and one reading with the
 * chosen vehicle file. Sends only reading requests; the adapter answers the AT and ST commands.
 */
object ReportRunner {
    suspend fun run(
        client: ElmClient, info: ProfileInfo, profile: VehicleProfile, connection: String,
        demo: Boolean, appVersion: String, step: (String) -> Unit,
    ): ReportData {
        val d = ReportData(
            profileID = info.id, profileName = info.name, chemistry = info.chemistry, demo = demo, connection = connection,
            app = "$appVersion · Android ${Build.VERSION.RELEASE}",
        )
        client.stats = ElmClient.Stats()

        // 1. What the adapter is and whether it can set up long answers.
        step(L.reportStep1)
        try {
            d.ati = client.reset()
            d.at1 = answer(client, "AT@1")
            d.sti = answer(client, "STI")
            d.stdi = answer(client, "STDI")
            d.voltage = answer(client, "ATRV")
            var flow = true
            for (command in listOf("ATFCSH7E0", "ATFCSD300000", "ATFCSM1")) {
                try { client.at(command) } catch (e: ObdError) { flow = false }
            }
            d.flowControl = flow
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // The adapter stopped answering; the next steps fail too and say why.
        }

        // 2. Which control units answer the standard OBD-II question. A listen-only vehicle
        // file promises to send nothing to the car, so it skips this.
        step(L.reportStep2)
        if (!info.listenOnly) {
            try {
                client.reset()
                client.at("ATSP0")
                client.at("ATH1")
                val raw = client.send("0100", timeout = 15.0)
                d.obdLines = raw.split('\r', '\n').map { it.trim() }
                    .filter { it.isNotEmpty() && !it.uppercase().startsWith("SEARCHING") }
                // Sent raw to see every control unit; count it like the other requests, since for
                // a car without a vehicle file it may be the only one the car answers.
                client.stats.requests += 1
                if (d.obdLines.any { it.replace(" ", "").uppercase().contains("4100") }) client.stats.answers += 1
                d.obdProtocol = answer(client, "ATDPN")
                client.at("ATH0")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                d.obdLines = d.obdLines + ("! " + describe(e))
            }
        }

        // 3. One complete reading with the vehicle file, with every request and answer.
        // "Other car" has no vehicle file, so there is nothing to test.
        if (!info.adapterOnly) {
            step(L.reportStep3)
            val captured = mutableListOf<String>()
            val previousLog = client.log
            client.log = { line ->
                previousLog(line)
                captured += line
            }
            try {
                profile.setup(client)
                val s = profile.poll(client, BatterySnapshot(), 0)
                d.values = ReportValues.of(s)
                d.vin = s.vin
                d.profileError = null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                d.profileError = describe(e)
            } finally {
                client.log = previousLog
            }
            d.raw = captured.take(300)
        }

        // 3. "Other car": which control units answer, what they are, and whether one of the
        // vehicle files already fits.
        if (info.adapterOnly) {
            step(L.reportStepUnits)
            d.units = UnitSearch.units(client)
            d.fileChecks = UnitSearch.fileChecks(client, ProfileInfo.all)
        }

        if (d.vin == null && !info.listenOnly) d.vin = obdVIN(client)

        val stats = client.stats
        d.requests = stats.requests
        d.answers = stats.answers
        d.completed = stats.completed
        d.milliseconds = Math.round(stats.seconds * 1000).toInt()
        d.longest = stats.longest
        d.problems = stats.problems.toList()
        return d
    }

    /** The VIN through standard OBD-II (service 09), for cars the vehicle file does not know. */
    private suspend fun obdVIN(client: ElmClient): String? = try {
        client.reset()
        client.at("ATSP0")
        val bytes = client.request("0902", timeout = 8.0)
        if (bytes.size >= 20 && bytes[0] == 0x49 && bytes[1] == 0x02) {
            val text = bytes.drop(3).filter { it in 0x30..0x39 || it in 0x41..0x5A }.map { it.toChar() }.joinToString("")
            if (text.length == 17) text else null
        } else null
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        null
    }

    private suspend fun answer(client: ElmClient, command: String): String =
        client.send(command).split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

    /** English error text for the report, whatever language the app shows. */
    fun describe(error: Throwable): String = when (error) {
        is ObdError.Timeout -> "timeout"
        is ObdError.NotConnected -> "not connected"
        is ObdError.Adapter -> "adapter: " + error.text
        is ObdError.Negative -> String.format("refused (NRC %02X)", error.code)
        is ObdError.NoData -> "no data"
        is ObdError.Malformed -> "unexpected answer: " + error.text
        else -> error.toString()
    }
}

/**
 * Finds the control units of a car nobody has described yet. It only sends "tester present"
 * (3E00) and reads identification (service 22), both reading services.
 */
object UnitSearch {
    private class Found(val tx: String, val rx: String, val protocol: String)

    const val MAX_UNITS = 24

    suspend fun units(client: ElmClient): List<ReportUnit> {
        val found = mutableListOf<Found>()
        try {
            client.reset()
            client.at("ATH1")
            client.at("ATAT0")
            client.at("ATST19")         // 100 ms: an absent unit costs little
            // 11-bit: every request address 600–7FF, answers from anywhere in 600–7FF.
            client.at("ATSP6")
            client.at("ATCF600")
            client.at("ATCM600")
            for (id in 0x600..0x7FF) {
                if (id == 0x7DF) continue
                if (!currentCoroutineContext().isActive || found.size >= MAX_UNITS) break
                val tx = String.format("%03X", id)
                client.at("ATSH$tx")
                answerer(client, 3)?.let { found += Found(tx, it, "6") }
            }
            // 29-bit normal addressing: 18DA<unit>F1, answers 18DAF1<unit>.
            client.at("ATSP7")
            client.at("ATCF18DAF100")
            client.at("ATCM1FFFFF00")
            for (unit in 0..0xFF) {
                if (unit == 0xF1) continue
                if (!currentCoroutineContext().isActive || found.size >= MAX_UNITS) break
                val tx = String.format("18DA%02XF1", unit)
                client.at("ATSH$tx")
                answerer(client, 8)?.let { found += Found(tx, it, "7") }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // The adapter stopped answering: report what was found so far.
        }

        if (found.isEmpty()) return emptyList()
        try { client.reset() } catch (e: Exception) {
            if (e is CancellationException) throw e
            return found.map { ReportUnit(it.tx, it.rx) }
        }
        var current = ""
        return found.map { f ->
            var u = ReportUnit(f.tx, f.rx)
            try {
                if (f.protocol != current) {
                    client.at("ATSP" + f.protocol)
                    current = f.protocol
                }
                client.target(f.tx, f.rx)
                u = u.copy(name = text(client, 0xF197), part = text(client, 0xF187), supplier = text(client, 0xF18A))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
            u
        }
    }

    /** Reads the first value of every vehicle file from its control unit: an answer means the file may fit this car. */
    suspend fun fileChecks(client: ElmClient, infos: List<ProfileInfo>): List<List<String>> {
        val out = mutableListOf<List<String>>()
        try { client.reset() } catch (e: Exception) {
            if (e is CancellationException) throw e
            return out
        }
        var current = ""
        for (info in infos) {
            val p = info.probe ?: continue
            val what = "${p.unit} ${p.tx} " + String.format("%04X", p.did)
            try {
                if (p.protocol != current) {
                    client.at("ATSP" + p.protocol)
                    current = p.protocol
                }
                client.target(p.tx, p.rx)
                val data = client.readDID(p.did)
                out += listOf(info.id, "$what: answers (${data.size} bytes)")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                out += listOf(info.id, "$what: " + ReportRunner.describe(e))
            }
        }
        return out
    }

    /** The address of the unit that answered "tester present", positively or with a refusal. */
    private suspend fun answerer(client: ElmClient, idLength: Int): String? {
        val raw = try { client.send("3E00", timeout = 2.0) } catch (e: Exception) {
            if (e is CancellationException) throw e
            return null
        }
        for (line in raw.split('\r', '\n')) {
            val s = line.replace(" ", "").uppercase()
            if (s.length < idLength + 6 || !s.all { it.isDigit() || it in 'A'..'F' }) continue
            val data = s.substring(idLength + 2)    // the address, then the length byte
            if (data.startsWith("7E") || data.startsWith("7F3E")) return s.take(idLength)
        }
        return null
    }

    private suspend fun text(client: ElmClient, did: Int): String {
        val data = try { client.readDID(did) } catch (e: Exception) {
            if (e is CancellationException) throw e
            return ""
        }
        return data.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim().take(40)
    }
}

/**
 * The guided part of a report: reads the same things in several situations (parked, heater on,
 * charging, rolling), so that the report shows what changes. Uses only reading services (01, 22).
 */
object SituationReader {
    /** One identifier of one control unit. */
    data class Target(val protocol: String, val tx: String, val rx: String, val request: String) {
        val key: String get() = "$tx $request"
    }

    /** Standard OBD-II values: speed, control module voltage, outside temperature, hybrid/EV battery left, odometer. */
    val STANDARD_PIDS = listOf("010D", "0142", "0146", "015B", "01A6")
    /** Where the thorough search looks; the identification range F1xx is left out on purpose. */
    val THOROUGH_RANGES = listOf(0x0100..0x02FF, 0x1E00..0x1EFF, 0x2000..0x21FF, 0x4800..0x49FF, 0xD000..0xDFFF)
    const val THOROUGH_TEXT = "0100–02FF, 1E00–1EFF, 2000–21FF, 4800–49FF, D000–DFFF"
    /** Words in a control unit's name (F197) that point to the battery or the drive. */
    val DRIVE_WORDS = listOf("BMS", "BATT", "BECM", "HVB", "BMU", "LBC", "EVC", "VCU", "OBC", "CHARG", "INVERT",
                             "MOTOR", "MCU", "DCDC", "DC/DC", "HV")
    const val MAX_THOROUGH_UNITS = 6
    const val MAX_TARGETS = 300

    /**
     * The quick search: every identifier a vehicle file reads, and the standard values from the
     * control unit that answered 0100 first.
     */
    fun quickTargets(infos: List<ProfileInfo>, obdProtocol: String, obdLines: List<String>): List<Target> {
        val out = mutableListOf<Target>()
        val p = obdProtocol.uppercase().replace("A", "")
        val unit = obdLines.firstOrNull()?.split(" ")?.firstOrNull()?.let(::standardUnit)
        if (unit != null && p in listOf("6", "7", "8", "9")) out += STANDARD_PIDS.map { Target(p, unit.first, unit.second, it) }
        for (info in infos) for (r in info.reads) {
            val t = Target(r.protocol, r.tx, r.rx, String.format("22%04X", r.did))
            if (t !in out) out += t
        }
        return out
    }

    /** Request and answer address of the unit whose answer starts with this header. */
    fun standardUnit(header: String): Pair<String, String>? {
        val h = header.uppercase()
        val id = h.toIntOrNull(16)
        if (h.length == 3 && id != null && id in 0x7E8..0x7EF) return String.format("%03X", id - 8) to h
        if (h.length == 8 && h.startsWith("18DAF1")) return "18DA" + h.takeLast(2) + "F1" to h
        return null
    }

    /** The units the thorough search looks at: the ones named like battery or drive units, or the first ones found when none has a telling name. */
    fun thoroughUnits(units: List<ReportUnit>): List<ReportUnit> {
        val named = units.filter { u -> DRIVE_WORDS.any { u.name.uppercase().contains(it) } }
        return (named.ifEmpty { units }).take(MAX_THOROUGH_UNITS)
    }

    /** The targets that answer positively. */
    suspend fun discover(client: ElmClient, targets: List<Target>): List<Target> {
        val answered = read(client, targets, fast = true).map { it[0] }.toSet()
        return targets.filter { it.key in answered }
    }

    /** The thorough search: every identifier in [THOROUGH_RANGES] of the given units. [stop] ends it early with what was found so far. */
    suspend fun search(client: ElmClient, units: List<ReportUnit>, stop: () -> Boolean,
                       progress: (Int, Int, String) -> Unit): List<Target> {
        val out = mutableListOf<Target>()
        for ((i, u) in units.withIndex()) {
            val p = if (u.tx.length == 3) "6" else "7"
            try {
                client.reset()
                client.at("ATSP$p")
                client.at("ATAT0")
                client.at("ATST32")
                client.target(u.tx, u.rx)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                continue
            }
            // A unit that stays silent for 64 requests in a row is skipped.
            var silent = 0
            search@ for (range in THOROUGH_RANGES) {
                for (did in range) {
                    if (stop() || out.size >= MAX_TARGETS) return out
                    if (did % 32 == 0) progress(i + 1, units.size, u.tx + " " + String.format("%04X", did))
                    try {
                        client.readDID(did)
                        out += Target(p, u.tx, u.rx, String.format("22%04X", did))
                        silent = 0
                    } catch (e: ObdError.Negative) {
                        silent = 0
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        silent += 1
                        if (silent >= 64) break@search
                    }
                }
            }
        }
        return out
    }

    /**
     * Reads every target once and returns [request, answer in hex] for each positive answer.
     * [fast] waits only 200 ms for units that do not answer.
     */
    suspend fun read(client: ElmClient, targets: List<Target>, fast: Boolean = false): List<List<String>> {
        val out = mutableListOf<List<String>>()
        try {
            client.reset()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return out
        }
        if (fast) {
            for (command in listOf("ATAT0", "ATST32")) try { client.at(command) } catch (e: ObdError) {}
        }
        var protocol = ""
        var unit = ""
        for (t in targets) {
            try {
                if (t.protocol != protocol) {
                    client.at("ATSP" + t.protocol)
                    protocol = t.protocol
                    unit = ""
                }
                if (t.tx + t.rx != unit) {
                    client.target(t.tx, t.rx)
                    unit = t.tx + t.rx
                }
                val bytes = client.request(t.request)
                val sent = ReportText.bytes(t.request)
                if (sent.isEmpty() || bytes.size < sent.size || bytes[0] != sent[0] + 0x40 ||
                    (1 until sent.size).any { bytes[it] != sent[it] }) continue
                out += listOf(t.key, ReportText.hex(bytes.copyOfRange(sent.size, bytes.size)))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
        return out
    }
}

/**
 * Sends a report to the report server, which turns it into a public GitHub issue.
 * This is the only thing the app ever sends to the internet, and only when the user taps Send.
 */
object ReportSender {
    const val ENDPOINT = "https://report.evbi.coraxx.net/v1/reports"

    class Failure(message: String) : Exception(message)

    /** Returns the address of the new issue, if the server tells it. */
    suspend fun send(data: ReportData, appVersion: String): String? = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("format", ReportText.FORMAT)
            .put("title", ReportText.title(data))
            .put("body", ReportText.markdown(data))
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
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val json = try { JSONObject(text) } catch (e: Exception) { null }
            if (status !in 200..299) throw Failure(json?.optString("error")?.takeIf { it.isNotEmpty() } ?: "HTTP $status")
            json?.optString("url")?.takeIf { it.isNotEmpty() }
        } finally {
            connection.disconnect()
        }
    }
}
