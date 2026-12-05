package net.enet.probe

/** Which IP family the probe may use when dialing the server. */
enum class IpMode(val label: String) {
    AUTO("Авто (IPv6)"),
    V4("IPv4"),
    V6("IPv6"),
}

/**
 * Everything the probe needs to reach the server. `server` is always
 * `host:port`; the scheme is chosen by [tls].
 */
data class ProbeConfig(
    val server: String = "",
    val token: String = "",
    val tls: Boolean = true,
    val jobs: Int = 64,
    val timeoutSecs: Int = 10,
    val keepAwake: Boolean = true,
    val ipMode: IpMode = IpMode.AUTO,
) {
    val endpoint: String
        get() = (if (tls) "wss://" else "ws://") + server

    val valid: Boolean
        get() {
            val idx = server.lastIndexOf(':')
            if (idx <= 0 || idx == server.length - 1) return false
            val port = server.substring(idx + 1).toIntOrNull() ?: return false
            return port in 1..65535 && server.substring(0, idx).isNotBlank()
        }
}
