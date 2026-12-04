package com.rajma.agent.cloud

/**
 * Incremental Server-Sent Events parser. Implemented as an explicit state machine so it is
 * unit-testable without any network or Android dependency.
 */
class SseParser {
    private var eventField: String? = null
    private val dataField = StringBuilder()

    /** Feed one CRLF-stripped line. Returns an event when a full event was assembled. */
    fun feed(line: String): SseEvent? {
        if (line.isEmpty()) return flush()
        if (line.startsWith(":")) return null // comment / keep-alive
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "event" -> eventField = value
            "data" -> {
                if (dataField.isNotEmpty()) dataField.append('\n')
                dataField.append(value)
            }
            "id", "retry" -> { /* ignored: idempotent single-shot streams */ }
        }
        return null
    }

    private fun flush(): SseEvent? {
        if (eventField == null && dataField.isEmpty()) return null
        val evt = SseEvent(eventField, dataField.toString())
        eventField = null
        dataField.clear()
        return evt
    }
}

data class SseEvent(val event: String?, val data: String) {
    val isDone: Boolean get() = data.trim() == "[DONE]"
}