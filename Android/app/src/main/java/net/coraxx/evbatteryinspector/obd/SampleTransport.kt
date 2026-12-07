package net.coraxx.evbatteryinspector.obd

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A pretend car that answers from a vehicle file's sample log (vehicles/obd-log-<id>-sample.txt),
 * for the demo of cars the simulated car does not know. Every request gets the answer the log
 * holds for it; anything else answers NO DATA.
 */
class SampleTransport(log: String) : ObdTransport {
    override var onData: ((String) -> Unit)? = null
    override var isOpen = false
        private set
    private val answers = mutableMapOf<String, MutableList<String>>()
    private val next = mutableMapOf<String, Int>()
    private var header = ""
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    init {
        // A log line looks like "00:00:00 > 220101  < 03E 0:620101FFF7E7 1:...": every
        // whitespace-separated token after "<" was one line of the adapter's answer.
        var header = ""
        for (line in log.lines()) {
            val gt = line.indexOf(" > ")
            if (gt < 0) continue
            val lt = line.indexOf("  < ", gt + 3)
            if (lt < 0) continue
            val command = line.substring(gt + 3, lt).replace(" ", "").uppercase()
            val answer = line.substring(lt + 4).trim().split(Regex("\\s+")).joinToString("\r")
            if (command.startsWith("ATSH")) header = command.substring(4)
            if (command.startsWith("AT") || command.startsWith("ST")) continue
            answers.getOrPut("$header|$command") { mutableListOf() } += answer
        }
    }

    override suspend fun open() {
        isOpen = true
    }

    override fun close() {
        isOpen = false
    }

    override fun write(text: String) {
        val command = text.replace(" ", "").trim().uppercase()
        if (command.isEmpty()) return
        val answer = when {
            command == "ATZ" -> {
                header = ""
                "\r\rELM327 v1.4b (Demo)"
            }
            command == "ATRV" -> "13.9V"
            command == "ATDPN" -> "A6"
            command == "AT@1" -> "Demo adapter"
            command == "STI" || command == "STDI" -> "?"
            command.startsWith("AT") || command.startsWith("ST") -> {
                if (command.startsWith("ATSH")) header = command.substring(4)
                "OK"
            }
            else -> answers["$header|$command"]?.takeIf { it.isNotEmpty() }?.let { list ->
                // Repeats the recorded answers in turn, so a log with several readings moves a little.
                val i = next["$header|$command"] ?: 0
                next["$header|$command"] = i + 1
                list[i % list.size]
            } ?: "NO DATA"
        }
        scope.launch {
            delay(6)
            if (isOpen) onData?.invoke("$answer\r\r>")
        }
    }
}
