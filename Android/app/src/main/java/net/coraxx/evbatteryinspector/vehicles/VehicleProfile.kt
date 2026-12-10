package net.coraxx.evbatteryinspector.vehicles

import net.coraxx.evbatteryinspector.i18n.L
import net.coraxx.evbatteryinspector.model.BatterySnapshot
import net.coraxx.evbatteryinspector.obd.ElmClient
import net.coraxx.evbatteryinspector.obd.ObdError
import net.coraxx.evbatteryinspector.obd.SimulatedCar

/** Knows how to set up the adapter for one vehicle platform and read its battery. */
interface VehicleProfile {
    suspend fun setup(client: ElmClient)
    suspend fun poll(client: ElmClient, previous: BatterySnapshot, cycle: Int): BatterySnapshot
}

enum class ProfileStatus {
    Community, Experimental,
    /** "Other car": there is nothing to test. */
    None;

    val text: String get() = when (this) {
        Community -> L.profileStatusCommunity
        Experimental -> L.profileStatusExperimental
        None -> ""
    }
}

/**
 * "Other car" (engine `none`): there is no vehicle file for the car yet. The app only opens the
 * adapter and asks the car nothing until the user creates a car report.
 */
class AdapterOnlyProfile : VehicleProfile {
    override suspend fun setup(client: ElmClient) {
        client.reset()
    }

    override suspend fun poll(client: ElmClient, previous: BatterySnapshot, cycle: Int): BatterySnapshot = previous
}

/** What the app shows about a platform, plus how to build its profile and its demo car. */
class ProfileInfo(
    val id: String,
    val name: String,
    val models: String,
    val status: ProfileStatus,
    val note: String,
    val sources: List<String>,
    /** Usable capacities to choose from when the car reports no state of health itself. */
    val nominalOptions: List<Double>,
    /** `lfp`, `nmc` or `nca`, null when the models differ. */
    val chemistry: String?,
    /** Typical mass ready to drive in kg, null when the file gives none. */
    val massKg: Double?,
    /** Request and answer address of the battery control unit, used as scan defaults. */
    val scanTx: String,
    val scanRx: String,
    val scanProtocol: String,
    val demo: SimulatedCar,
    /** Only listens to the car's own traffic and must not send requests (Tesla). */
    val listenOnly: Boolean,
    /** No vehicle file for the car yet ("Other car"): connect to the adapter only. */
    val adapterOnly: Boolean,
    /** The first value the file reads on every cycle; the "Other car" report tries it to see whether the file fits. */
    val probe: Probe?,
    /** Every identifier the file reads, in its order; the guided "Other car" test tries them all. */
    val reads: List<Probe>,
    val make: (nominalKWh: Double?) -> VehicleProfile,
) {
    class Probe(val unit: String, val protocol: String, val tx: String, val rx: String, val did: Int)

    companion object {
        /** Every vehicle file bundled with the app (vehicles/<id>.vehicle.json), Smart Car first. */
        var all: List<ProfileInfo> = emptyList()
            private set

        /**
         * Reads the vehicle files and labels once at start-up. [names] lists the files that exist,
         * [read] returns one file's text.
         */
        fun load(names: List<String>, read: (String) -> String) {
            if (all.isNotEmpty()) return
            if ("labels.json" in names) LabelCatalog.shared = LabelCatalog.parse(read("labels.json"))
            // The cars confirmed on a real car first, then the rest by name, "Other car" last.
            val order = listOf("ec3", "meb", "ecmp", "tesla")
            fun rank(id: String) = if (id == "other") 99 else order.indexOf(id).let { if (it < 0) 50 else it }
            all = names.filter { it.endsWith(".vehicle.json") }
                .mapNotNull { name ->
                    try { VehicleDefinition.parse(read(name)) } catch (e: Exception) {
                        android.util.Log.w("Vehicles", "$name not readable", e)
                        null
                    }
                }
                .sortedWith(compareBy({ rank(it.id) }, { it.name }))
                .map(::from)
        }

        fun from(def: VehicleDefinition): ProfileInfo {
            val reads = if (def.engine != "uds") emptyList() else def.poll.mapNotNull { step ->
                val did = step.did
                val u = def.units[step.unit]
                if (did != null && u != null) Probe(step.unit, u.protocol, u.tx, u.rx, did) else null
            }
            return ProfileInfo(
                id = def.id,
                // The "Other car" entry is part of the app, so its name follows the app language.
                name = if (def.engine == "none") L.profileOtherName else def.name,
                models = if (def.engine == "none") L.profileOtherModels else def.models,
                status = when (def.status) {
                    "experimental" -> ProfileStatus.Experimental
                    "none" -> ProfileStatus.None
                    else -> ProfileStatus.Community
                },
                note = def.note[LabelCatalog.language] ?: def.note["en"] ?: "",
                sources = def.sources,
                nominalOptions = def.nominalOptions,
                chemistry = def.chemistry,
                massKg = def.massKg,
                scanTx = def.scanTx,
                scanRx = def.scanRx,
                scanProtocol = def.scanProtocol,
                demo = when (def.demoKind) {
                    "meb" -> SimulatedCar.Meb
                    "tesla" -> SimulatedCar.Tesla
                    "sample" -> SimulatedCar.Sample("obd-log-${def.id}-sample.txt")
                    else -> SimulatedCar.Stellantis(cells = def.demoCells ?: 100, temps = def.demoTemps ?: 16, lfp = def.demoLfp ?: false)
                },
                listenOnly = def.engine == "tesla-monitor",
                adapterOnly = def.engine == "none",
                reads = reads,
                probe = reads.firstOrNull(),
                make = when (def.engine) {
                    "tesla-monitor" -> { _ -> TeslaProfile() }
                    "none" -> { _ -> AdapterOnlyProfile() }
                    else -> { nominal -> DefinitionProfile(def, nominal) }
                },
            )
        }

        fun find(id: String): ProfileInfo = all.firstOrNull { it.id == id } ?: all[0]
        /** The cell type of a vehicle file, null when unknown or when the file is gone. */
        fun chemistry(id: String): String? = all.firstOrNull { it.id == id }?.chemistry
        /** The typical mass of a vehicle file's cars, null when unknown. */
        fun massKg(id: String): Double? = all.firstOrNull { it.id == id }?.massKg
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
