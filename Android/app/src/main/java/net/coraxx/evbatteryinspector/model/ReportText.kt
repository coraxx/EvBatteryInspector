package net.coraxx.evbatteryinspector.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything a car report contains. [net.coraxx.evbatteryinspector.app.ReportRunner] collects it,
 * [ReportText] writes it. The iOS app writes the same text from the same data; both are checked
 * against Tools/replay/report-fixture.json and report-expected.md.
 */
data class ReportData(
    var car: String = "",
    var battery: String = "",
    var note: String = "",
    /** The full VIN as read. It never appears in the text: [ReportText] keeps the first 11 characters. */
    var vin: String? = null,
    var profileID: String = "",
    var profileName: String = "",
    /** The cell type the vehicle file gives, if any. */
    var chemistry: String? = null,
    var demo: Boolean = false,
    var connection: String = "",
    var ati: String = "",
    var at1: String = "",
    var sti: String = "",
    var stdi: String = "",
    var voltage: String = "",
    var flowControl: Boolean = false,
    var requests: Int = 0,
    var answers: Int = 0,
    var completed: Int = 0,
    var milliseconds: Int = 0,
    var longest: Int = 0,
    var problems: List<String> = emptyList(),
    var obdProtocol: String = "",
    var obdLines: List<String> = emptyList(),
    var profileError: String? = null,
    var values: ReportValues? = null,
    var raw: List<String> = emptyList(),
    /** "Other car": the control units that answered the search. */
    var units: List<ReportUnit> = emptyList(),
    /** "Other car": [vehicle file id, result] of one read with each vehicle file's battery unit. */
    var fileChecks: List<List<String>> = emptyList(),
    /** The guided test: the same values read in several situations, in [ReportSituation.ORDER]. */
    var situations: List<ReportSituation> = emptyList(),
    /** "Other car": how the identifiers for the guided test were found, in English. */
    var situationSearch: String = "",
    var app: String = "",
) {
    val averageMs: Int? get() = if (completed > 0) milliseconds / completed else null

    val voltageValue: Double? get() = voltage.uppercase().replace("V", "").trim().toDoubleOrNull()

    val reasons: List<ReportReason>
        get() {
            val out = mutableListOf<ReportReason>()
            if (answers == 0) out += ReportReason.noAnswer
            if (!flowControl) out += ReportReason.noFlowControl
            if (problems.any { p -> SERIOUS_PROBLEMS.any { p.contains(it) } }) out += ReportReason.adapterErrors
            val ms = averageMs
            if (answers > 0 && ms != null && ms > 250) out += ReportReason.slow
            val v = voltageValue
            if (v != null && v < 11.8) out += ReportReason.lowVoltage
            return out
        }

    val verdict: ReportVerdict
        get() {
            val r = reasons
            return when {
                ReportReason.noFlowControl in r -> ReportVerdict.unsuitable
                ReportReason.noAnswer in r -> ReportVerdict.unknown
                ReportReason.adapterErrors in r || ReportReason.slow in r -> ReportVerdict.limited
                else -> ReportVerdict.good
            }
        }

    companion object {
        /** Errors that show the adapter itself struggles; "?", NO DATA or STOPPED do not count. */
        val SERIOUS_PROBLEMS = listOf("BUFFERFULL", "CANERROR", "BUSERROR", "DATAERROR", "RXERROR", "FBERROR", "LVRESET")

        /** Reads the JSON the iOS replay tool reads (Tools/replay/report-fixture.json). */
        fun fromJson(text: String): ReportData {
            val o = JSONObject(text)
            fun str(key: String) = o.optString(key, "")
            fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
            return ReportData(
                car = str("car"), battery = str("battery"), note = str("note"),
                vin = if (o.isNull("vin")) null else o.getString("vin"),
                profileID = str("profileID"), profileName = str("profileName"),
                chemistry = if (o.isNull("chemistry")) null else o.getString("chemistry"), demo = o.optBoolean("demo"),
                connection = str("connection"), ati = str("ati"), at1 = str("at1"), sti = str("sti"), stdi = str("stdi"),
                voltage = str("voltage"), flowControl = o.optBoolean("flowControl"),
                requests = o.optInt("requests"), answers = o.optInt("answers"), completed = o.optInt("completed"),
                milliseconds = o.optInt("milliseconds"), longest = o.optInt("longest"),
                problems = list(o.optJSONArray("problems")),
                obdProtocol = str("obdProtocol"), obdLines = list(o.optJSONArray("obdLines")),
                profileError = if (o.isNull("profileError")) null else o.getString("profileError"),
                values = o.optJSONObject("values")?.let { values(it) },
                raw = list(o.optJSONArray("raw")),
                units = o.optJSONArray("units")?.let { a ->
                    (0 until a.length()).map { i ->
                        val u = a.getJSONObject(i)
                        ReportUnit(u.optString("tx"), u.optString("rx"), u.optString("name"), u.optString("part"), u.optString("supplier"))
                    }
                } ?: emptyList(),
                fileChecks = o.optJSONArray("fileChecks")?.let { a -> (0 until a.length()).map { list(a.getJSONArray(it)) } } ?: emptyList(),
                situations = o.optJSONArray("situations")?.let { a ->
                    (0 until a.length()).map { i ->
                        val s = a.getJSONObject(i)
                        ReportSituation(
                            id = s.optString("id"),
                            values = s.optJSONObject("values")?.let { values(it) },
                            answers = s.optJSONArray("answers")?.let { b -> (0 until b.length()).map { list(b.getJSONArray(it)) } } ?: emptyList(),
                        )
                    }
                } ?: emptyList(),
                situationSearch = str("situationSearch"),
                app = str("app"),
            )
        }

        private fun values(v: JSONObject): ReportValues {
            fun num(key: String) = if (v.isNull(key)) null else v.getDouble(key)
            fun list(a: JSONArray) = (0 until a.length()).map { a.getString(it) }
            val extras = v.optJSONArray("extras")
            return ReportValues(
                soc = num("soc"), socDisplay = num("socDisplay"), soh = num("soh"),
                sohEstimate = v.optBoolean("sohEstimate"), packVoltage = num("packVoltage"), current = num("current"),
                cells = v.optInt("cells"), cellMin = num("cellMin"), cellMax = num("cellMax"),
                temps = v.optInt("temps"), tempMin = num("tempMin"), tempMax = num("tempMax"),
                capacityKWh = num("capacityKWh"), energyKWh = num("energyKWh"), aux12V = num("aux12V"),
                odometerKm = num("odometerKm"), speedKmh = num("speedKmh"),
                extras = (0 until (extras?.length() ?: 0)).map { list(extras!!.getJSONArray(it)) },
            )
        }
    }
}

/** One situation of the guided test (parked, heater on, charging, rolling) and what was read in it. */
data class ReportSituation(
    val id: String = "",
    /** Read with the vehicle file. */
    val values: ReportValues? = null,
    /** "Other car": [request, answer in hex] of every identifier that answered at the start. */
    val answers: List<List<String>> = emptyList(),
) {
    companion object {
        val ORDER = listOf("parked", "heater", "charging", "rolling")
    }
}

/** A control unit that answered the search, with what it says about itself. */
data class ReportUnit(
    val tx: String = "",
    val rx: String = "",
    val name: String = "",
    val part: String = "",
    val supplier: String = "",
)

/** The battery values one reading produced, as far as the vehicle file found them. */
data class ReportValues(
    val soc: Double? = null,
    val socDisplay: Double? = null,
    val soh: Double? = null,
    val sohEstimate: Boolean = false,
    val packVoltage: Double? = null,
    val current: Double? = null,
    val cells: Int = 0,
    val cellMin: Double? = null,
    val cellMax: Double? = null,
    val temps: Int = 0,
    val tempMin: Double? = null,
    val tempMax: Double? = null,
    val capacityKWh: Double? = null,
    val energyKWh: Double? = null,
    val aux12V: Double? = null,
    val odometerKm: Double? = null,
    val speedKmh: Double? = null,
    /** Extra values as [key, value]. */
    val extras: List<List<String>> = emptyList(),
) {
    companion object {
        fun of(s: BatterySnapshot) = ReportValues(
            soc = s.soc, socDisplay = s.socDisplay, soh = s.soh, sohEstimate = s.sohIsEstimate,
            packVoltage = s.packVoltage, current = s.current,
            cells = s.cellVoltages.size, cellMin = s.cellMin, cellMax = s.cellMax,
            temps = s.temperatures.size, tempMin = s.tempMin, tempMax = s.tempMax,
            capacityKWh = s.capacityKWh, energyKWh = s.energyRemainingKWh, aux12V = s.aux12V,
            odometerKm = s.odometerKm, speedKmh = s.speedKmh,
            extras = s.extras.map { listOf(it.key ?: it.label, it.report ?: it.value) },
        )
    }
}

@Suppress("EnumEntryName")
enum class ReportVerdict { good, limited, unsuitable, unknown }

@Suppress("EnumEntryName")
enum class ReportReason { noAnswer, noFlowControl, adapterErrors, slow, lowVoltage }

/** Writes a report as Markdown, always in English so that maintainers can read every report. */
object ReportText {
    const val FORMAT = 1
    /** Stands for removed characters; the preview highlights it. */
    const val MASK = "******"
    /** Requests whose answers identify the car or a control unit; they never go into a report. */
    const val RAW_LIMIT = 40_000
    /** The "Other car" entry: no vehicle file for the car yet. */
    const val OTHER_ID = "other"
    val hiddenRequests = listOf("22F190", "22F18C", "22F198", "22F199", "22F19D", "0902")

    fun maskedVIN(vin: String) = vin.take(11) + MASK

    fun title(d: ReportData): String {
        val car = clean(d.car, 80)
        if (car.isNotEmpty()) return "Car report: $car"
        return "Car report: " + if (d.profileID == OTHER_ID) "unknown car" else d.profileName
    }

    fun markdown(d: ReportData): String {
        val o = mutableListOf<String>()
        o += "## Vehicle"
        o += "- Car: " + orNotGiven(clean(d.car, 80))
        o += "- Battery: " + orNotGiven(clean(d.battery, 40))
        val vin = d.vin
        o += if (vin != null && vin.length == 17) "- VIN: " + maskedVIN(vin) + " (last 6 characters removed)" else "- VIN: not read"
        o += if (d.profileID == OTHER_ID) "- Vehicle file: none, car not in the list yet"
             else "- Vehicle file: ${d.profileID} (${d.profileName})"
        d.chemistry?.takeIf { it.isNotEmpty() }?.let { o += "- Cell type (vehicle file): " + clean(it, 10).uppercase() }
        if (d.demo) o += "- Demo: simulated car, not a real vehicle"
        val note = clean(d.note, 1000, multiline = true)
        if (note.isNotEmpty()) o += listOf("", "### Note", "", note)

        o += listOf("", "## Adapter")
        o += "- Connection: " + d.connection
        o += "- ATI: " + code(d.ati)
        o += "- AT@1: " + code(d.at1)
        o += "- STI: " + code(d.sti)
        o += "- STDI: " + code(d.stdi)
        o += "- 12 V at the OBD port: " + orNotGiven(d.voltage)
        o += "- Flow control commands: " + if (d.flowControl) "supported" else "not supported"
        o += "- Requests: ${d.requests}, answered: ${d.answers}" + (d.averageMs?.let { ", average $it ms" } ?: "")
        o += "- Longest answer: ${d.longest} bytes"
        o += "- Adapter errors: " + problems(d.problems)
        val reasons = d.reasons.joinToString(", ") { it.name }
        o += "- Verdict: **${d.verdict.name}**" + if (reasons.isEmpty()) "" else " ($reasons)"

        o += listOf("", "## Standard OBD-II (7DF 0100)")
        o += "- Protocol: " + orNotGiven(d.obdProtocol)
        val obd = publicLines(d.obdLines, d.vin)
        if (obd.isNotEmpty()) o += listOf("", "```") + obd + listOf("```")

        if (d.profileID == OTHER_ID) {
            o += listOf("", "## Control units")
            o += "- Search: 11-bit 600–7FF and 29-bit 18DAxxF1, tester present (3E00)"
            if (d.units.isEmpty()) {
                o += "- No control unit answered"
            } else {
                o += listOf("", "| Request | Answer | Name (F197) | Part number (F187) | Supplier (F18A) |", "|---|---|---|---|---|")
                for (u in d.units) {
                    o += "| " + listOf(u.tx, u.rx, u.name, u.part, u.supplier).joinToString(" | ") { cell(it) } + " |"
                }
            }
            if (d.fileChecks.isNotEmpty()) {
                o += listOf("", "## Known vehicle files on this car")
                for (c in d.fileChecks) if (c.size == 2) o += "- ${clean(c[0], 40)}: ${clean(c[1], 120)}"
            }
        }

        o += listOf("", "## Vehicle file test")
        o += if (d.profileID == OTHER_ID) "- Result: skipped, no vehicle file for this car yet"
             else "- Result: " + (d.profileError?.let { "failed: " + clean(it, 200) } ?: "OK")
        d.values?.let { o += values(it) }
        val all = publicLines(d.raw, d.vin)
        val raw = fitting(all)
        if (raw.isNotEmpty()) {
            o += listOf("", "<details><summary>Requests and answers (${raw.size})</summary>", "", "```")
            o += raw
            o += "```"
            if (raw.size < all.size) o += listOf("", "${all.size - raw.size} more lines left out to keep the report small.")
            o += listOf("", "</details>")
        }

        o += situations(d)

        o += listOf("", "---", "EV Battery Inspector ${d.app} · report format $FORMAT")
        return scrub(o.joinToString("\n") + "\n", d.vin)
    }

    private fun values(v: ReportValues): List<String> = valueRows(v).map { "- ${it.first}: ${it.second}" }

    /** The values as [name, value], in the order the report lists them. */
    private fun valueRows(v: ReportValues): List<Pair<String, String>> {
        val o = mutableListOf<Pair<String, String>>()
        fun add(name: String, value: Double?, digits: Int, unit: String, suffix: String = "") {
            if (value != null) o += name to "${number(value, digits)} $unit$suffix"
        }
        add("SOC (BMS)", v.soc, 1, "%")
        add("SOC (display)", v.socDisplay, 1, "%")
        add("SOH", v.soh, 1, "%", if (v.sohEstimate) " (estimate)" else "")
        add("Pack voltage", v.packVoltage, 1, "V")
        add("Current", v.current, 1, "A")
        if (v.cells > 0 && v.cellMin != null && v.cellMax != null) {
            o += "Cells" to "${v.cells}, ${number(v.cellMin, 3)}–${number(v.cellMax, 3)} V"
        }
        if (v.tempMin != null && v.tempMax != null) {
            o += if (v.temps > 0) "Temperature sensors" to "${v.temps}, ${number(v.tempMin, 1)}–${number(v.tempMax, 1)} °C"
            else "Temperature" to "${number(v.tempMin, 1)}–${number(v.tempMax, 1)} °C"
        }
        add("Capacity", v.capacityKWh, 1, "kWh")
        add("Energy left", v.energyKWh, 1, "kWh")
        add("12 V battery", v.aux12V, 2, "V")
        add("Odometer", v.odometerKm, 0, "km")
        add("Speed", v.speedKmh, 1, "km/h")
        for (pair in v.extras) if (pair.size == 2) o += clean(pair[0], 60) to clean(pair[1], 80)
        return o
    }

    val situationTitles = mapOf("parked" to "Parked, ignition on", "heater" to "Heater or A/C on",
                                "charging" to "Charging", "rolling" to "Rolling")
    val situationColumns = mapOf("parked" to "Parked", "heater" to "Heater", "charging" to "Charging", "rolling" to "Rolling")
    /** At most this many rows of changed bytes, at most 4 ranges per identifier, at most 8 bytes shown per range. */
    const val MAX_CHANGE_ROWS = 150
    /** At most this many identifiers in the list of answers, each with at most 32 bytes. */
    const val MAX_ANSWER_LINES = 200

    /** The guided test: which values changed between the situations. */
    private fun situations(d: ReportData): List<String> {
        val list = d.situations
        if (list.isEmpty()) return emptyList()
        val o = mutableListOf("", "## Situations")
        o += "- Read: " + list.joinToString("; ") { situationTitles[it.id] ?: clean(it.id, 20) }
        if (d.situationSearch.isNotEmpty()) o += "- Search: " + clean(d.situationSearch, 300)

        // Every identifier that answered, in the order they were first read, without the ones
        // that identify the car.
        val tail = vinTailHex(d.vin)
        val all = mutableListOf<String>()
        for (s in list) for (a in s.answers) if (a.size == 2 && a[0] !in all) all += a[0]
        val keys = all.filter { key ->
            val request = key.split(" ").last()
            if (hiddenRequests.any { request.uppercase().startsWith(it) }) return@filter false
            if (tail == null) return@filter true
            list.none { s -> s.answers.any { it.size == 2 && it[0] == key && it[1].uppercase().contains(tail) } }
        }
        fun answer(s: ReportSituation, key: String): IntArray? =
            s.answers.firstOrNull { it.size == 2 && it[0] == key }?.let { bytes(it[1]) }
        if (keys.isNotEmpty()) o += "- Identifiers that answered: ${keys.size}"

        val header = "| " + list.joinToString(" | ") { situationColumns[it.id] ?: clean(it.id, 20) } + " |"
        val rule = "|---".repeat(list.size)
        if (list.size < 2) {
            o += "- Only one situation read, nothing to compare"
        } else {
            if (list.any { it.values != null }) {
                val rows = list.map { s -> s.values?.let(::valueRows) ?: emptyList() }
                val names = mutableListOf<String>()
                for (r in rows) for ((name, _) in r) if (name !in names) names += name
                val table = mutableListOf<String>()
                for (name in names) {
                    val cells = rows.map { r -> r.firstOrNull { it.first == name }?.second ?: "–" }
                    if (cells.toSet().size > 1) table += "| " + (listOf(name) + cells).joinToString(" | ") { cell(it) } + " |"
                }
                if (table.isEmpty()) o += "- No value changed between the situations"
                else o += listOf("", "Values that changed:", "", "| Value $header", "|---$rule|") + table
            }
            if (keys.isNotEmpty()) {
                val table = mutableListOf<String>()
                var left = 0
                for (key in keys) {
                    val answers = list.map { answer(it, key) }
                    val present = answers.filterNotNull()
                    if (present.size < 2) continue
                    val length = present.maxOf { it.size }
                    val changed = (0 until length).filter { i -> present.map { if (i < it.size) it[i] else -1 }.toSet().size > 1 }
                    val ranges = mutableListOf<IntRange>()
                    for (i in changed) {
                        val last = ranges.lastOrNull()
                        if (last != null && last.last == i - 1) ranges[ranges.size - 1] = last.first..i else ranges += i..i
                    }
                    for ((n, r) in ranges.withIndex()) {
                        if (n >= 4 || table.size >= MAX_CHANGE_ROWS) { left += 1; continue }
                        val end = minOf(r.last, r.first + 7)
                        val label = if (r.first == r.last) "${r.first}" else "${r.first}–${r.last}"
                        val cells = answers.map { a ->
                            if (a == null || a.size <= r.first) "–"
                            else hex(a.slice(r.first..minOf(end, a.size - 1))) + if (r.last > end) "…" else ""
                        }
                        table += "| " + (listOf(key, label) + cells).joinToString(" | ") { cell(it) } + " |"
                    }
                }
                if (table.isEmpty()) {
                    o += "- No answer changed between the situations"
                } else {
                    o += listOf("", "Bytes that changed, counted from 0 after the echoed request:", "",
                                "| Request | Bytes $header", "|---|---$rule|") + table
                    if (left > 0) o += listOf("", "$left more changed byte ranges left out to keep the report small.")
                }
            }
        }

        if (keys.isNotEmpty()) {
            val lines = mutableListOf<String>()
            for (key in keys.take(MAX_ANSWER_LINES)) {
                val a = list.firstNotNullOfOrNull { answer(it, key) } ?: continue
                lines += key + ": " + hex(a.take(32)) + if (a.size > 32) "…" else ""
            }
            o += listOf("", "<details><summary>Answers in the first situation they were read (${keys.size})</summary>", "", "```")
            o += lines
            o += "```"
            if (keys.size > MAX_ANSWER_LINES) o += listOf("", "${keys.size - MAX_ANSWER_LINES} more identifiers left out to keep the report small.")
            o += listOf("", "</details>")
        }
        return o
    }

    /** The last 6 characters of the VIN as the hex of their ASCII codes, as they appear in answers. */
    fun vinTailHex(vin: String?): String? =
        if (vin != null && vin.length == 17) vin.takeLast(6).map { String.format("%02X", it.code) }.joinToString("") else null

    fun bytes(hex: String): IntArray {
        val chars = hex.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        return IntArray(chars.length / 2) { chars.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    fun hex(bytes: Iterable<Int>): String = bytes.joinToString("") { String.format("%02X", it) }
    fun hex(bytes: IntArray): String = hex(bytes.asIterable())

    /**
     * The first raw lines that fit into [RAW_LIMIT] bytes. GitHub takes at most 65536 characters
     * per issue, and the rest of the report stays well below 20000.
     */
    fun fitting(lines: List<String>): List<String> {
        var used = 0
        val out = mutableListOf<String>()
        for (line in lines) {
            used += line.toByteArray(Charsets.UTF_8).size + 1
            if (used > RAW_LIMIT) break
            out += line
        }
        return out
    }

    private val framePrefix = Regex("\\b[0-9A-F]:")

    /** Raw lines ("> request  < answer") without the ones that could identify the car. */
    fun publicLines(lines: List<String>, vin: String?): List<String> {
        val tailHex = vinTailHex(vin)
        return lines.filter { line ->
            if (line.startsWith("> ")) {
                val command = line.drop(2).takeWhile { it != '<' }.replace(" ", "").uppercase()
                if (hiddenRequests.any { command.startsWith(it) }) return@filter false
            }
            if (tailHex != null) {
                val squeezed = framePrefix.replace(line.uppercase(), "")
                    .filter { it in '0'..'9' || it in 'A'..'F' }
                if (squeezed.contains(tailHex)) return@filter false
            }
            true
        }.map { it.take(2000).replace("```", "'''") }
    }

    /** Last safety net: the full VIN must never be in the text, wherever it came from. */
    fun scrub(text: String, vin: String?): String {
        if (vin == null || vin.length != 17) return text
        return text.replace(vin, maskedVIN(vin), ignoreCase = true)
    }

    private fun problems(list: List<String>): String {
        if (list.isEmpty()) return "none"
        val counts = LinkedHashMap<String, Int>()
        for (p in list) counts[p] = (counts[p] ?: 0) + 1
        return counts.entries.joinToString(", ") { "${clean(it.key, 40)} (${it.value})" }
    }

    fun clean(text: String, limit: Int, multiline: Boolean = false): String {
        var s = text.replace("\r", "")
        if (!multiline) s = s.replace("\n", " ")
        s = s.replace("```", "'''").trim()
        return s.take(limit)
    }

    private fun code(text: String): String {
        val s = clean(text, 120)
        return if (s.isEmpty()) "–" else "`" + s.replace("`", "'") + "`"
    }

    private fun cell(text: String): String = clean(text, 40).replace("|", "/").ifEmpty { "–" }

    private fun orNotGiven(text: String) = text.ifEmpty { "not given" }

    /**
     * Rounds half away from zero and writes the digits itself, so that iOS and Android print
     * exactly the same (their format functions round exact halves differently).
     */
    fun number(value: Double, digits: Int): String {
        var scale = 1.0
        repeat(digits) { scale *= 10 }
        val n = Math.floor(Math.abs(value) * scale + 0.5).toLong()
        var s = n.toString()
        if (digits > 0) {
            while (s.length <= digits) s = "0$s"
            s = s.substring(0, s.length - digits) + "." + s.substring(s.length - digits)
        }
        return if (value < 0 && n != 0L) "-$s" else s
    }
}
