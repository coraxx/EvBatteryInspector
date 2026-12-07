package net.coraxx.evbatteryinspector.vehicles

import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.model.u16
import net.coraxx.evbatteryinspector.model.u32
import net.coraxx.evbatteryinspector.model.u8
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError
import kotlin.math.abs

/**
 * Stellantis battery control unit (request 6B4, answer 694) on 11-bit CAN.
 * Identifiers and scalings come from the EscoEvObdScanner car file (CC BY 4.0, Esa Pelttari).
 */
class StellantisProfile(private val smartCar: Boolean) : UdsProfileBase(), VehicleProfile {
    private var packVoltageFromCells = false
    private var vin: String? = null

    override suspend fun setup(client: ElmClient) {
        client.reset()
        client.at("ATSP6")
        client.target("6B4", "694")
        forgetUnsupported()
        vin = client.readVIN()
    }

    override suspend fun poll(client: ElmClient, previous: BatterySnapshot, cycle: Int): BatterySnapshot {
        val s = previous.copy()
        s.timestamp = System.currentTimeMillis()
        s.vin = vin
        successes = 0

        read(client, 0xD815)?.u16(0)?.let { s.packVoltage = it / 16.0 }
        read(client, 0xD816)?.u32(0)?.let { s.current = it / 64.0 - 1200 }
        read(client, 0xD410)?.u16(0)?.let {
            if (smartCar) s.aux12V = it / 100.0 else s.socDisplay = it / 512.0
        }
        read(client, 0xD440)?.let { d ->
            // Two bytes per cell in millivolts; unused slots read zero.
            val cells = (0 until d.size - 1 step 2).mapNotNull { d.u16(it) }
                .map { it / 1000.0 }.filter { it > 0.5 && it < 5 }
            if (cells.isNotEmpty()) {
                s.cellVoltages = cells
                // Without a reported pack voltage, the sum of the cells is the pack voltage.
                if (s.packVoltage == null || packVoltageFromCells) {
                    s.packVoltage = cells.sum()
                    packVoltageFromCells = true
                }
            }
        }
        read(client, 0xD442)?.let { d ->
            val temps = d.filter { it != 0x00 && it != 0xFF }.map { it - 40.0 }
            if (temps.isNotEmpty()) s.temperatures = temps
        }

        if (cycle % 5 == 0) {
            read(client, 0xD810)?.u16(0)?.let { s.soc = it / 512.0 }
            read(client, 0xD860)?.u16(1)?.let { s.soh = it / 16.0 }
            read(client, 0xD4B5)?.let { d ->
                val health = (0 until d.size - 1 step 2).mapNotNull { d.u16(it) }
                    .map { it / 16.0 }.filter { it > 0 && it <= 110 }
                if (health.isNotEmpty()) s.cellHealth = health
            }
            read(client, 0xD865)?.u16(0)?.let { s.energyRemainingKWh = it / 64.0 }
            read(client, 0xD822)?.u16(0)?.let { s.aux12V = it / 1000.0 }
            if (s.temperatures.isEmpty()) {
                read(client, 0xD87D)?.u8(0)?.let { s.reportedTempMin = it - 40.0 }
                read(client, 0xD817)?.u8(0)?.let { s.reportedTempMax = it - 40.0 }
            }
            read(client, 0xD42E)?.let { d ->
                val charged = d.u32(0)
                val discharged = d.u32(4)
                if (charged != null && discharged != null) {
                    s.set("Historie", "Energie geladen (gesamt)", fmt(charged / 16.0, 0, "kWh"))
                    s.set("Historie", "Energie entladen (gesamt)", fmt(discharged / 16.0, 0, "kWh"))
                }
            }
            read(client, 0xD871)?.u32(0)?.let { s.set("Grenzen", "Ladeleistung max. (10 s)", fmt(abs(it / 128.0 - 500), 1, "kW")) }
            read(client, 0xD873)?.u32(0)?.let { s.set("Grenzen", "Entladeleistung max. (10 s)", fmt(abs(it / 128.0 - 500), 1, "kW")) }
            read(client, 0xD87B)?.u32(0)?.let { s.set("Sicherheit", "Isolationswiderstand +", fmt(it.toDouble(), 0, "kΩ")) }
            read(client, 0xD87C)?.u32(0)?.let { s.set("Sicherheit", "Isolationswiderstand −", fmt(it.toDouble(), 0, "kΩ")) }
            if (!smartCar) {
                read(client, 0xD49C)?.u32(0)?.let { raw ->
                    if (raw > 0) {
                        val km = raw / 1024.0
                        if (km < 2_000_000) s.odometerKm = km
                    }
                }
            }
            read(client, 0xD416)?.let { d ->
                val raw = if (d.size >= 4) d.u32(0) else d.u16(0)?.toLong()
                if (raw != null) s.set("Historie", "Schützschaltungen", "$raw")
            }
        }

        if (successes == 0) throw ObdError.NoData
        return s
    }
}
