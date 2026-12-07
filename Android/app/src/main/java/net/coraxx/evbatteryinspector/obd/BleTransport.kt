package net.coraxx.evbatteryinspector.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.delay
import java.util.UUID

data class BleDevice(val address: String, val name: String, val rssi: Int)

/**
 * Where BLE OBD adapters put their serial port. Same table as the iOS app's BLELayout.
 * Anything else falls back to the first service with a notify and a write characteristic.
 */
object BleLayout {
    private fun short(hex: String): UUID = UUID.fromString("0000$hex-0000-1000-8000-00805f9b34fb")

    private data class Known(val service: UUID, val notify: UUID, val write: UUID)

    private val known = listOf(
        // Veepeak, vLinker, many ELM327 clones
        Known(short("fff0"), short("fff1"), short("fff2")),
        // HM-10 style modules: one characteristic for both directions
        Known(short("ffe0"), short("ffe1"), short("ffe1")),
        // Vgate iCar / vLinker "iOS" variants
        Known(UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2"),
            UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"), UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f")),
        Known(short("18f0"), short("2af0"), short("2af1")),
    )
    private val ignored = setOf(short("1800"), short("1801"), short("180a"), short("180f"))

    fun pick(services: List<BluetoothGattService>): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        for (k in known) {
            val service = services.firstOrNull { it.uuid == k.service } ?: continue
            val n = service.getCharacteristic(k.notify) ?: continue
            val w = service.getCharacteristic(k.write) ?: continue
            return n to w
        }
        for (service in services) {
            if (service.uuid in ignored) continue
            val n = service.characteristics.firstOrNull { it.properties and (PROP_NOTIFY or PROP_INDICATE) != 0 }
            val w = service.characteristics.firstOrNull { it.properties and (PROP_WRITE or PROP_WRITE_NR) != 0 }
            if (n != null && w != null) return n to w
        }
        return null
    }

    fun looksLikeDongle(name: String): Boolean {
        val n = name.lowercase()
        return listOf("obd", "elm", "vlink", "vgate", "veepeak", "icar", "obdlink", "konnwei", "carista").any { n.contains(it) }
    }

    const val PROP_NOTIFY = BluetoothGattCharacteristic.PROPERTY_NOTIFY
    const val PROP_INDICATE = BluetoothGattCharacteristic.PROPERTY_INDICATE
    const val PROP_WRITE = BluetoothGattCharacteristic.PROPERTY_WRITE
    const val PROP_WRITE_NR = BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
}

/**
 * Looks for BLE adapters nearby. They are not paired in the Android settings, so the app has
 * to find them itself. Callbacks arrive on the main thread.
 */
@SuppressLint("MissingPermission")   // the caller checks BLUETOOTH_SCAN / location first
class BleScanner(private val context: Context) {
    var onChange: ((devices: List<BleDevice>, scanning: Boolean, problem: String?) -> Unit)? = null
    private val found = linkedMapOf<String, BleDevice>()
    private val main = Handler(Looper.getMainLooper())
    private var scanning = false

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            // Nameless devices are mostly headphones, watches and beacons; an adapter has a name.
            val name = result.scanRecord?.deviceName ?: try { result.device.name } catch (_: SecurityException) { null }
            if (name.isNullOrBlank()) return
            found[result.device.address] = BleDevice(result.device.address, name, result.rssi)
            report(null)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            report("Suche fehlgeschlagen (Fehler $errorCode).")
        }
    }

    fun scan(seconds: Long = 8) {
        val adapter = BluetoothTransport.adapter(context)
        if (adapter == null) { report("Dieses Gerät hat kein Bluetooth."); return }
        if (!adapter.isEnabled) { report("Bluetooth ist ausgeschaltet."); return }
        val scanner = adapter.bluetoothLeScanner ?: run { report("Bluetooth LE ist nicht verfügbar."); return }
        stop()
        found.clear()
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        } catch (e: SecurityException) {
            report("Die App darf nicht nach Geräten suchen. Bitte „Geräte in der Nähe“ erlauben.")
            return
        }
        scanning = true
        report(null)
        main.postDelayed({ stop() }, seconds * 1000)
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        if (!scanning) return
        scanning = false
        try { BluetoothTransport.adapter(context)?.bluetoothLeScanner?.stopScan(callback) } catch (_: Exception) {}
        report(null)
    }

    private fun report(problem: String?) {
        val list = found.values.sortedWith(compareBy<BleDevice> { if (BleLayout.looksLikeDongle(it.name)) 0 else 1 }.thenByDescending { it.rssi })
        onChange?.invoke(list, scanning, problem)
    }
}

/** Talks to a Bluetooth Low Energy OBD adapter (OBDLink CX, Veepeak BLE, vLinker, …). */
@SuppressLint("MissingPermission")   // the caller checks BLUETOOTH_CONNECT before connecting
class BleTransport(private val context: Context, private val address: String, private val name: String) : ObdTransport {
    override var onData: ((String) -> Unit)? = null
    override var isOpen = false
        private set

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    private var chunkSize = 20
    private val queue = ArrayDeque<ByteArray>()
    private var writing = false

    // Progress of open(), set from the callbacks (posted to the main thread).
    private var connected = false
    private var servicesDone = false
    private var notifying = false
    private var failure: String? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connected = true
                } else {
                    if (!connected && failure == null) failure = "Verbindung mit $name fehlgeschlagen (Status $status)."
                    connected = false
                    isOpen = false
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post { if (status == BluetoothGatt.GATT_SUCCESS) servicesDone = true else failure = "$name: Dienste nicht lesbar." }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            main.post { if (status == BluetoothGatt.GATT_SUCCESS) chunkSize = maxOf(20, mtu - 3) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post { if (status == BluetoothGatt.GATT_SUCCESS) notifying = true else failure = "$name: Benachrichtigungen abgelehnt." }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            main.post {
                writing = false
                sendNext()
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") val value = characteristic.value ?: return
            deliver(value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            deliver(value)
        }
    }

    private fun deliver(value: ByteArray) {
        if (value.isEmpty()) return
        val text = String(value, Charsets.UTF_8)
        main.post { onData?.invoke(text) }
    }

    override suspend fun open() {
        val adapter = BluetoothTransport.adapter(context) ?: throw ObdError.NotConnected("Dieses Gerät hat kein Bluetooth.")
        if (!adapter.isEnabled) throw ObdError.NotConnected("Bluetooth ist ausgeschaltet.")
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            throw ObdError.NotConnected("Kein gültiger Adapter gewählt. Unter „Verbindung“ neu suchen.")
        }
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw ObdError.NotConnected("Verbindung mit $name nicht möglich.")
        gatt = g
        waitFor(12_000, "$name antwortet nicht. Dongle eingesteckt, Zündung an?") { connected }
        g.discoverServices()
        waitFor(8_000, "$name: Dienste nicht lesbar.") { servicesDone }
        val (notify, write) = BleLayout.pick(g.services) ?: run {
            close()
            throw ObdError.NotConnected("$name ist kein bekannter OBD-Adapter (keine serielle Schnittstelle gefunden).")
        }
        writeChar = write
        writeType = if (write.properties and BleLayout.PROP_WRITE_NR != 0) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT

        g.setCharacteristicNotification(notify, true)
        val cccd = notify.getDescriptor(CCCD) ?: run {
            close()
            throw ObdError.NotConnected("$name: Benachrichtigungen werden nicht angeboten.")
        }
        val enable = if (notify.properties and BleLayout.PROP_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(cccd, enable)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = enable
            @Suppress("DEPRECATION")
            g.writeDescriptor(cccd)
        }
        waitFor(5_000, "$name: Benachrichtigungen lassen sich nicht einschalten.") { notifying }
        // Longer writes are fine but not needed; ask anyway, commands then go out in one piece.
        g.requestMtu(185)
        delay(300)
        isOpen = true
    }

    private suspend fun waitFor(ms: Long, message: String, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + ms
        while (!done()) {
            failure?.let { close(); throw ObdError.NotConnected(it) }
            if (System.currentTimeMillis() > deadline) {
                close()
                throw ObdError.NotConnected(message)
            }
            delay(30)
        }
    }

    override fun close() {
        isOpen = false
        queue.clear()
        writing = false
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
    }

    override fun write(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        var i = 0
        while (i < bytes.size) {
            queue.addLast(bytes.copyOfRange(i, minOf(i + chunkSize, bytes.size)))
            i += chunkSize
        }
        sendNext()
    }

    /** Android allows one GATT operation at a time; the next part goes out after the write callback. */
    private fun sendNext() {
        if (writing) return
        val g = gatt ?: return
        val c = writeChar ?: return
        val part = queue.removeFirstOrNull() ?: return
        writing = true
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, part, writeType) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            c.writeType = writeType
            @Suppress("DEPRECATION")
            c.value = part
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }
        if (!ok) {
            // Busy: try again shortly instead of losing the command.
            writing = false
            queue.addFirst(part)
            main.postDelayed({ sendNext() }, 10)
        }
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
