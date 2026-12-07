package net.coraxx.evbatteryinspector.vehicles

import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.model.s16
import net.coraxx.evbatteryinspector.model.s32
import net.coraxx.evbatteryinspector.model.u16
import net.coraxx.evbatteryinspector.model.u32
import net.coraxx.evbatteryinspector.model.u8
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError
import kotlin.math.abs

/**
 * VW group MEB battery control unit (request 17FC007B, answer 17FE007B) on 29-bit CAN.
 * Identifiers and scalings follow evDash (CarVWID3.cpp) and the OBDb ID.4 signal set.
 */
class MebProfile(private val nominalKWh: Double?) : UdsProfileBase(), VehicleProfile {
    private var capacityKWh: Double? = null
    private var aux12V: Double? = null
    private var presentCells: List<Int>? = null        // 1-based cell numbers the pack actually has
    private var presentTemps: List<Int>? = null
    private var vin: String? = null
    private var odometerKm: Double? = null

    override suspend fun setup(client: ElmClient) {
        client.reset()
        forgetUnsupported()

        // Capacity and 12 V live in another control unit on 11-bit addressing; read them once.
        client.at("ATSP6")
        client.target("710", "77A")
        var capacity = try { client.readDID(0x2AB2) } catch (_: ObdError) { null }
        if (capacity == null) {
            try { client.request("1003") } catch (_: ObdError) {}
            capacity = try { client.readDID(0x2AB2) } catch (_: ObdError) { null }
        }
        capacity?.u16(0)?.let { if (it > 0) capacityKWh = it * 50 / 1000.0 }
        try { client.readDID(0x2AF7).u16(0)?.let { aux12V = it / 1000.0 + 4 } } catch (_: ObdError) {}

        client.at("ATSP7")
        // The gateway knows the odometer (three bytes, whole kilometres).
        client.target("17FC0076", "17FE0076")
        try {
            val d = client.readDID(0x295A)
            if (d.size >= 3) odometerKm = ((d[0] shl 16) or (d[1] shl 8) or d[2]).toDouble()
        } catch (_: ObdError) {
        }
        client.target("17FC007B", "17FE007B")
        vin = client.readVIN()
    }

    override suspend fun poll(client: ElmClient, previous: BatterySnapshot, cycle: Int): BatterySnapshot {
        val s = previous.copy()
        s.timestamp = System.currentTimeMillis()
        successes = 0
        s.aux12V = aux12V
        s.vin = vin
        s.odometerKm = odometerKm

        read(client, 0x028C)?.u8(0)?.let {
            s.soc = it / 2.5
            s.socDisplay = (it * 20.4 / 46 - 6.4).coerceIn(0.0, 100.0)
        }
        read(client, 0x1E3B)?.u16(0)?.let { s.packVoltage = it / 4.0 }
        read(client, 0x1E3D)?.u32(0)?.let { s.current = (it - 150_000.0) / 100 }

        capacityKWh?.let { cap ->
            s.capacityKWh = cap
            if (nominalKWh != null && nominalKWh > 0) {
                s.soh = cap / nominalKWh * 100
                s.sohIsEstimate = true
            }
            s.soc?.let { s.energyRemainingKWh = cap * it / 100 }
        }

        // Every cell and sensor is its own request, so the slow part runs every third round.
        if (cycle % 3 == 0) {
            val cells = mutableListOf<Double>()
            val found = mutableListOf<Int>()
            for (n in presentCells ?: (1..108).toList()) {
                val raw = read(client, 0x1E3F + n)?.u16(0) ?: continue
                if (raw == 0x0FFE) continue
                cells.add(raw / 1000.0 + 1)
                found.add(n)
            }
            if (cells.isNotEmpty()) {
                s.cellVoltages = cells
                presentCells = found
            }

            val temps = mutableListOf<Double>()
            val foundTemps = mutableListOf<Int>()
            for (did in presentTemps ?: TEMP_DIDS) {
                val raw = read(client, did)?.u16(0) ?: continue
                val t = raw / 8.0 - 40
                if (t <= -39 || t >= 87) continue
                temps.add(t)
                foundTemps.add(did)
            }
            if (temps.isNotEmpty()) {
                s.temperatures = temps
                presentTemps = foundTemps
            }

            read(client, 0x189D)?.let { d ->
                val outlet = d.s16(0)
                val inlet = d.s16(2)
                if (outlet != null && inlet != null) {
                    s.set("Kühlung", "Kühlmittel Zulauf", fmt(inlet / 64.0, 1, "°C"))
                    s.set("Kühlung", "Kühlmittel Rücklauf", fmt(outlet / 64.0, 1, "°C"))
                }
            }
            read(client, 0x1E1B)?.u16(0)?.let { raw ->
                s.packVoltage?.let { v ->
                    s.set("Grenzen", "Ladestrom max.", fmt(raw / 5.0, 0, "A"))
                    s.set("Grenzen", "Ladeleistung max.", fmt(raw / 5.0 * v / 1000, 0, "kW"))
                }
            }
            read(client, 0x1E1C)?.u16(0)?.let { s.set("Grenzen", "Entladestrom max.", fmt(it / 5.0, 0, "A")) }
            read(client, 0x1E32)?.let { d ->
                val charged = d.u32(8)
                val discharged = d.s32(12)
                if (charged != null && discharged != null) {
                    s.set("Historie", "Energie geladen (gesamt)", fmt(charged / 8583.07, 0, "kWh"))
                    s.set("Historie", "Energie entladen (gesamt)", fmt(abs(discharged / 8583.07), 0, "kWh"))
                }
            }
            read(client, 0x7448)?.u8(0)?.let { mode ->
                val text = mapOf(1 to "Bereit / Fahren", 4 to "AC-Laden", 6 to "DC-Laden")[mode] ?: "Modus $mode"
                s.set("Status", "Betriebsart", text)
            }
        }

        if (successes == 0) throw ObdError.NoData
        return s
    }

    companion object {
        private val TEMP_DIDS: List<Int> = (0x1EAE..0x1EBD).toList() + (0x7425..0x742C).toList()
    }
}
