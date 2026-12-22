package app.abroadlog

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Exact local alarms keyed to the arrival time, so they fire with the app closed. Re-planned on every refresh. */
object Alerts {
    const val CH = "flight"
    val IV = listOf(30, 15, 10, 5, 2, 1, 0)
    private val HM = DateTimeFormatter.ofPattern("HH:mm")

    private fun prefs(c: Context) = c.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    fun enabled(c: Context) = NotificationManagerCompat.from(c).areNotificationsEnabled()

    fun channel(c: Context) {
        val ch = NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_HIGH)
            .setName("Flight alerts").setVibrationEnabled(true).build()
        NotificationManagerCompat.from(c).createNotificationChannel(ch)
    }

    private fun title(d: String, m: Int) = if (m > 0) "$d in $m min" else "Landed: $d"

    private fun body(t: Trip, plane: String): String {
        val u = Instant.ofEpochSecond(t.arr).atZone(ZoneOffset.UTC).format(HM)
        val l = Instant.ofEpochSecond(t.arr).atZone(ZoneId.systemDefault()).format(HM)
        return "Arrival $u TCT / $l local, $plane"
    }

    private fun set(c: Context, id: Int, at: Long, title: String, body: String) {
        val am = c.getSystemService(AlarmManager::class.java)
        val i = Intent(c, AlertReceiver::class.java).putExtra("id", id).putExtra("t", title).putExtra("b", body)
        val pi = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    private fun cancelAll(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        for (m in IV) {
            val pi = PendingIntent.getBroadcast(
                c, 1000 + m, Intent(c, AlertReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) { am.cancel(pi); pi.cancel() }
        }
    }

    /** Returns how many alerts are scheduled for the current flight. */
    fun plan(c: Context, trip: Trip?, plane: String, mins: Set<Int>): Int {
        val p = prefs(c)
        val on = enabled(c)
        val key = if (trip == null || !on) "none|$on" else "${trip.arrMs / 15000}|${trip.dest}|${mins.sorted()}"
        if (key == p.getString("pk", null)) return p.getInt("pn", 0)
        cancelAll(c)
        var n = 0
        val e = p.edit()
        if (trip != null && on) {
            channel(c)
            val now = System.currentTimeMillis()
            val text = body(trip, plane)
            for (m in mins) {
                val at = trip.arrMs - m * 60_000L
                if (at > now + 3000) { set(c, 1000 + m, at, title(trip.dest, m), text); n++ }
            }
            e.putLong("arr", trip.arrMs).putString("dest", trip.dest).putString("body", text)
                .putString("bm", mins.sorted().joinToString(","))
        } else {
            e.putLong("arr", 0)
        }
        e.putString("pk", key).putInt("pn", n).apply()
        return n
    }

    /** Alarms do not survive a reboot, so the boot receiver puts the stored ones back. */
    fun restore(c: Context) {
        val p = prefs(c)
        val arr = p.getLong("arr", 0)
        val now = System.currentTimeMillis()
        if (arr <= now || !enabled(c)) return
        val dest = p.getString("dest", "") ?: ""
        val text = p.getString("body", "") ?: ""
        val mins = (p.getString("bm", "") ?: "").split(",").mapNotNull { it.toIntOrNull() }
        channel(c)
        for (m in mins) {
            val at = arr - m * 60_000L
            if (at > now + 3000) set(c, 1000 + m, at, title(dest, m), text)
        }
    }

    fun test(c: Context) {
        channel(c)
        set(c, 999, System.currentTimeMillis() + 5000, "Test alert", "Flight alerts are working.")
    }
}

class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Alerts.channel(c)
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(c, Alerts.CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(i.getStringExtra("t"))
            .setContentText(i.getStringExtra("b"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try { NotificationManagerCompat.from(c).notify(i.getIntExtra("id", 0), n) } catch (e: SecurityException) { }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED) Alerts.restore(c)
    }
}
