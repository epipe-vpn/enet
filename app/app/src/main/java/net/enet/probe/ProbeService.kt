package net.enet.probe

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the probe. It uses the `specialUse` type because
 * the probe must stay connected indefinitely (the `dataSync` type is capped at
 * ~6 hours per day on Android 15). A wake lock keeps checks running with the
 * screen off, and `START_STICKY` brings the service back after a kill.
 */
class ProbeService : Service(), ProbeClient.Events {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var client: ProbeClient? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var ticker: Job? = null
    private var trafficJob: Job? = null
    private var config: ProbeConfig? = null

    @Volatile
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopProbe()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                Settings.setWasRunning(this, true)
                startProbe(Settings.load(this))
                return START_STICKY
            }

            // Sticky restart: no intent, decide from persisted state.
            else -> {
                if (Settings.wasRunning(this)) {
                    startProbe(Settings.load(this))
                    return START_STICKY
                }
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away must not stop the probe.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        ticker?.cancel()
        ticker = null
        trafficJob?.cancel()
        trafficJob = null
        client?.stop()
        client = null
        releaseLocks()
        scope.cancel()
        if (foreground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foreground = false
        }
        super.onDestroy()
    }

    // ---- lifecycle -------------------------------------------------------

    private fun startProbe(cfg: ProbeConfig) {
        if (client != null) {
            ProbeStore.log("probe already running, ignoring start")
            return
        }
        if (!cfg.valid) {
            ProbeStore.log("invalid server address: \"${cfg.server}\"")
            ProbeStore.update { it.copy(status = ProbeStore.Status.ERROR, detail = "invalid server") }
            Settings.setWasRunning(this, false)
            stopSelf()
            return
        }

        config = cfg
        acquireLocks(cfg.keepAwake)
        ProbeStore.update {
            it.copy(
                running = true,
                status = ProbeStore.Status.CONNECTING,
                detail = "",
                server = cfg.server,
                done = 0,
                failed = 0,
                startedAt = System.currentTimeMillis(),
                rxBytes = 0,
                txBytes = 0,
            )
        }
        ProbeStore.log(
            "starting probe → ${cfg.endpoint} " +
                "(jobs=${cfg.jobs}, timeout=${cfg.timeoutSecs}s, wake=${if (cfg.keepAwake) "on" else "off"})",
        )

        goForeground()
        client = ProbeClient(cfg, this).also { it.start() }
        startTicker()
        startTrafficSampling()
    }

    private fun stopProbe() {
        ProbeStore.log("stopping probe")
        ticker?.cancel()
        ticker = null
        trafficJob?.cancel()
        trafficJob = null
        client?.stop()
        client = null
        config = null
        releaseLocks()
        Settings.setWasRunning(this, false)
        ProbeStore.update { it.copy(running = false, status = ProbeStore.Status.STOPPED, detail = "") }
        if (foreground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foreground = false
        }
        stopSelf()
    }

    private fun goForeground() {
        if (foreground) return
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, Notifications.ID_PROBE, buildNotification(), type)
        foreground = true
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                refreshNotification()
                delay(3_000)
            }
        }
    }

    /**
     * Samples [TrafficStats] for this app's UID once a second. Everything the
     * probe does (WebSocket frames plus proxied traffic through the Go core)
     * leaves the app over its own sockets, so the per-UID counters are the real
     * consumed traffic.
     */
    private fun startTrafficSampling() {
        trafficJob?.cancel()
        val uid = Process.myUid()
        val baseRx = TrafficStats.getUidRxBytes(uid)
        val baseTx = TrafficStats.getUidTxBytes(uid)
        if (baseRx < 0 || baseTx < 0) {
            ProbeStore.log("traffic stats unavailable on this device")
            return
        }
        trafficJob = scope.launch {
            while (isActive) {
                val rx = TrafficStats.getUidRxBytes(uid)
                val tx = TrafficStats.getUidTxBytes(uid)
                if (rx >= 0 && tx >= 0) {
                    ProbeStore.update {
                        it.copy(
                            rxBytes = (rx - baseRx).coerceAtLeast(0),
                            txBytes = (tx - baseTx).coerceAtLeast(0),
                        )
                    }
                }
                delay(1_000)
            }
        }
    }

    private fun refreshNotification() {
        if (!foreground) return
        try {
            getSystemService(NotificationManager::class.java)
                ?.notify(Notifications.ID_PROBE, buildNotification())
        } catch (_: SecurityException) {
            // Notifications disabled; the service itself keeps running.
        }
    }

    private fun buildNotification(): android.app.Notification {
        val state = ProbeStore.state.value
        val endpoint = config?.endpoint ?: state.server.ifBlank { "—" }
        val title = when (state.status) {
            ProbeStore.Status.CONNECTED -> "Проба активна"
            ProbeStore.Status.CONNECTING -> "Подключение…"
            ProbeStore.Status.RECONNECTING -> "Переподключение…"
            ProbeStore.Status.ERROR -> "Ошибка пробы"
            else -> "ENET Probe"
        }
        val uptime = if (state.startedAt > 0) {
            formatUptime((System.currentTimeMillis() - state.startedAt) / 1000)
        } else {
            "—"
        }
        val text = buildString {
            append(endpoint)
            append(" · ")
            append(getString(R.string.notif_stats, state.done, state.failed))
            append(" · ")
            append(uptime)
            if (state.status == ProbeStore.Status.RECONNECTING && state.detail.isNotBlank()) {
                append("\n")
                append(state.detail)
            }
        }
        return Notifications.probe(this, title, text)
    }

    // ---- locks -----------------------------------------------------------

    @Suppress("DEPRECATION") // HIGH_PERF is the strongest Wi-Fi lock available.
    private fun acquireLocks(keepAwake: Boolean) {
        if (!keepAwake) return
        try {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ENETProbe::probe")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (t: Throwable) {
            ProbeStore.log("wake lock unavailable: ${t.message}")
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ENETProbe::wifi")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (t: Throwable) {
            ProbeStore.log("wifi lock unavailable: ${t.message}")
        }
    }

    private fun releaseLocks() {
        try {
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (_: Throwable) {
        }
        wifiLock = null
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    // ---- ProbeClient.Events (any thread) ---------------------------------

    override fun onConnecting() {
        ProbeStore.update {
            if (it.status == ProbeStore.Status.CONNECTED || it.status == ProbeStore.Status.RECONNECTING) {
                it.copy(status = ProbeStore.Status.RECONNECTING)
            } else {
                it.copy(status = ProbeStore.Status.CONNECTING)
            }
        }
    }

    override fun onConnected() {
        ProbeStore.update { it.copy(status = ProbeStore.Status.CONNECTED, detail = "") }
        refreshNotification()
    }

    override fun onDisconnected(reason: String) {
        ProbeStore.update { it.copy(status = ProbeStore.Status.RECONNECTING, detail = reason) }
        ProbeStore.log("disconnected: $reason")
        refreshNotification()
    }

    override fun onFatal(message: String) {
        ProbeStore.update { it.copy(status = ProbeStore.Status.ERROR, detail = message) }
        ProbeStore.log("fatal: $message")
        stopProbe()
    }

    override fun onCheckFinished(done: Long, failed: Long) {
        ProbeStore.update {
            it.copy(done = done, failed = failed)
        }
    }

    // ---- helpers ---------------------------------------------------------

    private fun formatUptime(totalSecs: Long): String {
        val h = totalSecs / 3600
        val m = (totalSecs % 3600) / 60
        val s = totalSecs % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    companion object {
        const val ACTION_START = "net.enet.probe.action.START"
        const val ACTION_STOP = "net.enet.probe.action.STOP"

        fun start(context: Context) {
            val intent = Intent(context, ProbeService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ProbeService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
