package net.coraxx.evbatteryinspector.obd

import net.coraxx.evbatteryinspector.i18n.L
import kotlinx.coroutines.delay
import net.coraxx.evbatteryinspector.model.hex

/**
 * A byte pipe to an ELM327/STN adapter. Everything, including [onData], runs on the main thread,
 * like the iOS version's main actor.
 */
interface ObdTransport {
    var onData: ((String) -> Unit)?
    val isOpen: Boolean
    suspend fun open()
    fun close()
    fun write(text: String)
}

/** The message is built when read, so it follows the app's language. */
sealed class ObdError(private val text: () -> String) : Exception() {
    override val message: String get() = text()

    object Timeout : ObdError({ L.obdTimeout })
    class NotConnected(why: String) : ObdError({ why })
    class Adapter(val text: String) : ObdError({ L.obdAdapter(text) })
    class Negative(val code: Int) : ObdError({ L.obdNegative(String.format("%02X", code)) })
    object NoData : ObdError({ L.obdNoData })
    class Malformed(val text: String) : ObdError({ L.obdMalformed(text) })
}

/** Speaks the ELM327 command set and UDS "read data by identifier" on top of a transport. */
class ElmClient(val transport: ObdTransport) {
    var log: (String) -> Unit = {}
    private val buffer = StringBuilder()

    /** What the adapter delivered on diagnostic requests, for the adapter check of a report. */
    data class Stats(
        var requests: Int = 0,
        /** Requests the car answered, positively or with a refusal. */
        var answers: Int = 0,
        /** Requests that came back before the timeout, and the time they took together. */
        var completed: Int = 0,
        var seconds: Double = 0.0,
        /** The longest answer in bytes. */
        var longest: Int = 0,
        /** Adapter error words such as BUFFERFULL or CANERROR. */
        val problems: MutableList<String> = mutableListOf(),
    )
    var stats = Stats()

    init {
        transport.onData = { buffer.append(it) }
    }

    /** Sends one command and returns everything up to the adapter's prompt. */
    suspend fun send(command: String, timeout: Double = 4.0): String {
        if (!transport.isOpen) throw ObdError.NotConnected(L.obdDisconnected)
        buffer.setLength(0)
        transport.write(command + "\r")
        val raw = waitForPrompt(timeout)
        log("> $command  < ${raw.replace("\r", " ").trim()}")
        return raw
    }

    private suspend fun waitForPrompt(timeout: Double): String {
        val deadline = System.currentTimeMillis() + (timeout * 1000).toLong()
        while (!buffer.contains(">")) {
            if (System.currentTimeMillis() > deadline) throw ObdError.Timeout
            if (!transport.isOpen) throw ObdError.NotConnected(L.obdDisconnected)
            delay(4)
        }
        val raw = buffer.toString().replace(">", "")
        buffer.setLength(0)
        return raw
    }

    /** Sends a configuration command that must answer OK. */
    suspend fun at(command: String) {
        val raw = send(command)
        if (!raw.uppercase().contains("OK")) throw ObdError.Adapter("$command → ${raw.trim()}")
    }

    /** Resets the adapter and applies the base settings every profile relies on. */
    suspend fun reset(): String {
        val id = send("ATZ", timeout = 8.0)
        delay(300)
        send("ATE0")
        send("ATE0")
        at("ATL0")
        at("ATS0")
        at("ATH0")
        at("ATCAF1")
        at("ATAT1")
        return id.trim()
    }

    /** Points requests at one control unit and sets up flow control for long answers. */
    suspend fun target(tx: String, rx: String) {
        at("ATSH$tx")
        at("ATCRA$rx")
        at("ATFCSH$tx")
        at("ATFCSD300000")
        at("ATFCSM1")
    }

    /** Sends a diagnostic request and returns the reassembled answer bytes. */
    suspend fun request(hex: String, timeout: Double = 4.0): IntArray {
        stats.requests += 1
        val started = System.nanoTime()
        val raw = send(hex, timeout)
        stats.completed += 1
        stats.seconds += (System.nanoTime() - started) / 1e9
        try {
            val bytes = parsePayload(raw)
            stats.answers += 1
            stats.longest = maxOf(stats.longest, bytes.size)
            return bytes
        } catch (e: ObdError.Negative) {
            stats.answers += 1
            throw e
        } catch (e: ObdError.Adapter) {
            stats.problems += e.text
            throw e
        }
    }

    /** Reads one data identifier and returns the bytes after the echoed identifier. */
    suspend fun readDID(did: Int): IntArray {
        val bytes = request(String.format("22%04X", did))
        if (bytes.size < 3 || bytes[0] != 0x62 || bytes[1] != (did shr 8) || bytes[2] != (did and 0xFF)) {
            throw ObdError.Malformed(bytes.hex)
        }
        return bytes.copyOfRange(3, bytes.size)
    }

    /** Reads the vehicle identification number from the currently targeted control unit. */
    suspend fun readVIN(): String? {
        val data = try { readDID(0xF190) } catch (e: ObdError) { return null }
        val text = data.filter { it in 0x30..0x39 || it in 0x41..0x5A }.map { it.toChar() }.joinToString("")
        return if (text.length == 17) text else null
    }

    /** Listens to broadcast traffic for a while (STN adapters) and returns the raw frame lines. */
    suspend fun monitor(seconds: Double): List<String> {
        if (!transport.isOpen) throw ObdError.NotConnected(L.obdDisconnected)
        buffer.setLength(0)
        transport.write("STM\r")
        delay((seconds * 1000).toLong())
        transport.write(" ")
        val raw = waitForPrompt(3.0)
        val lines = raw.split('\r', '\n').map { it.replace(" ", "").uppercase() }.filter { it.isNotEmpty() }
        log("> STM  < ${lines.size} lines")
        stats.requests += 1
        if (lines.isNotEmpty()) stats.answers += 1
        if (lines.size <= 2 && lines.firstOrNull()?.contains("?") == true) throw ObdError.Adapter("STM not supported")
        return lines
    }

    companion object {
        /** Turns the adapter's text answer (single or multi-frame) into payload bytes. */
        fun parsePayload(raw: String): IntArray {
            val lines = raw.split('\r', '\n').map { it.replace(" ", "").uppercase() }
                .filter { it.isNotEmpty() && !it.startsWith("SEARCHING") }
            if (lines.isEmpty()) throw ObdError.NoData
            if (lines.any { it.contains("NODATA") }) throw ObdError.NoData
            for (marker in listOf("ERROR", "UNABLE", "STOPPED", "BUSBUSY", "BUFFERFULL", "?")) {
                lines.firstOrNull { it.contains(marker) }?.let { throw ObdError.Adapter(it) }
            }

            val multi = StringBuilder()
            var declared: Int? = null
            val singles = mutableListOf<String>()
            for (line in lines) {
                val colon = line.indexOf(':')
                if (colon >= 0) {
                    multi.append(line.substring(colon + 1))
                } else if (line.length <= 3 && lines.size > 1 && line.toIntOrNull(16) != null) {
                    declared = line.toInt(16)
                } else if (line.length == 6 && line.startsWith("7F") && line.endsWith("78")) {
                    continue    // "response pending", the real answer follows
                } else {
                    singles.add(line)
                }
            }
            val hex = if (multi.isEmpty()) singles.lastOrNull() ?: "" else multi.toString()
            var bytes = bytesFromHex(hex)
            declared?.let { if (bytes.size > it) bytes = bytes.copyOf(it) }
            if (bytes.isEmpty()) throw ObdError.NoData
            if (bytes[0] == 0x7F) throw ObdError.Negative(if (bytes.size > 2) bytes[2] else 0)
            return bytes
        }

        fun bytesFromHex(hex: String): IntArray {
            if (hex.length % 2 != 0 || !hex.all { it.isDigit() || it in 'A'..'F' || it in 'a'..'f' }) {
                throw ObdError.Malformed(hex)
            }
            return IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
        }

        /** The terminal only lets through adapter commands and read-only diagnostic services. */
        fun isReadOnly(command: String): Boolean {
            val c = command.replace(" ", "").uppercase()
            if (c.startsWith("STPX")) return false
            if (c.startsWith("AT") || c.startsWith("ST")) return true
            return listOf("01", "02", "03", "06", "07", "09", "0A", "19", "22", "3E", "1001", "1003").any { c.startsWith(it) }
        }
    }
}
