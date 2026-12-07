package net.coraxx.evbatteryinspector.obd

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/** Talks to a Wi-Fi OBD adapter over a plain TCP connection (commonly 192.168.0.10:35000). */
class WifiTransport(private val context: Context, private val host: String, private val port: Int) : ObdTransport {
    override var onData: ((String) -> Unit)? = null
    @Volatile override var isOpen = false
        private set

    private var socket: Socket? = null
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()

    override suspend fun open() {
        val unreachable = ObdError.NotConnected(
            "Adapter unter $host:$port nicht erreichbar. Ist das Handy mit dem WLAN des Adapters verbunden?")
        if (port !in 1..65535) throw unreachable
        val s = withContext(Dispatchers.IO) {
            try {
                Socket().apply {
                    // The adapter's Wi-Fi has no internet, so Android would otherwise send the
                    // connection out over mobile data. Pin it to the Wi-Fi network.
                    wifiNetwork()?.bindSocket(this)
                    tcpNoDelay = true
                    connect(InetSocketAddress(host, port), 6000)
                }
            } catch (e: IOException) {
                throw unreachable
            }
        }
        socket = s
        isOpen = true
        Thread {
            val buffer = ByteArray(4096)
            try {
                val input = s.getInputStream()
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
            name = "obd-wifi-reader"
            isDaemon = true
            start()
        }
    }

    private fun wifiNetwork() = (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.let { cm ->
        @Suppress("DEPRECATION")
        cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    override fun close() {
        isOpen = false
        val s = socket
        socket = null
        try { s?.close() } catch (_: IOException) {}
    }

    override fun write(text: String) {
        val s = socket ?: return
        val bytes = text.toByteArray(Charsets.UTF_8)
        writer.execute {
            try {
                s.getOutputStream().write(bytes)
                s.getOutputStream().flush()
            } catch (_: IOException) {
                main.post { if (socket === s) isOpen = false }
            }
        }
    }
}
