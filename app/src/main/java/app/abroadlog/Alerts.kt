package app.abroadlog

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.text.format.DateFormat
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** Exact local alarms keyed to the arrival time, so they fire with the app closed. Re-planned on every refresh. */
object Alerts {
    const val CH = "flight_v2"
    /** Landing alarm tones offered in Settings: file name in res/raw to its label. */
    val TONES = listOf("landing_alarm" to "Station bell", "alarm_cabin" to "Cabin ding-dong", "alarm_radar" to "Urgent beeps")

    fun tone(c: Context) = prefs(c).getString("tone", null) ?: TONES.first().first
    fun setTone(c: Context, v: String) { prefs(c).edit().putString("tone", v).apply() }

    /** Each tone has its own channel, because Android fixes a channel's sound when it is created. */
    private fun alarmId(name: String) = "landing_alarm_v4_$name"
    fun alarmChannel(c: Context) = alarmId(tone(c))

    private var player: MediaPlayer? = null

    /** Plays a tone on the alarm volume so it can be heard while choosing. */
    fun preview(c: Context, name: String) {
        player?.release()
        player = null
        try {
            val p = MediaPlayer()
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            p.setDataSource(c.applicationContext, Uri.parse("android.resource://${c.packageName}/raw/$name"))
            p.setOnCompletionListener { it.release(); if (player === it) player = null }
            p.prepare()
            p.start()
            player = p
        } catch (e: Exception) { }
    }
    const val CH_LIVE = "flight_live"
    const val LIVE_ID = 2000
    const val STOP_ID = 998
    val IV = listOf(30, 15, 10, 5, 2, 1, 0)
    private val HM24 = DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.US)
    private val HM12 = DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US)

    private fun prefs(c: Context) = c.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    fun enabled(c: Context) = NotificationManagerCompat.from(c).areNotificationsEnabled()
    fun flag(c: Context, k: String, d: Boolean) = prefs(c).getBoolean(k, d)
    fun setFlag(c: Context, k: String, v: Boolean) { prefs(c).edit().putBoolean(k, v).apply() }

    fun channel(c: Context) {
        val nm = NotificationManagerCompat.from(c)
        // A channel's sound cannot change after it is created, so the old channels are removed and new ones made.
        nm.deleteNotificationChannel("flight")
        nm.deleteNotificationChannel("landing_alarm")
        nm.deleteNotificationChannel("landing_alarm_v2")
        nm.deleteNotificationChannel("landing_alarm_v3")
        // Sounds are addressed by name: resource numbers can change between builds.
        fun sound(name: String) = Uri.parse("android.resource://${c.packageName}/raw/$name")
        val soft = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName("Flight alerts").setVibrationEnabled(true)
                .setSound(sound("cabin_chime"), soft).build()
        )
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        for ((name, label) in TONES) nm.createNotificationChannel(
            NotificationChannelCompat.Builder(alarmId(name), NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName("Landing alarm: $label").setVibrationEnabled(true)
                .setSound(sound(name), attrs).build()
        )
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CH_LIVE, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("Flight countdown").setVibrationEnabled(false).build()
        )
    }

    private fun title(d: String, m: Int) = if (m > 0) "$d in $m min" else "Landed: $d"

    private fun body(c: Context, t: Trip, plane: String): String {
        val is24 = DateFormat.is24HourFormat(c)
        val u = Instant.ofEpochSecond(t.arr).atZone(ZoneOffset.UTC).format(HM24)
        val l = Instant.ofEpochSecond(t.arr).atZone(ZoneId.systemDefault()).format(if (is24) HM24 else HM12)
        return "Arrival $u TCT / $l" + (if (is24) " local" else "") + ", $plane"
    }

    private fun openApp(c: Context) = PendingIntent.getActivity(
        c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun set(
        c: Context, id: Int, at: Long, title: String, body: String, ch: String,
        dest: String = "", arrMs: Long = 0L, clock: Boolean = true
    ) {
        val am = c.getSystemService(AlarmManager::class.java)
        val i = Intent(c, AlertReceiver::class.java)
            .putExtra("id", id).putExtra("t", title).putExtra("b", body).putExtra("ch", ch)
            .putExtra("d", dest).putExtra("arr", arrMs)
        val pi = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms())
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else if (clock)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, openApp(c)), pi)
        else
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    private fun cancelAll(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        for (m in IV + (STOP_ID - 1000)) {
            val pi = PendingIntent.getBroadcast(
                c, 1000 + m, Intent(c, AlertReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) { am.cancel(pi); pi.cancel() }
        }
        NotificationManagerCompat.from(c).cancel(LIVE_ID)
    }

    /** A countdown the system itself keeps ticking in the notification shade. */
    private fun countdown(c: Context, dest: String, text: String, arrMs: Long) =
        NotificationCompat.Builder(c, CH_LIVE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (dest == "Torn") "Returning to Torn" else "Flying to $dest")
            .setContentText(text)
            .setWhen(arrMs).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp(c))

    private fun postLive(c: Context, dest: String, text: String, arrMs: Long) {
        val n = countdown(c, dest, text, arrMs)
            .setTimeoutAfter((arrMs - System.currentTimeMillis()).coerceAtLeast(1000L) + 3000L)
            .build()
        try { NotificationManagerCompat.from(c).notify(LIVE_ID, n) } catch (e: SecurityException) { }
    }

    fun inFlight(c: Context) = prefs(c).getLong("arr", 0) > System.currentTimeMillis()

    fun millisLeft(c: Context) = (prefs(c).getLong("arr", 0) - System.currentTimeMillis()).coerceAtLeast(0L)

    fun flightNotification(c: Context): android.app.Notification {
        val p = prefs(c)
        return countdown(c, p.getString("dest", "") ?: "", p.getString("body", "") ?: "", p.getLong("arr", 0)).build()
    }

    /** Starts the service and the one alarm that shuts it down after landing. */
    private fun keepAwake(c: Context, arrMs: Long) {
        set(c, STOP_ID, arrMs + 2000, "", "", CH)
        FlightService.start(c)
    }

    private fun landCh(c: Context) = if (flag(c, "alarm", false)) alarmChannel(c) else CH

    /** Returns how many alerts are scheduled for the current flight. */
    fun plan(c: Context, trip: Trip?, plane: String, mins: Set<Int>): Int {
        val p = prefs(c)
        val on = enabled(c)
        val live = flag(c, "live", true)
        val alarm = flag(c, "alarm", false)
        val key = if (trip == null || !on) "none|$on" else
            "v2|${trip.arrMs / 15000}|${trip.dest}|${mins.sorted()}|$live|$alarm"
        if (key == p.getString("pk", null)) {
            // Android may have refused or stopped the service earlier; opening the app brings it back.
            if (trip != null && on && live && trip.arrMs > System.currentTimeMillis()) FlightService.start(c)
            return p.getInt("pn", 0)
        }
        // After a normal landing an alarm may be due this very second, so it is left to ring.
        val landed = trip == null && p.getLong("arr", 0) in 1..System.currentTimeMillis()
        if (!landed) cancelAll(c)
        var n = 0
        val e = p.edit()
        if (trip != null && on) {
            channel(c)
            val now = System.currentTimeMillis()
            val text = body(c, trip, plane)
            for (m in mins) {
                val at = trip.arrMs - m * 60_000L
                if (at > now + 3000) {
                    set(c, 1000 + m, at, title(trip.dest, m), text, landCh(c), trip.dest, trip.arrMs)
                    n++
                }
            }
            if (live && trip.arrMs > now) postLive(c, trip.dest, text, trip.arrMs)
            e.putLong("arr", trip.arrMs).putString("dest", trip.dest).putString("body", text)
                .putString("bm", mins.sorted().joinToString(","))
        } else {
            e.putLong("arr", 0)
        }
        e.putString("pk", key).putInt("pn", n).apply()
        if (trip != null && on && live && trip.arrMs > System.currentTimeMillis()) keepAwake(c, trip.arrMs)
        else FlightService.stop(c)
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
            if (at > now + 3000) set(c, 1000 + m, at, title(dest, m), text, landCh(c), dest, arr)
        }
        if (flag(c, "live", true)) {
            postLive(c, dest, text, arr)
            keepAwake(c, arr)
        }
    }

    fun test(c: Context) {
        channel(c)
        set(c, 999, System.currentTimeMillis() + 15000, "Test alert", "Flight alerts are working.", landCh(c))
    }
}

class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getIntExtra("id", 0)
        if (id == Alerts.STOP_ID) {
            FlightService.stop(c)
            NotificationManagerCompat.from(c).cancel(Alerts.LIVE_ID)
            return
        }
        Alerts.channel(c)
        // A held-back alert must not claim there is still time left.
        val arr = i.getLongExtra("arr", 0)
        val title = if (arr > 0 && System.currentTimeMillis() >= arr) "Landed: ${i.getStringExtra("d")}" else i.getStringExtra("t")
        // The landing alert itself also ends the countdown.
        if (arr > 0 && System.currentTimeMillis() >= arr - 1500) {
            FlightService.stop(c)
            NotificationManagerCompat.from(c).cancel(Alerts.LIVE_ID)
        }
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // Alarms set by the previous version still name the old channels.
        val ch = if (i.getStringExtra("ch")?.startsWith("landing_alarm") == true) Alerts.alarmChannel(c) else Alerts.CH
        val n = NotificationCompat.Builder(c, ch)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(i.getStringExtra("b"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try { NotificationManagerCompat.from(c).notify(id, n) } catch (e: SecurityException) { }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED) Alerts.restore(c)
    }
}

/** Checks the flight status every 15 minutes (the Android minimum) while the app is closed, and sets the alarms when a flight starts. */
class PollWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val st = Store(ctx)
        val k = st.key()
        if (k.isEmpty() || Halt.active(st)) return Result.success()
        return try {
            val t0 = System.currentTimeMillis()
            val j = withContext(Dispatchers.IO) { Torn.call(k, "user", "basic,travel") }
            val s = Torn.parse(j, t0)
            Alerts.plan(ctx, s.trip, s.trip?.let { Torn.plane(it) } ?: "", st.mins())
            Result.success()
        } catch (e: ApiError) {
            Halt.set(st, e.code)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(c: Context, on: Boolean) {
            val wm = WorkManager.getInstance(c)
            if (!on) { wm.cancelUniqueWork("poll"); return }
            val req = PeriodicWorkRequestBuilder<PollWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork("poll", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
