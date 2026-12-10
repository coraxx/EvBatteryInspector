package net.coraxx.evbatteryinspector.vehicles

import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.ReportText
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.model.s16
import net.coraxx.evbatteryinspector.model.s32
import net.coraxx.evbatteryinspector.model.u16
import net.coraxx.evbatteryinspector.model.u32
import net.coraxx.evbatteryinspector.model.u8
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * One vehicle file from vehicles/<id>.vehicle.json, shared with the iOS app
 * (VehicleDefinition.swift). The format is described in vehicles/README.md.
 */
class VehicleDefinition(
    val id: String,
    val engine: String,
    val name: String,
    val models: String,
    val status: String,
    val note: Map<String, String>,
    /** Where the identifiers come from, shown under About. */
    val sources: List<String>,
    val nominalOptions: List<Double>,
    /** `lfp`, `nmc` or `nca` when every battery the file covers has that cell type. */
    val chemistry: String?,
    /** Typical mass of the car ready to drive in kg, for the arrival forecast. */
    val massKg: Double?,
    val scanTx: String,
    val scanRx: String,
    val scanProtocol: String,
    val demoKind: String,
    val demoCells: Int?,
    val demoTemps: Int?,
    val demoLfp: Boolean?,
    val units: Map<String, ControlUnit>,
    val setup: List<Step>,
    val poll: List<Step>,
    val derived: List<Derived>,
) {
    class ControlUnit(val protocol: String, val tx: String, val rx: String)

    class Output(
        val type: String, val at: Int, val mul: Double, val div: Double, val add: Double, val abs: Boolean,
        val times: String?, val needs: String?, val raw: List<Double?>?, val value: List<Double?>?,
        val skipRaw: List<Double>?, val clamp: List<Double>?, val target: String?, val extra: List<String>?,
        val decimals: Int, val unit: String, val map: Map<String, String>?, val mapOther: String?, val format: String?,
        /** Lists: at most this many values, starting at [at]. */
        val count: Int?,
        /** Lists: add to the list an earlier step set in the same cycle instead of replacing it. */
        val append: Boolean,
    )

    class Step(
        val unit: String, val did: Int?, val vin: Boolean, val every: Int, val unless: String?,
        val retryAfter: String?, val series: List<Int>?, val remember: Boolean, val item: Output?, val outputs: List<Output>,
    )

    class Derived(
        val target: String, val op: String, val from: List<String>, val mul: Double, val add: Double,
        val clamp: List<Double>?, val estimate: Boolean, val `when`: String,
    )

    companion object {
        fun parse(text: String): VehicleDefinition {
            val o = JSONObject(text)
            val scan = o.getJSONObject("scan")
            val demo = o.getJSONObject("demo")
            val units = o.optJSONObject("units")?.let { u ->
                u.keys().asSequence().associateWith { k ->
                    val x = u.getJSONObject(k)
                    ControlUnit(x.getString("protocol"), x.getString("tx"), x.getString("rx"))
                }
            } ?: emptyMap()
            return VehicleDefinition(
                id = o.getString("id"),
                engine = o.getString("engine"),
                name = o.getString("name"),
                models = o.getString("models"),
                status = o.getString("status"),
                note = o.optJSONObject("note")?.let { n -> n.keys().asSequence().associateWith { n.getString(it) } } ?: emptyMap(),
                sources = o.optJSONArray("sources")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                nominalOptions = o.optJSONArray("nominalOptions")?.doubles() ?: emptyList(),
                chemistry = o.optString("chemistry").takeIf { it.isNotEmpty() },
                massKg = if (o.has("massKg")) o.getDouble("massKg") else null,
                scanTx = scan.getString("tx"),
                scanRx = scan.getString("rx"),
                scanProtocol = scan.getString("protocol"),
                demoKind = demo.getString("kind"),
                demoCells = if (demo.has("cells")) demo.getInt("cells") else null,
                demoTemps = if (demo.has("temps")) demo.getInt("temps") else null,
                demoLfp = if (demo.has("lfp")) demo.getBoolean("lfp") else null,
                units = units,
                setup = o.optJSONArray("setup")?.objects()?.map(::step) ?: emptyList(),
                poll = o.optJSONArray("poll")?.objects()?.map(::step) ?: emptyList(),
                derived = o.optJSONArray("derived")?.objects()?.map(::derived) ?: emptyList(),
            )
        }

        private fun step(o: JSONObject) = Step(
            unit = o.getString("unit"),
            did = o.optString("did").takeIf { it.isNotEmpty() }?.toInt(16),
            vin = o.optBoolean("vin", false),
            every = o.optInt("every", 1),
            unless = o.optString("unless").takeIf { it.isNotEmpty() },
            retryAfter = o.optString("retryAfter").takeIf { it.isNotEmpty() },
            series = o.optJSONArray("series")?.let { ranges ->
                (0 until ranges.length()).flatMap { i ->
                    val r = ranges.getJSONArray(i)
                    if (r.length() != 2) emptyList() else (r.getString(0).toInt(16)..r.getString(1).toInt(16)).toList()
                }
            },
            remember = o.optBoolean("remember", false),
            item = o.optJSONObject("item")?.let(::output),
            outputs = o.optJSONArray("outputs")?.objects()?.map(::output) ?: emptyList(),
        )

        private fun output(o: JSONObject) = Output(
            type = o.getString("type"),
            at = o.optInt("at", 0),
            mul = o.optDouble("mul", 1.0),
            div = o.optDouble("div", 1.0),
            add = o.optDouble("add", 0.0),
            abs = o.optBoolean("abs", false),
            times = o.optString("times").takeIf { it.isNotEmpty() },
            needs = o.optString("needs").takeIf { it.isNotEmpty() },
            raw = o.optJSONArray("raw")?.optionalDoubles(),
            value = o.optJSONArray("value")?.optionalDoubles(),
            skipRaw = o.optJSONArray("skipRaw")?.doubles(),
            clamp = o.optJSONArray("clamp")?.doubles(),
            target = o.optString("target").takeIf { it.isNotEmpty() },
            extra = o.optJSONArray("extra")?.let { a -> (0 until a.length()).map { a.getString(it) } },
            decimals = o.optInt("decimals", 1),
            unit = o.optString("unit"),
            map = o.optJSONObject("map")?.let { m -> m.keys().asSequence().associateWith { m.getString(it) } },
            mapOther = o.optString("mapOther").takeIf { it.isNotEmpty() },
            format = o.optString("format").takeIf { it.isNotEmpty() },
            count = if (o.has("count")) o.getInt("count") else null,
            append = o.optBoolean("append", false),
        )

        private fun derived(o: JSONObject) = Derived(
            target = o.getString("target"),
            op = o.getString("op"),
            from = o.optJSONArray("from")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf(o.getString("from")),
            mul = o.optDouble("mul", 1.0),
            add = o.optDouble("add", 0.0),
            clamp = o.optJSONArray("clamp")?.doubles(),
            estimate = o.optBoolean("estimate", false),
            `when` = o.optString("when").ifEmpty { "missing" },
        )

        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        private fun JSONArray.doubles() = (0 until length()).map { getDouble(it) }
        private fun JSONArray.optionalDoubles() = (0 until length()).map { if (isNull(it)) null else getDouble(it) }
    }
}

/** Group and label names for extra values, from vehicles/labels.json. */
class LabelCatalog(private val groups: Map<String, Map<String, String>>, private val labels: Map<String, Map<String, String>>) {
    fun group(key: String) = pick(groups[key]) ?: key
    fun label(key: String) = pick(labels[key]) ?: key
    /** The English name, for the car report. */
    fun englishLabel(key: String) = labels[key]?.get("en") ?: key

    private fun pick(names: Map<String, String>?): String? =
        names?.let { it[language] ?: it["en"] ?: it.values.firstOrNull() }

    companion object {
        var shared = LabelCatalog(emptyMap(), emptyMap())
        var languageOverride: String? = null

        /** The language extras are shown in: the phone's; a name missing in it falls back to English. */
        val language: String get() = languageOverride ?: Locale.getDefault().language

        fun parse(text: String): LabelCatalog {
            val o = JSONObject(text)
            fun names(key: String): Map<String, Map<String, String>> {
                val g = o.optJSONObject(key) ?: return emptyMap()
                return g.keys().asSequence().associateWith { k ->
                    val n = g.getJSONObject(k)
                    n.keys().asSequence().associateWith { n.getString(it) }
                }
            }
            return LabelCatalog(names("groups"), names("labels"))
        }
    }
}

/** Reads a vehicle as its file describes it; mirrors DefinitionProfile in VehicleDefinition.swift. */
class DefinitionProfile(
    private val def: VehicleDefinition,
    private val nominalKWh: Double?,
    private val labels: LabelCatalog = LabelCatalog.shared,
) : UdsProfileBase(), VehicleProfile {
    private var currentUnit: String? = null
    private var currentProtocol: String? = null
    /** Values read during setup, applied to every snapshot. */
    private var constants = BatterySnapshot()
    private var constantFields = listOf<String>()
    /** Identifiers that answered, per series step, once the first pass is done. */
    private val present = mutableMapOf<Int, List<Int>>()
    /** Fields set during the current cycle, for "unless" and derived "missing". */
    private val setNow = mutableSetOf<String>()

    override suspend fun setup(client: ElmClient) {
        client.reset()
        forgetUnsupported()
        currentUnit = null
        currentProtocol = null
        present.clear()
        constants = BatterySnapshot()
        val fields = mutableListOf<String>()

        for (step in def.setup) {
            select(step.unit, client)
            if (step.vin) {
                constants.vin = client.readVIN()
                continue
            }
            val did = step.did ?: continue
            var data = try { client.readDID(did) } catch (_: ObdError) { null }
            if (data == null && step.retryAfter != null) {
                try { client.request(step.retryAfter) } catch (_: ObdError) {}
                data = try { client.readDID(did) } catch (_: ObdError) { null }
            }
            data ?: continue
            setNow.clear()
            for (output in step.outputs) apply(output, data, constants)
            fields += setNow
        }
        constantFields = fields
    }

    override suspend fun poll(client: ElmClient, previous: BatterySnapshot, cycle: Int): BatterySnapshot {
        val s = previous.copy()
        s.timestamp = System.currentTimeMillis()
        successes = 0
        setNow.clear()
        s.vin = constants.vin ?: s.vin
        for (field in constantFields) copy(field, constants, s)
        for (m in constants.extras) s.set(m.group, m.label, m.value, m.groupKey, m.key)
        setNow.clear()
        setNow += constantFields

        def.poll.forEachIndexed { index, step ->
            if (cycle % maxOf(1, step.every) != 0) return@forEachIndexed
            if (step.unless != null && step.unless in setNow) return@forEachIndexed
            select(step.unit, client)
            val item = step.item
            if (step.series != null && item != null) {
                readSeries(index, step.series, item, step.remember, client, s)
            } else {
                val did = step.did ?: return@forEachIndexed
                val data = read(client, did) ?: return@forEachIndexed
                for (output in step.outputs) apply(output, data, s)
            }
        }

        for (d in def.derived) derive(d, s)
        if (successes == 0) throw ObdError.NoData
        return s
    }

    private suspend fun select(name: String, client: ElmClient) {
        if (name == currentUnit) return
        val unit = def.units[name] ?: return
        if (unit.protocol != currentProtocol) {
            client.at("ATSP" + unit.protocol)
            currentProtocol = unit.protocol
        }
        client.target(unit.tx, unit.rx)
        currentUnit = name
    }

    private suspend fun readSeries(index: Int, all: List<Int>, item: VehicleDefinition.Output, remember: Boolean, client: ElmClient, s: BatterySnapshot) {
        val values = mutableListOf<Double>()
        val answered = mutableListOf<Int>()
        for (did in present[index] ?: all) {
            val data = read(client, did) ?: continue
            val raw = number(item, data) ?: continue
            if (item.skipRaw?.contains(raw) == true) continue
            val v = scale(item, raw)
            if (!inRange(v, item.value)) continue
            values += v
            answered += did
        }
        val target = item.target ?: return
        if (values.isEmpty()) return
        setList(target, values, s)
        if (remember) present[index] = answered
    }

    private fun apply(o: VehicleDefinition.Output, data: IntArray, s: BatterySnapshot) {
        if (o.needs != null && field(o.needs, s) == null) return
        when (o.type) {
            "u8[]", "s8[]", "u16[]" -> {
                val width = if (o.type == "u16[]") 2 else 1
                val raws = mutableListOf<Double>()
                var i = o.at
                while (i >= 0 && i + width <= data.size && raws.size < (o.count ?: Int.MAX_VALUE)) {
                    raws += when (o.type) {
                        "u8[]" -> data[i].toDouble()
                        "s8[]" -> data[i].toByte().toDouble()
                        else -> ((data[i] shl 8) or data[i + 1]).toDouble()
                    }
                    i += width
                }
                val values = raws.filter { o.skipRaw?.contains(it) != true }.map { scale(o, it) }.filter { inRange(it, o.value) }
                val target = o.target ?: return
                if (values.isEmpty()) return
                if (o.append && target in setNow) setList(target, list(target, s) + values, s) else setList(target, values, s)
            }
            "ascii" -> {
                val text = data.filter { it in 0x21..0x7E }.map { it.toChar() }.joinToString("")
                val e = o.extra ?: return
                if (text.isNotEmpty() && e.size == 2) s.setByKey(e[0], e[1], text, labels)
            }
            "dmy" -> {
                val e = o.extra ?: return
                if (data.size == 3 && data[0] in 1..31 && data[1] in 1..12 && data[2] < 100 && e.size == 2) {
                    s.setByKey(e[0], e[1], String.format(Locale.ROOT, "%02d.%02d.20%02d", data[0], data[1], data[2]), labels)
                }
            }
            else -> {
                val raw = number(o, data) ?: return
                if (!inRange(raw, o.raw)) return
                if (o.skipRaw?.contains(raw) == true) return
                var v = scale(o, raw)
                if (o.times != null) v *= field(o.times, s) ?: return
                o.clamp?.takeIf { it.size == 2 }?.let { v = minOf(it[1], maxOf(it[0], v)) }
                if (!inRange(v, o.value)) return
                if (o.target != null) {
                    setField(o.target, v, s)
                } else if (o.extra != null && o.extra.size == 2) {
                    val unit = if (o.unit.isEmpty()) "" else " ${o.unit}"
                    var report: String? = null
                    val text = when {
                        o.map != null -> {
                            val key = o.map[raw.toLong().toString()] ?: o.mapOther ?: raw.toLong().toString()
                            report = labels.englishLabel(key).replace("{raw}", raw.toLong().toString())
                            labels.label(key).replace("{raw}", raw.toLong().toString())
                        }
                        o.format == "integer" -> Math.round(v).toString() + unit
                        else -> {
                            report = ReportText.number(v, o.decimals) + unit
                            fmt(v, o.decimals, o.unit)
                        }
                    }
                    s.setByKey(o.extra[0], o.extra[1], text, labels, report)
                }
            }
        }
    }

    private fun number(o: VehicleDefinition.Output, d: IntArray): Double? {
        val at = o.at
        val n: Long? = when (o.type) {
            "u8" -> d.u8(at)?.toLong()
            "s8" -> if (d.size > at) d[at].toByte().toLong() else null
            "u16le" -> if (d.size >= at + 2) (d[at] or (d[at + 1] shl 8)).toLong() else null
            "u16" -> d.u16(at)?.toLong()
            "u24" -> if (d.size >= at + 3) (d[at].toLong() shl 16) or (d[at + 1].toLong() shl 8) or d[at + 2].toLong() else null
            "u32" -> d.u32(at)
            "s16" -> d.s16(at)?.toLong()
            "s32" -> d.s32(at)
            "uint" -> if (d.size >= 4) d.u32(0) else if (d.size >= 2) d.u16(0)?.toLong() else d.u8(0)?.toLong()
            else -> null
        }
        return n?.toDouble()
    }

    private fun scale(o: VehicleDefinition.Output, raw: Double): Double {
        val v = raw * o.mul / o.div + o.add
        return if (o.abs) kotlin.math.abs(v) else v
    }

    private fun inRange(v: Double, range: List<Double?>?): Boolean {
        if (range == null || range.size != 2) return true
        range[0]?.let { if (v < it) return false }
        range[1]?.let { if (v > it) return false }
        return true
    }

    private fun derive(d: VehicleDefinition.Derived, s: BatterySnapshot) {
        when (d.`when`) {
            "always" -> {}
            "empty" -> if (field(d.target, s) != null) return
            else -> if (d.target in setNow) return
        }
        val v: Double? = when (d.op) {
            "sum" -> {
                // Only fresh values add up to something meaningful.
                if (d.from.firstOrNull() !in setNow) return
                list(d.from.first(), s).takeIf { it.isNotEmpty() }?.sum()
            }
            "linear" -> field(d.from.first(), s)?.let { it * d.mul + d.add }
            "percentOf" -> if (d.from.size == 2) {
                val a = field(d.from[0], s)
                val b = field(d.from[1], s)
                if (a != null && b != null) a * b / 100 else null
            } else null
            "ratioToNominal" -> {
                val nominal = nominalKWh
                val a = field(d.from.first(), s)
                if (nominal != null && nominal > 0 && a != null) a / nominal * 100 else null
            }
            else -> null
        }
        var value = v ?: return
        d.clamp?.takeIf { it.size == 2 }?.let { value = minOf(it[1], maxOf(it[0], value)) }
        setField(d.target, value, s)
        if (d.estimate) {
            if (d.target == "socDisplay") s.socDisplayIsEstimate = true
            if (d.target == "soh") s.sohIsEstimate = true
        }
    }

    private fun setField(name: String, v: Double, s: BatterySnapshot) {
        when (name) {
            "soc" -> s.soc = v
            "socDisplay" -> { s.socDisplay = v; s.socDisplayIsEstimate = false }
            "soh" -> { s.soh = v; s.sohIsEstimate = false }
            "packVoltage" -> s.packVoltage = v
            "current" -> s.current = v
            "energyRemainingKWh" -> s.energyRemainingKWh = v
            "capacityKWh" -> s.capacityKWh = v
            "aux12V" -> s.aux12V = v
            "reportedTempMin" -> s.reportedTempMin = v
            "reportedTempMax" -> s.reportedTempMax = v
            "odometerKm" -> s.odometerKm = v
            "speedKmh" -> s.speedKmh = v
            else -> return
        }
        setNow += name
    }

    private fun setList(name: String, v: List<Double>, s: BatterySnapshot) {
        when (name) {
            "cellVoltages" -> s.cellVoltages = v
            "cellHealth" -> s.cellHealth = v
            "temperatures" -> s.temperatures = v
            else -> return
        }
        setNow += name
    }

    private fun field(name: String, s: BatterySnapshot): Double? = when (name) {
        "soc" -> s.soc
        "socDisplay" -> s.socDisplay
        "soh" -> s.soh
        "packVoltage" -> s.packVoltage
        "current" -> s.current
        "energyRemainingKWh" -> s.energyRemainingKWh
        "capacityKWh" -> s.capacityKWh
        "aux12V" -> s.aux12V
        "reportedTempMin" -> s.reportedTempMin
        "reportedTempMax" -> s.reportedTempMax
        "odometerKm" -> s.odometerKm
        "speedKmh" -> s.speedKmh
        else -> null
    }

    private fun list(name: String, s: BatterySnapshot): List<Double> = when (name) {
        "cellVoltages" -> s.cellVoltages
        "cellHealth" -> s.cellHealth
        "temperatures" -> s.temperatures
        else -> emptyList()
    }

    private fun copy(name: String, from: BatterySnapshot, to: BatterySnapshot) {
        val v = field(name, from)
        if (v != null) {
            when (name) {
                "socDisplay" -> to.socDisplay = v
                "soh" -> to.soh = v
                else -> setField(name, v, to)
            }
        } else if (list(name, from).isNotEmpty()) {
            setList(name, list(name, from), to)
        }
    }
}
