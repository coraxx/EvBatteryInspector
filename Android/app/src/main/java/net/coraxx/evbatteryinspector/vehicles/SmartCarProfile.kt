package net.coraxx.evbatteryinspector.vehicles

import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.model.fmt
import net.coraxx.evbatteryinspector.model.s16
import net.coraxx.evbatteryinspector.model.s32
import net.coraxx.evbatteryinspector.model.u16
import net.coraxx.evbatteryinspector.model.u8
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError

/**
 * Stellantis "Smart Car" platform (Citroën ë-C3, 44 kWh LFP). Same identifiers and scalings as
 * the iOS app's SmartCarProfile.swift; the table of what is confirmed and how lives in that
 * file's header. Keep both in step when a data point changes.
 *
 * Battery unit 6B4/694: D440 cells (mV), D442 temps (byte-40), D498 BMS SOC (0.1 %),
 * D511 energy left (x32 Wh), D4F0 capacity (x32 Wh), D409 SOH %, D483 SOH resistance %,
 * DA81 full cycles, D40A pack voltage (0.1 V), D50D/D50C cell SOC max/min, D410 discharge
 * current limit (0.1 A), D4D8 charge voltage limit (0.1 V), D423 odometer (3 bytes, km,
 * only updated when a drive ends), D422 speed (0.01 km/h), DA76 capacity loss (raw).
 * Vehicle unit 6A2/682: F190 VIN, D44C displayed SOC (x100/8192), D552 current (0.1 A,
 * signed, + = discharge), D457 same current in 4 bytes, D78A 12 V (0.01 V), D48D discharge
 * power limit (0.1 kW), D48C / D51B current limits (1/32 A), D562-D564 drive temps
 * (raw/10-274), D40B/D40C charge socket pins (0.01 °C).
 */
class SmartCarProfile : UdsProfileBase(), VehicleProfile {
    private enum class Unit { Battery, Vehicle }

    private var selected: Unit? = null
    private var vin: String? = null
    private var unitSoftware: String? = null
    private var unitDate: String? = null

    private suspend fun select(unit: Unit, client: ElmClient) {
        if (selected == unit) return
        when (unit) {
            Unit.Battery -> client.target("6B4", "694")
            Unit.Vehicle -> client.target("6A2", "682")
        }
        selected = unit
    }

    override suspend fun setup(client: ElmClient) {
        client.reset()
        client.at("ATSP6")
        forgetUnsupported()
        selected = null
        select(Unit.Vehicle, client)
        vin = client.readVIN()
        // Identification of the vehicle control unit, found by the extended scan.
        try {
            val d = client.readDID(0xF180)
            val text = d.filter { it in 0x21..0x7E }.map { it.toChar() }.joinToString("")
            unitSoftware = text.ifEmpty { null }
        } catch (_: ObdError) {
        }
        // Three plain bytes read as day, month, year.
        try {
            val d = client.readDID(0xF18B)
            if (d.size == 3 && d[0] in 1..31 && d[1] in 1..12 && d[2] < 100) {
                unitDate = String.format("%02d.%02d.20%02d", d[0], d[1], d[2])
            }
        } catch (_: ObdError) {
        }
        select(Unit.Battery, client)
    }

    override suspend fun poll(client: ElmClient, previous: BatterySnapshot, cycle: Int): BatterySnapshot {
        val s = previous.copy()
        s.timestamp = System.currentTimeMillis()
        s.vin = vin
        unitSoftware?.let { s.set("Fahrzeug", "Software Fahrzeugsteuerung", it) }
        unitDate?.let { s.set("Fahrzeug", "Datum Fahrzeugsteuerung", it) }
        successes = 0
        val slow = cycle % 5 == 0

        select(Unit.Battery, client)
        read(client, 0xD440)?.let { d ->
            val cells = (0 until d.size - 1 step 2).mapNotNull { d.u16(it) }
                .map { it / 1000.0 }.filter { it > 0.5 && it < 5 }
            if (cells.isNotEmpty()) {
                s.cellVoltages = cells
                s.packVoltage = cells.sum()
            }
        }
        read(client, 0xD442)?.let { d ->
            val temps = d.filter { it != 0x00 && it != 0xFF }.map { it - 40.0 }
            if (temps.isNotEmpty()) s.temperatures = temps
        }
        read(client, 0xD498)?.u16(0)?.let { if (it <= 1000) s.soc = it / 10.0 }
        read(client, 0xD40A)?.u16(0)?.let { if (it > 0) s.packVoltage = it / 10.0 }
        read(client, 0xD511)?.u16(0)?.let { s.energyRemainingKWh = it * 32 / 1000.0 }
        // Every cycle, because the distance of a recording is added up from it.
        read(client, 0xD422)?.u16(0)?.let { if (it < 25_000) s.speedKmh = it / 100.0 }
        if (slow) {
            read(client, 0xD409)?.u8(0)?.let { if (it in 1..100) s.soh = it.toDouble() }
            read(client, 0xD4F0)?.u16(0)?.let { if (it > 0) s.capacityKWh = it * 32 / 1000.0 }
            read(client, 0xD423)?.let { d ->
                if (d.size >= 3) {
                    val km = ((d[0] shl 16) or (d[1] shl 8) or d[2]).toDouble()
                    if (km > 0 && km < 2_000_000) s.odometerKm = km
                }
            }
            read(client, 0xD483)?.u8(0)?.let { if (it <= 100) s.set("Batterie", "SOH (Innenwiderstand)", fmt(it.toDouble(), 0, "%")) }
            read(client, 0xDA81)?.u16(0)?.let { s.set("Batterie", "Vollzyklen", "$it") }
            val hi = read(client, 0xD50D)?.u16(0)
            if (hi != null) {
                read(client, 0xD50C)?.u16(0)?.let { lo ->
                    s.set("Batterie", "Zell-SOC min. / max.", "${fmt(lo / 10.0, 1)} / ${fmt(hi / 10.0, 1, "%")}")
                }
            }
            read(client, 0xD410)?.u16(0)?.let { s.set("Grenzen", "Entladestrom max.", fmt(it / 10.0, 0, "A")) }
            read(client, 0xD4D8)?.u16(0)?.let { s.set("Grenzen", "Ladespannung max.", fmt(it / 10.0, 1, "V")) }
            read(client, 0xDA76)?.u16(0)?.let { s.set("Rohwerte (unbestätigt)", "6B4 DA76", "$it") }
        }

        select(Unit.Vehicle, client)
        val current = read(client, 0xD552)?.s16(0)?.toDouble() ?: read(client, 0xD457)?.s32(0)?.toDouble()
        if (current != null) s.current = current / 10
        val display = read(client, 0xD44C)?.u16(0)
        if (display != null && display <= 8192) {
            s.socDisplay = display * 100.0 / 8192
            s.socDisplayIsEstimate = false
        } else {
            s.soc?.let {
                s.socDisplay = (1.0811 * it - 7.8).coerceIn(0.0, 100.0)
                s.socDisplayIsEstimate = true
            }
        }
        if (s.energyRemainingKWh == null) {
            val capacity = s.capacityKWh
            val soc = s.socDisplay
            if (capacity != null && soc != null) s.energyRemainingKWh = capacity * soc / 100
        }
        if (slow) {
            read(client, 0xD78A)?.u16(0)?.let { s.aux12V = it / 100.0 }
            read(client, 0xD48D)?.u16(0)?.let { s.set("Grenzen", "Entladeleistung max.", fmt(it / 10.0, 1, "kW")) }
            read(client, 0xD48C)?.u16(0)?.let { s.set("Grenzen", "Entladestrom max. (30 s)", fmt(it / 32.0, 0, "A")) }
            read(client, 0xD51B)?.u16(0)?.let { s.set("Grenzen", "Ladestrom max.", fmt(it / 32.0, 0, "A")) }
            for ((did, label) in listOf(0xD562 to "Motor", 0xD563 to "Inverter", 0xD564 to "Inverter-Kühlmittel")) {
                read(client, did)?.u16(0)?.let { if (it > 0) s.set("Temperaturen Antrieb", label, fmt(it / 10.0 - 274, 1, "°C")) }
            }
            for ((did, label) in listOf(0xD40B to "Ladebuchse DC+", 0xD40C to "Ladebuchse DC−")) {
                read(client, did)?.s16(0)?.let { s.set("Temperaturen Antrieb", label, fmt(it / 100.0, 1, "°C")) }
            }
        }

        if (successes == 0) throw ObdError.NoData
        return s
    }
}
