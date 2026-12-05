package net.enet.probe

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide observable state. Service and UI live in the same process, so a
 * plain singleton with [StateFlow]s is enough; no binder is needed.
 */
object ProbeStore {

    enum class Status { IDLE, CONNECTING, CONNECTED, RECONNECTING, ERROR, STOPPED }

    data class State(
        val running: Boolean = false,
        val status: Status = Status.IDLE,
        val detail: String = "",
        val server: String = "",
        val done: Long = 0,
        val failed: Long = 0,
        val startedAt: Long = 0,
        val rxBytes: Long = 0,
        val txBytes: Long = 0,
    )

    private const val MAX_LOG_LINES = 500
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    fun update(block: (State) -> State) = _state.update(block)

    fun log(line: String) {
        if (line.isBlank()) return
        val stamped = "${LocalTime.now().format(timeFormat)}  $line"
        _log.update { (it + stamped).takeLast(MAX_LOG_LINES) }
    }

    fun clearLog() {
        _log.value = emptyList()
    }

    fun reset() {
        _state.value = State()
        clearLog()
    }
}
