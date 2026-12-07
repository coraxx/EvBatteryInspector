package net.coraxx.evbatteryinspector.vehicles

import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError
import net.coraxx.evbatteryinspector.obd.SimulatedCar

/** Knows how to set up the adapter for one vehicle platform and read its battery. */
interface VehicleProfile {
    suspend fun setup(client: ElmClient)
    suspend fun poll(client: ElmClient, previous: BatterySnapshot, cycle: Int): BatterySnapshot
}

enum class ProfileStatus(val text: String) {
    Community("Community-Daten, ungetestet"),
    Experimental("Experimentell"),
}

/** What the app shows about a platform, plus how to build its profile and its demo car. */
class ProfileInfo(
    val id: String,
    val name: String,
    val models: String,
    val status: ProfileStatus,
    val note: String,
    /** Usable capacities to choose from when the car reports no state of health itself. */
    val nominalOptions: List<Double>,
    /** Request and answer address of the battery control unit, used as scan defaults. */
    val scanTx: String,
    val scanRx: String,
    val scanProtocol: String,
    val demo: SimulatedCar,
    val make: (nominalKWh: Double?) -> VehicleProfile,
) {
    companion object {
        val all: List<ProfileInfo> = listOf(
            ProfileInfo(
                id = "ec3", name = "Citroën ë-C3",
                models = "ë-C3, ë-C3 Aircross, Opel Frontera, Fiat Grande Panda (Smart Car)",
                status = ProfileStatus.Experimental,
                note = "Am Auto bestätigt: Zellen, Temperaturen, SOH, Kapazität, Strom und die SOC-Anzeige. SOC der Batterie, Restenergie und Grenzwerte sind noch nicht unabhängig geprüft.",
                nominalOptions = emptyList(), scanTx = "6B4", scanRx = "694", scanProtocol = "6",
                demo = SimulatedCar.Stellantis(cells = 100, temps = 16, lfp = true),
                make = { SmartCarProfile() }),
            ProfileInfo(
                id = "meb", name = "VW-Konzern MEB",
                models = "Škoda Elroq/Enyaq, VW ID.3/4/5/7/Buzz, Cupra Born/Tavascan, Audi Q4 e-tron",
                status = ProfileStatus.Community,
                note = "SOH wird aus der gemeldeten Kapazität und der gewählten Nennkapazität geschätzt.",
                nominalOptions = listOf(52.0, 58.0, 59.0, 77.0, 79.0), scanTx = "17FC007B", scanRx = "17FE007B", scanProtocol = "7",
                demo = SimulatedCar.Meb,
                make = { MebProfile(it) }),
            ProfileInfo(
                id = "ecmp", name = "Stellantis e-CMP",
                models = "Peugeot e-208/e-2008, Opel Corsa-e/Mokka-e, DS 3 E-Tense, Citroën ë-C4",
                status = ProfileStatus.Community, note = "",
                nominalOptions = emptyList(), scanTx = "6B4", scanRx = "694", scanProtocol = "6",
                demo = SimulatedCar.Stellantis(cells = 108, temps = 54, lfp = false),
                make = { StellantisProfile(smartCar = false) }),
            ProfileInfo(
                id = "tesla", name = "Tesla Model 3 / Y",
                models = "Braucht ein Adapterkabel für die Mittelkonsole",
                status = ProfileStatus.Community,
                note = "Liest nur mit, sendet nichts ins Fahrzeug. Einzelne Temperaturfühler liefert Tesla nicht, nur Minimum und Maximum.",
                nominalOptions = emptyList(), scanTx = "", scanRx = "", scanProtocol = "6",
                demo = SimulatedCar.Tesla,
                make = { TeslaProfile() }),
        )

        fun find(id: String): ProfileInfo = all.firstOrNull { it.id == id } ?: all[0]
    }
}

/** Shared helper: reads identifiers, remembers the ones a car rejects and counts successes. */
open class UdsProfileBase {
    private val unsupported = mutableSetOf<Int>()
    var successes = 0

    suspend fun read(client: ElmClient, did: Int): IntArray? {
        if (did in unsupported) return null
        return try {
            val data = client.readDID(did)
            successes++
            data
        } catch (e: ObdError.Negative) {
            // Only "unknown identifier" style refusals are permanent; "conditions not correct" may pass.
            if (e.code in listOf(0x11, 0x12, 0x31, 0x33)) unsupported.add(did)
            null
        } catch (e: ObdError.NoData) {
            unsupported.add(did)
            null
        } catch (e: ObdError.Malformed) {
            null
        }
    }

    fun forgetUnsupported() = unsupported.clear()
}
