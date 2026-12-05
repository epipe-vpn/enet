package net.enet.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts the probe after a reboot or an app update when autostart is on. */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!Settings.autoStart(context)) return

        val cfg = Settings.load(context)
        if (!cfg.valid) return

        try {
            ProbeService.start(context)
        } catch (t: Throwable) {
            // Android 12+ may forbid starting a foreground service from the
            // background; tell the user to open the app instead.
            Notifications.ensureChannels(context)
            Notifications.alert(
                context,
                context.getString(R.string.autostart_blocked_title),
                context.getString(R.string.autostart_blocked_text),
            )
        }
    }
}
