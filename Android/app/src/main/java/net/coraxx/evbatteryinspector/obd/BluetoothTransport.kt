package net.coraxx.evbatteryinspector.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

data class PairedDevice(val address: String, val name: String)

/**
 * Talks to a classic Bluetooth dongle such as the OBDLink MX+ over the serial port profile.
 * Unlike iOS, Android needs no MFi session: the dongle is an ordinary RFCOMM socket.
 */
@SuppressLint("MissingPermission")   // the caller checks BLUETOOTH_CONNECT before connecting
class BluetoothTransport(private val context: Context, private val address: String) : ObdTransport {
    override var onData: ((String) -> Unit)? = null
    @Volatile override var isOpen = false
        private set

    private var socket: BluetoothSocket? = null
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()
    private var reader: Thread? = null

    override suspend fun open() {
        val adapter = adapter(context) ?: throw ObdError.NotConnected("Dieses Gerät hat kein Bluetooth.")
        if (!adapter.isEnabled) throw ObdError.NotConnected("Bluetooth ist ausgeschaltet.")
        val device: BluetoothDevice = adapter.getRemoteDevice(address)
        val opened = withContext(Dispatchers.IO) {
            // A running discovery slows the connect down. Stopping it needs BLUETOOTH_SCAN on
            // Android 12+, which classic mode does not ask for; without it the app cannot have
            // started a discovery anyway, so skip it.
            try { adapter.cancelDiscovery() } catch (_: SecurityException) {}
            // Some dongles only accept the insecure socket or the hidden channel-1 variant.
            val attempts: List<() -> BluetoothSocket> = listOf(
                { device.createRfcommSocketToServiceRecord(SPP) },
                { device.createInsecureRfcommSocketToServiceRecord(SPP) },
                {
                    device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                        .invoke(device, 1) as BluetoothSocket
                },
            )
            var last: Exception? = null
            for (make in attempts) {
                val s = try { make() } catch (e: Exception) { last = e; continue }
                try {
                    s.connect()
                    return@withContext s
                } catch (e: IOException) {
                    last = e
                    try { s.close() } catch (_: IOException) {}
                }
            }
            throw ObdError.NotConnected(
                "Verbindung mit ${device.name ?: address} fehlgeschlagen. Dongle eingesteckt, Zündung an? (${last?.message ?: "unbekannt"})")
        }
        socket = opened
        isOpen = true
        startReader(opened)
    }

    private fun startReader(s: BluetoothSocket) {
        reader = Thread {
            val buffer = ByteArray(2048)
            try {
                val input = s.inputStream
                while (true) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    val text = String(buffer, 0, n, Charsets.UTF_8)
                    main.post { if (socket === s) onData?.invoke(text) }
                }
            } catch (_: IOException) {
            }
            main.post { if (socket === s) isOpen = false }
        }.apply {
            name = "obd-bt-reader"
            isDaemon = true
            start()
        }
    }

    override fun close() {
        isOpen = false
        val s = socket
        socket = null
        try { s?.close() } catch (_: IOException) {}
        reader = null
    }

    override fun write(text: String) {
        val s = socket ?: return
        val bytes = text.toByteArray(Charsets.UTF_8)
        writer.execute {
            try {
                s.outputStream.write(bytes)
                s.outputStream.flush()
            } catch (_: IOException) {
                main.post { if (socket === s) isOpen = false }
            }
        }
    }

    companion object {
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        fun adapter(context: Context): BluetoothAdapter? =
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

        /** Devices paired in the Android Bluetooth settings, OBD dongles first. */
        fun pairedDevices(context: Context): List<PairedDevice> {
            val adapter = adapter(context) ?: return emptyList()
            return try {
                adapter.bondedDevices.orEmpty()
                    .map { PairedDevice(it.address, it.name ?: it.address) }
                    .sortedBy { if (looksLikeDongle(it.name)) 0 else 1 }
            } catch (_: SecurityException) {
                emptyList()
            }
        }

        fun looksLikeDongle(name: String): Boolean {
            val n = name.lowercase()
            return listOf("obd", "elm", "vlink", "vgate", "obdlink", "stn").any { n.contains(it) }
        }
    }
}
