package net.coraxx.evbatteryinspector.vehicles

import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError

/** Reads little-endian signals out of a CAN frame, as laid out in a DBC file. */
class CanFrame private constructor(val id: Int, private val raw: Long) {
    fun unsigned(start: Int, length: Int): Double {
        val mask = if (length >= 64) -1L else (1L shl length) - 1
        return ((raw ushr start) and mask).toDouble()
    }

    fun signed(start: Int, length: Int): Double {
        val mask = if (length >= 64) -1L else (1L shl length) - 1
        val value = (raw ushr start) and mask
        val signBit = 1L shl (length - 1)
        return if (value and signBit != 0L) (value - (signBit shl 1)).toDouble() else value.toDouble()
    }

    companion object {
        /** Parses an adapter line of the form "401" + 16 hex digits (headers on, spaces off). */
        fun parse(line: String): CanFrame? {
            if (line.length !in 5..19 || !line.all { it.isDigit() || it in 'A'..'F' }) return null
            val id = line.substring(0, 3).toIntOrNull(16) ?: return null
            val bytes = try { ElmClient.bytesFromHex(line.substring(3)) } catch (_: ObdError) { return null }
            var value = 0L
            bytes.take(8).forEachIndexed { i, b -> value = value or (b.toLong() shl (8 * i)) }
            return CanFrame(id, value)
        }
    }
}

/**
 * Tesla Model 3/Y: the battery broadcasts its data, so this profile only listens.
 * Signal layout from the community DBC file joshwardell/model3dbc (MIT).
 */
class TeslaProfile : VehicleProfile {
    private val cells = sortedMapOf<Int, Double>()

    override suspend fun setup(client: ElmClient) {
        client.reset()
        client.at("ATSP6")
        client.at("ATCAF0")
        client.at("ATH1")
        client.at("STFAC")
        for (id in IDS) client.at("STFAP$id,7FF")
        cells.clear()
    }

    override suspend fun poll(client: ElmClient, previous: BatterySnapshot, cycle: Int): BatterySnapshot {
        val s = previous.copy()
        s.timestamp = System.currentTimeMillis()
        val frames = client.monitor(1.5).mapNotNull { CanFrame.parse(it) }
        if (frames.isEmpty()) throw ObdError.NoData

        var beginningOfLife: Double? = null
        for (f in frames) {
            when (f.id) {
                0x401 -> {
                    val mux = f.unsigned(0, 8).toInt()
                    if (mux > 36) continue
                    for (k in 0 until 3) {
                        val v = f.unsigned(16 + 16 * k, 16) * 0.0001
                        if (v > 0.5 && v < 5) cells[mux * 3 + k] = v
                    }
                }
                0x132 -> {
                    s.packVoltage = f.unsigned(0, 16) * 0.01
                    s.current = f.signed(16, 16) * 0.1       // DBC sign flipped: positive = discharge here
                }
                0x292 -> {
                    s.socDisplay = f.unsigned(10, 10) * 0.1
                    s.soc = f.unsigned(30, 10) * 0.1
                    beginningOfLife = f.unsigned(40, 10) * 0.1
                }
                0x352 -> {
                    s.capacityKWh = f.unsigned(0, 11) * 0.1
                    s.energyRemainingKWh = f.unsigned(11, 11) * 0.1
                }
                0x332 -> if (f.unsigned(0, 2) == 0.0) {
                    s.reportedTempMax = f.unsigned(16, 8) * 0.5 - 40
                    s.reportedTempMin = f.unsigned(24, 8) * 0.5 - 40
                }
                0x312 -> {
                    s.set("Kühlung", "Pack-Temperatur min.", fmt(f.unsigned(44, 9) * 0.25 - 25, 1, "°C"))
                    s.set("Kühlung", "Pack-Temperatur max.", fmt(f.unsigned(53, 9) * 0.25 - 25, 1, "°C"))
                }
                0x3D2 -> {
                    s.set("Historie", "Energie entladen (gesamt)", fmt(f.unsigned(0, 32) * 0.001, 0, "kWh"))
                    s.set("Historie", "Energie geladen (gesamt)", fmt(f.unsigned(32, 32) * 0.001, 0, "kWh"))
                }
                0x261 -> if (f.unsigned(0, 2) == 1.0) s.aux12V = f.unsigned(32, 12) * 0.00544368
                0x212 -> s.set("Sicherheit", "Isolationswiderstand", fmt(f.unsigned(19, 10) * 10, 0, "kΩ"))
                0x252 -> {
                    s.set("Grenzen", "Rekuperation max.", fmt(f.unsigned(0, 16) * 0.01, 0, "kW"))
                    s.set("Grenzen", "Entladeleistung max.", fmt(f.unsigned(16, 16) * 0.013, 0, "kW"))
                }
            }
        }

        if (cells.isNotEmpty()) s.cellVoltages = cells.values.toList()
        val full = s.capacityKWh
        val bol = beginningOfLife
        if (full != null && bol != null && bol > 0) s.soh = full / bol * 100
        return s
    }

    companion object {
        private val IDS = listOf("401", "132", "292", "352", "332", "312", "3D2", "261", "212", "252")
    }
}
