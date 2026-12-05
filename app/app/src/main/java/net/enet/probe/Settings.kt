package net.enet.probe

import android.content.Context

/** Thin SharedPreferences wrapper for the probe configuration. */
object Settings {
    private const val FILE = "probe"

    private const val K_SERVER = "server"
    private const val K_TOKEN = "token"
    private const val K_TLS = "tls"
    private const val K_JOBS = "jobs"
    private const val K_TIMEOUT = "timeout"
    private const val K_KEEP_AWAKE = "keep_awake"
    private const val K_IP_MODE = "ip_mode"
    private const val K_AUTO_START = "auto_start"
    private const val K_WAS_RUNNING = "was_running"

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(context: Context): ProbeConfig {
        val p = prefs(context)
        return ProbeConfig(
            server = p.getString(K_SERVER, "").orEmpty(),
            token = p.getString(K_TOKEN, "").orEmpty(),
            tls = p.getBoolean(K_TLS, true),
            jobs = p.getInt(K_JOBS, 64).coerceIn(1, 256),
            timeoutSecs = p.getInt(K_TIMEOUT, 10).coerceIn(1, 120),
            keepAwake = p.getBoolean(K_KEEP_AWAKE, true),
            ipMode = p.getString(K_IP_MODE, null)
                ?.let { name -> IpMode.entries.firstOrNull { it.name == name } }
                ?: IpMode.AUTO,
        )
    }

    fun save(context: Context, cfg: ProbeConfig) {
        prefs(context).edit()
            .putString(K_SERVER, cfg.server)
            .putString(K_TOKEN, cfg.token)
            .putBoolean(K_TLS, cfg.tls)
            .putInt(K_JOBS, cfg.jobs)
            .putInt(K_TIMEOUT, cfg.timeoutSecs)
            .putBoolean(K_KEEP_AWAKE, cfg.keepAwake)
            .putString(K_IP_MODE, cfg.ipMode.name)
            .apply()
    }

    fun autoStart(context: Context): Boolean = prefs(context).getBoolean(K_AUTO_START, false)

    fun setAutoStart(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(K_AUTO_START, value).apply()
    }

    /** Remembers the last intent so a sticky service can resume after a kill. */
    fun wasRunning(context: Context): Boolean = prefs(context).getBoolean(K_WAS_RUNNING, false)

    fun setWasRunning(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(K_WAS_RUNNING, value).apply()
    }
}
