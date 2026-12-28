package app.abroadlog

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Runs only while a flight is in the air. A foreground service keeps the app from being frozen,
 * so HyperOS cannot hold the landing alarm back until the app is opened again.
 */
class FlightService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val finish = Runnable {
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(finish)
        super.onDestroy()
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        Alerts.channel(this)
        val n = Alerts.flightNotification(this)
        try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(Alerts.LIVE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(Alerts.LIVE_ID, n)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        handler.removeCallbacks(finish)
        if (!Alerts.inFlight(this)) {
            finish.run()
            return START_NOT_STICKY
        }
        handler.postDelayed(finish, Alerts.millisLeft(this) + 1000)
        return START_STICKY
    }

    companion object {
        /** Android may refuse a start from the background. The alarms are still set in that case. */
        fun start(c: Context) {
            try { ContextCompat.startForegroundService(c, Intent(c, FlightService::class.java)) } catch (e: Exception) { }
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, FlightService::class.java))
        }
    }
}

private fun tryOpen(c: Context, i: Intent): Boolean =
    try { c.startActivity(i); true } catch (e: Exception) { false }

/** Android's own page for the alert channel, where any sound on the phone can be picked. */
fun openSoundSettings(c: Context) {
    Alerts.channel(c)
    val ch = if (Alerts.flag(c, "alarm", false)) Alerts.alarmChannel(c) else Alerts.CH
    tryOpen(
        c, Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, ch)
    )
}

/** Xiaomi's Autostart list. Other phones, or a changed HyperOS, fall back to the app's own settings page. */
fun openAutostart(c: Context) {
    val miui = Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
    if (!tryOpen(c, miui))
        tryOpen(c, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.packageName)))
}
