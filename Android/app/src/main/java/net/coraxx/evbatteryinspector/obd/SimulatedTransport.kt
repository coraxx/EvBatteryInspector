package net.coraxx.evbatteryinspector.obd

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.coraxx.evbatteryinspector.model.hex
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.random.Random

sealed class SimulatedCar {
    data class Stellantis(val cells: Int, val temps: Int, val lfp: Boolean) : SimulatedCar()
    object Meb : SimulatedCar()
    object Tesla : SimulatedCar()
    /** Answers from the vehicle file's sample log instead ([SampleTransport]). */
    data class Sample(val file: String) : SimulatedCar()
}

/**
 * A pretend dongle plugged into a pretend car. It answers the same text protocol as the real
 * adapter, so demo mode runs through the real parsing and decoding code.
 */
class SimulatedTransport(private val car: SimulatedCar) : ObdTransport {
    companion object {
        /**
         * The pretend car drives for 3 minutes, then charges for 4, and so on, so that recordings
         * show both. While the app is in charge mode it stays plugged in. Charging runs six times
         * faster than real, so that the charge target and the power alert can be tried in minutes.
         */
        const val DRIVE_SECONDS = 180.0
        const val CHARGE_SECONDS = 240.0
        const val CHARGE_SPEEDUP = 6.0
        const val CAPACITY_KWH = 35.4
        const val PACK_VOLTS = 340.0
        const val PEAK_KW = 55.0

        /**
         * A typical DC charge, as a share of the charger's peak against the state of charge: the
         * power climbs with the voltage, holds, then falls in steps towards full. No particular car.
         */
        private val CURVE = listOf(
            0.0 to 0.78, 10.0 to 0.9, 20.0 to 1.0, 35.0 to 1.0, 45.0 to 0.94, 55.0 to 0.82, 62.0 to 0.73, 63.0 to 0.65,
            72.0 to 0.57, 73.0 to 0.49, 80.0 to 0.41, 85.0 to 0.3, 90.0 to 0.2, 95.0 to 0.12, 100.0 to 0.0,
        )

        fun share(soc: Double): Double {
            if (soc <= CURVE.first().first) return CURVE.first().second
            for ((a, b) in CURVE.zipWithNext()) {
                if (soc <= b.first) return a.second + (b.second - a.second) * (soc - a.first) / (b.first - a.first)
            }
            return 0.0
        }

        /** The pretend car's control units: request address → answer address, name, part number, supplier. */
        private val UNITS = mapOf(
            "7E0" to listOf("7E8", "VCU", "DEMO000001", "DEMO"),
            "6A2" to listOf("682", "BMS", "DEMO000002", "DEMO"),
            "18DA44F1" to listOf("18DAF144", "OBC", "DEMO000003", "DEMO"),
        )
    }

    override var onData: ((String) -> Unit)? = null
    override var isOpen = false
        private set
    private val started = System.currentTimeMillis()
    private val offsets = DoubleArray(120) { Random.nextDouble(-0.003, 0.003) }.also {
        it[36] = -0.019     // one weak cell so the heatmap has something to show
        it[71] = 0.008
    }
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var stream: Job? = null
    /** Request address (ATSH) and whether answers carry their address (ATH1), for the control unit search. */
    private var header = "7DF"
    private var headersOn = false

    override suspend fun open() {
        isOpen = true
    }

    override fun close() {
        isOpen = false
        stream?.cancel()
    }

    override fun write(text: String) {
        val command = text.replace(" ", "").trim().uppercase()
        if (stream != null) {
            stream?.cancel()
            stream = null
            respond("STOPPED\r\r>")
            return
        }
        if (command.isEmpty()) return
        if (command == "STM") startStream() else respond(answer(command))
    }

    private fun respond(text: String) {
        scope.launch {
            delay(6)
            if (isOpen) onData?.invoke(text)
        }
    }

    private fun answer(command: String): String {
        if (command == "ATZ") {
            header = "7DF"
            headersOn = false
            return "\r\rELM327 v1.4b (Demo)\r\r>"
        }
        if (command == "ATH1" || command == "ATH0") headersOn = command == "ATH1"
        if (command.startsWith("ATSH")) header = command.substring(4)
        if (command == "ATRV") return "13.9V\r\r>"
        if (command == "ATDPN") return "A6\r\r>"
        if (command == "AT@1") return "Demo adapter\r\r>"
        if (command == "STI" || command == "STDI") return "?\r\r>"
        if (command.startsWith("AT") || command.startsWith("ST")) return "OK\r\r>"
        // Standard OBD-II, for the car report: supported PIDs and the VIN.
        if (command == "0100") return "7E8064100983B8013\r\r>"
        if (command == "0902") {
            val vin = data(0xF190) ?: "VR7DEMO0000000001".map { it.code }.toIntArray()
            return frame(intArrayOf(0x49, 0x02, 0x01) + vin)
        }
        if (command == "3E00") {
            val unit = UNITS[header] ?: return "NO DATA\r\r>"
            return (if (headersOn) unit[0] + "02" else "") + "7E00\r\r>"
        }
        val unit = UNITS[header]
        if (unit != null && command in listOf("22F197", "22F187", "22F18A")) {
            val text = when (command) { "22F197" -> unit[1]; "22F187" -> unit[2]; else -> unit[3] }
            val low = when (command) { "22F197" -> 0x97; "22F187" -> 0x87; else -> 0x8A }
            return frame(intArrayOf(0x62, 0xF1, low) + text.map { it.code }.toIntArray())
        }
        if (command.startsWith("22") && command.length == 6) {
            val did = command.substring(2).toIntOrNull(16)
            if (did != null) {
                val data = data(did) ?: return "7F2231\r\r>"
                return frame(intArrayOf(0x62, did shr 8, did and 0xFF) + data)
            }
        }
        return "NO DATA\r\r>"
    }

    /** Formats a payload the way the adapter prints single and multi-frame answers. */
    private fun frame(payload: IntArray): String {
        if (payload.size <= 7) return payload.hex + "\r\r>"
        val out = StringBuilder(String.format("%03X\r", payload.size))
        var index = 0
        var line = 0
        while (index < payload.size) {
            val size = if (line == 0) 6 else 7
            val chunk = payload.copyOfRange(index, min(index + size, payload.size))
            out.append(String.format("%X:", line % 16)).append(chunk.hex).append("\r")
            index += size
            line++
        }
        return out.append("\r>").toString()
    }

    // Pretend battery

    private val elapsed: Double get() = (System.currentTimeMillis() - started) / 1000.0
    private val soc: Double get() = socNow
    /** Battery current in A, negative = charging. */
    private val amps: Double get() = powerKW * 1000 / PACK_VOLTS

    // Pretend drive and charge

    /** Set by the app while it is in charge mode; unplugging starts a drive. */
    var plugged = false
        set(value) {
            if (field && !value) cycleStart = System.currentTimeMillis()
            field = value
        }
    /** Metres driven so far; the demo's altitude profile follows it. */
    var metres = 0.0
        private set
    private var cycleStart = System.currentTimeMillis()
    private var lastStep = System.currentTimeMillis()
    private var socNow = 61.5
    /** Each demo session gets a slightly different charger, so that compared charges differ. */
    private val chargerScale = Random.nextDouble(0.75, 1.0)
    /** When the plug went in (ms); null while driving. */
    private var chargeSince: Long? = null
    /** Warmth the charge has added to the pack, °C; it builds up with the power and fades after. */
    private var heat = 0.0

    private val phase: Double get() = ((System.currentTimeMillis() - cycleStart) / 1000.0) % (DRIVE_SECONDS + CHARGE_SECONDS)
    private val charging: Boolean get() = plugged || phase >= DRIVE_SECONDS

    /** Speed in km/h: town driving, a stop every minute. */
    private val speed: Double
        get() {
            if (charging) return 0.0
            val s = sin(PI * (phase % 60) / 60)
            return 50 * s * s
        }

    /** Acceleration in m/s², the change of [speed]. */
    private val acceleration: Double
        get() = if (charging) 0.0 else 50 * sin(2 * PI * (phase % 60) / 60) * PI / 60 / 3.6

    /**
     * Power in kW, positive = drawn from the battery. Charging follows [CURVE]: a few seconds of
     * handshake without current, a ramp up over half a minute, then the curve with a little
     * unrest, until it stops at 100 %.
     */
    private val powerKW: Double
        get() {
            if (charging) {
                val since = chargeSince?.let { (System.currentTimeMillis() - it) / 1000.0 } ?: 0.0
                val ramp = min(1.0, max(0.0, (since - 8) / 30))
                val kw = PEAK_KW * chargerScale * share(socNow) * ramp
                return if (kw > 0.3) -(kw + (sin(elapsed / 4) * 0.4 + sin(elapsed / 1.7) * 0.25) * ramp) else 0.0
            }
            return 1.0 + speed * 0.08 + 1.5 * acceleration * speed / 3.6
        }

    /** Moves the pretend car on to now: charge level and distance. */
    private fun step() {
        val now = System.currentTimeMillis()
        val dt = min(10.0, (now - lastStep) / 1000.0)
        lastStep = now
        if (charging && chargeSince == null) chargeSince = now
        if (!charging) chargeSince = null
        // The pack warms with the charging power (about 7 °C at the peak) and cools slowly.
        val warmth = if (charging) 7 * max(0.0, -powerKW) / PEAK_KW else 0.0
        heat += (warmth - heat) * min(1.0, dt / 100)
        val kwh = powerKW * dt / 3600 * (if (charging) CHARGE_SPEEDUP else 1.0)
        socNow = min(100.0, max(5.0, socNow - kwh / CAPACITY_KWH * 100))
        metres += speed / 3.6 * dt
    }

    private fun cellVolts(index: Int, lfp: Boolean): Double {
        val base = if (lfp) 3.325 + (soc - 50) * 0.0006 else 3.47 + soc * 0.0068
        return base + offsets[index % offsets.size] + sin(elapsed / 3 + index) * 0.0006
    }

    private fun temp(index: Int, count: Int): Double =
        26.5 + heat + 4.5 * sin(index.toDouble() / max(count, 1) * PI) + sin(elapsed / 9 + index) * 0.3

    private fun be16(v: Double): IntArray {
        val n = max(0.0, min(65535.0, v)).roundToLong().toInt()
        return intArrayOf(n shr 8, n and 0xFF)
    }

    private fun be32(v: Double): IntArray {
        val n = max(0.0, v).roundToLong()
        return intArrayOf((n shr 24 and 0xFF).toInt(), (n shr 16 and 0xFF).toInt(), (n shr 8 and 0xFF).toInt(), (n and 0xFF).toInt())
    }

    private fun ascii(text: String) = text.map { it.code }.toIntArray()

    private fun data(did: Int): IntArray? {
        step()
        return carData(did)
    }

    private fun carData(did: Int): IntArray? = when (val c = car) {
        is SimulatedCar.Stellantis -> {
            val volts = (0 until c.cells).map { cellVolts(it, c.lfp) }
            if (c.lfp) {
                // The ë-C3: identifiers and scalings as in vehicles/ec3.vehicle.json, values near the real car's.
                val display = 1.0811 * soc - 7.8
                when (did) {
                    0xF190 -> ascii("VR7DEMO0000000001")
                    0xF180 -> intArrayOf(0x01) + ascii("CB_014_IFX3E2H_8.12.00   ")
                    0xF18B -> intArrayOf(0x19, 0x04, 0x1A)
                    0xD440 -> volts.flatMap { be16(it * 1000).toList() }.toIntArray()
                    0xD442 -> IntArray(c.temps) { (temp(it, c.temps) + 40).toInt() }
                    0xD498 -> be16(soc * 10)
                    0xD50C -> be16(soc * 10 - 2)
                    0xD50D -> be16(soc * 10 + 1)
                    0xD40A -> be16(volts.sum() * 10)
                    0xD511 -> be16(display / 100 * 1107)
                    0xD409 -> intArrayOf(95)
                    0xD483 -> intArrayOf(100)
                    0xDA81 -> be16(96.0)
                    0xDA76 -> be16(247.0)
                    0xD4F0 -> be16(1107.0)
                    0xD423 -> (21_480 + (metres / 1000).toInt()).let { km -> intArrayOf(km shr 16 and 0xFF, km shr 8 and 0xFF, km and 0xFF) }
                    0xD422 -> be16(speed * 100)
                    0xD410 -> be16(1513.0)
                    0xD4D8 -> be16(3691.0)
                    0xD44C -> be16(display * 81.92)
                    0xD552 -> be16(if (amps < 0) 65536 + amps * 10 else amps * 10)   // signed, negative = charging
                    0xD78A -> be16(1513.0)
                    0xD48D -> be16(1110.0)
                    0xD48C -> be16(10765.0)
                    0xD51B -> be16(8986.0)
                    0xD562 -> be16(2901.0)
                    0xD563, 0xD564 -> be16(2891.0)
                    0xD40B -> be16(731.0)
                    0xD40C -> be16(742.0)
                    else -> null
                }
            } else when (did) {
                0xF190 -> ascii("VR3DEMO0000000002")
                0xD49C -> be32(23_480.0 * 1024)
                0xD815 -> be16(volts.sum() * 16)
                0xD816 -> be32((amps + 1200) * 64)
                0xD410 -> be16(soc * 512)
                0xD810 -> be16((soc * 0.94 + 4) * 512)
                0xD440 -> volts.flatMap { be16(it * 1000).toList() }.toIntArray() + IntArray(24)
                0xD442 -> IntArray(c.temps) { (temp(it, c.temps) + 40).toInt() }
                0xD4B5 -> (0 until c.cells).flatMap { be16((97.5 + offsets[it] * 300) * 16).toList() }.toIntArray()
                0xD860 -> intArrayOf(0x00) + be16(91.8 * 16)
                0xD865 -> be16(soc / 100 * 41.2 * 64)
                0xD822 -> be16(14_380.0)
                0xD42E -> be32(6_412.0 * 16) + be32(5_987.0 * 16) + be32(0.0)
                0xD871 -> be32((-48.0 + 500) * 128)
                0xD873 -> be32((83.0 + 500) * 128)
                0xD87B, 0xD87C -> be32(60_000.0)
                0xD416 -> be32(1_284.0)
                else -> null
            }
        }
        SimulatedCar.Meb -> {
            val cells = 96
            when (did) {
                0xF190 -> ascii("TMBDEMO0000000003")
                0x295A -> intArrayOf(0x00, 0x2E, 0xE0)
                0x028C -> intArrayOf((soc * 2.5).toInt())
                0x1E3B -> be16((0 until cells).sumOf { cellVolts(it, false) } * 4)
                0x1E3D -> be32(amps * 100 + 150_000)
                in 0x1E40..0x1EAB -> {
                    val n = did - 0x1E40
                    if (n < cells) be16((cellVolts(n, false) - 1) * 1000) else intArrayOf(0x0F, 0xFE)
                }
                in 0x1EAE..0x1EBD -> be16((temp(did - 0x1EAE, 24) + 40) * 8)
                in 0x7425..0x742C -> be16((temp(did - 0x7425 + 16, 24) + 40) * 8)
                0x189D -> be16(23.5 * 64) + be16(21.0 * 64)
                0x1E1B -> be16(310.0 * 5)
                0x1E1C -> be16(640.0 * 5)
                0x1E32 -> IntArray(8) + be32(9_840 * 8583.07) + be32(9_310 * 8583.07)
                0x7448 -> intArrayOf(6)
                0x2AB2 -> be16(76.4 * 1000 / 50) + intArrayOf(0x04, 0x00)
                0x2AF7 -> be16((14.2 - 4) * 1000)
                else -> null
            }
        }
        SimulatedCar.Tesla, is SimulatedCar.Sample -> null
    }

    // Pretend Tesla broadcast

    private fun canLine(id: Int, fields: List<Triple<Int, Int, Double>>): String {
        var raw = 0L
        for ((start, length, value) in fields) {
            val mask = if (length >= 64) -1L else (1L shl length) - 1
            raw = raw or ((value.roundToLong() and mask) shl start)
        }
        val bytes = IntArray(8) { ((raw ushr (8 * it)) and 0xFF).toInt() }
        return String.format("%03X", id) + bytes.hex + "\r"
    }

    private fun startStream() {
        stream = scope.launch {
            var tick = 0
            while (isActive) {
                delay(8)
                if (!isOpen) return@launch
                onData?.invoke(teslaLine(tick))
                tick++
            }
        }
    }

    private fun teslaLine(tick: Int): String {
        val cells = 96
        val slot = tick % 42
        if (slot < 32) {
            return canLine(0x401, listOf(Triple(0, 8, slot.toDouble())) + (0 until 3).map {
                Triple(16 + 16 * it, 16, cellVolts(slot * 3 + it, false) / 0.0001)
            })
        }
        val pack = (0 until cells).sumOf { cellVolts(it, false) }
        return when (slot) {
            32 -> canLine(0x132, listOf(Triple(0, 16, pack / 0.01), Triple(16, 16, amps / 0.1)))
            33 -> canLine(0x292, listOf(Triple(0, 10, (soc - 1) * 10), Triple(10, 10, soc * 10), Triple(20, 10, (soc + 1) * 10),
                Triple(30, 10, (soc + 0.4) * 10), Triple(40, 10, 787.0)))
            34 -> canLine(0x352, listOf(Triple(0, 11, 731.0), Triple(11, 11, soc / 100 * 731)))
            35 -> canLine(0x332, listOf(Triple(0, 2, 0.0), Triple(16, 8, (31.5 + 40) / 0.5), Triple(24, 8, (27.0 + 40) / 0.5)))
            36 -> canLine(0x312, listOf(Triple(44, 9, (27.0 + 25) / 0.25), Triple(53, 9, (31.5 + 25) / 0.25)))
            37 -> canLine(0x3D2, listOf(Triple(0, 32, 18_420_000.0), Triple(32, 32, 19_105_000.0)))
            38 -> canLine(0x261, listOf(Triple(0, 2, 1.0), Triple(32, 12, 14.1 / 0.00544368)))
            39 -> canLine(0x212, listOf(Triple(19, 10, 420.0)))
            40 -> canLine(0x252, listOf(Triple(0, 16, 85 / 0.01), Triple(16, 16, 320 / 0.013)))
            else -> canLine(0x332, listOf(Triple(0, 2, 1.0), Triple(2, 12, 4.05 / 0.002), Triple(16, 12, 4.03 / 0.002)))
        }
    }
}
