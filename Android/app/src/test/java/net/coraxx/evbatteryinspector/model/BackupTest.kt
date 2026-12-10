package net.coraxx.evbatteryinspector.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Backups move between iPhone and Android. Tools/replay/backup/backup-ios.zip was written by the
 * ZIP writer of Backup.swift (a made-up car and the made-up recording from Tools/replay/charge/);
 * Android must read it, and what Android writes must read back the same.
 */
class BackupTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "vehicles").isDirectory }
    private val fixture = File(root, "Tools/replay/backup/backup-ios.zip")
    private val vin = "TESTVIN0000000001"

    private fun tmp() = createTempDirectory("evbi-backup").toFile()

    @Test
    fun readsBackupWrittenByIos() {
        val base = tmp()
        val garage = GarageStore(base)
        val store = RecordingStore(base)
        val (done, settings) = Backup.restore(fixture.inputStream().use { Backup.read(it) }, garage, store)

        assertEquals(Backup.Restored(1, 1), done)
        assertEquals(listOf("p-drive", "rec-fixture-dc"), garage.points(vin).map { it.id })
        assertEquals("Test car", garage.vehicles.single().name)
        assertEquals(Backup.Settings("ec3", 54.0, false, "192.168.0.10", 35000), settings)
        val meta = store.recordings.single()
        assertEquals("rec-fixture-dc", meta.id)
        assertTrue(store.load(meta).size > 1000)

        // A second time adds nothing.
        val (again, _) = Backup.restore(fixture.inputStream().use { Backup.read(it) }, garage, store)
        assertEquals(0, again.recordings)
        assertEquals(2, garage.points(vin).size)
    }

    @Test
    fun roundTripMergesWithExistingCar() {
        val baseA = tmp()
        val garageA = GarageStore(baseA)
        val storeA = RecordingStore(baseA)
        Backup.restore(fixture.inputStream().use { Backup.read(it) }, garageA, storeA)
        val out = File(tmp(), Backup.fileName())
        val settings = Backup.Settings("ec3", 54.0, true, "10.0.0.1", 23)
        Backup.create(out, settings, garageA.folder, storeA.recordings, storeA)
        // For a manual check with the iOS reader.
        out.copyTo(File(root, "Android/app/build/backup-android.zip"), overwrite = true)

        // The new phone already knows the car: other name, a newer point, and p-drive removed.
        val baseB = tmp()
        File(baseB, "Fahrzeuge").mkdirs()
        File(baseB, "Fahrzeuge/$vin.json").writeText(
            """{"vehicle":{"id":"$vin","name":"Mine","profileID":"ec3","isDemo":false,"added":"2026-12-04T10:00:00Z"},""" +
                """"points":[{"id":"p-new","date":"2026-12-05T10:00:00Z","duration":60,"kind":"parked","soh":95}],"removed":["p-drive"]}""",
        )
        val garageB = GarageStore(baseB)
        val storeB = RecordingStore(baseB)
        val (done, read) = Backup.restore(out.inputStream().use { Backup.read(it) }, garageB, storeB)

        assertEquals(settings, read)
        assertEquals(Backup.Restored(1, 1), done)
        assertEquals("Mine", garageB.vehicles.single().name)
        assertEquals(listOf("rec-fixture-dc", "p-new"), garageB.points(vin).map { it.id })
        assertEquals(storeA.load(storeA.recordings.single()).size, storeB.load(storeB.recordings.single()).size)
    }

    @Test
    fun refusesWhatIsNoBackup() {
        val base = tmp()
        try {
            Backup.restore(mapOf("hello.txt" to "hi".toByteArray()), GarageStore(base), RecordingStore(base))
            fail()
        } catch (e: Backup.Failure) {
            assertFalse(e.newer)
        }
        try {
            Backup.restore(mapOf(Backup.MANIFEST to """{"format":99}""".toByteArray()), GarageStore(base), RecordingStore(base))
            fail()
        } catch (e: Backup.Failure) {
            assertTrue(e.newer)
        }
    }

    @Test
    fun ignoresNamesThatLeaveTheFolder() {
        val base = tmp()
        val garage = GarageStore(base)
        val evil = """{"vehicle":{"id":"../evil","name":"x","profileID":"ec3","isDemo":false,"added":"2026-12-04T10:00:00Z"},"points":[],"removed":[]}"""
        val (done, _) = Backup.restore(
            mapOf(
                Backup.MANIFEST to """{"format":1,"settings":{}}""".toByteArray(),
                "Fahrzeuge/../x.json" to evil.toByteArray(),
                "Fahrzeuge/ok.json" to evil.toByteArray(),
            ),
            garage, RecordingStore(base),
        )
        assertEquals(Backup.Restored(0, 0), done)
        assertTrue(garage.vehicles.isEmpty())
        assertFalse(File(base, "evil.json").exists())
    }

    /** A recording as the share button writes it: the description on one line, then the moments. */
    private fun sharedRecording(): ByteArray {
        val dir = File(root, "Tools/replay/charge")
        val meta = JSONObject(File(dir, "rec-fixture-dc.meta.json").readText()).toString()
        return (meta + "\n").toByteArray() + File(dir, "rec-fixture-dc.jsonl").readBytes()
    }

    @Test
    fun importsSharedRecording() {
        val base = tmp()
        val store = RecordingStore(base)
        val shared = sharedRecording()
        assertTrue(Backup.importRecording(shared, store))
        assertFalse(Backup.importRecording(shared, store))
        val meta = store.recordings.single()
        val lines = File(root, "Tools/replay/charge/rec-fixture-dc.jsonl").readLines().count { it.isNotEmpty() }
        assertEquals(lines, store.load(meta).size)

        // What Android shares reads back the same on another phone.
        val exported = store.exportFile(meta, tmp())!!.readBytes()
        val other = RecordingStore(tmp())
        assertTrue(Backup.importRecording(exported, other))
        assertEquals(lines, other.load(other.recordings.single()).size)
    }

    @Test
    fun refusesFilesThatAreNoRecording() {
        val store = RecordingStore(tmp())
        assertFalse(Backup.importRecording("hello".toByteArray(), store))
        assertFalse(Backup.importRecording("{\"id\":\"x\"}\nworld".toByteArray(), store))
        val evil = String(sharedRecording()).replaceFirst("rec-fixture-dc", "../evil").toByteArray()
        assertFalse(Backup.importRecording(evil, store))
        assertTrue(store.recordings.isEmpty())
    }
}
