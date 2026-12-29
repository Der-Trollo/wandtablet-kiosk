package de.trollo.kiosk

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Process
import kotlin.system.exitProcess

/**
 * Watchdog: Stürzt die App ab, wird sie nach wenigen Sekunden automatisch neu gestartet.
 * Schutz gegen Endlosschleifen: Stürzt sie innerhalb von 60 Sekunden erneut ab,
 * wartet sie eine Minute bis zum nächsten Start.
 */
object Watchdog {

    private const val PREFS = "watchdog"
    private const val LETZTER_ABSTURZ = "letzter_absturz"

    fun einrichten(context: Context) {
        if (Thread.getDefaultUncaughtExceptionHandler() is NeustartHandler) return
        Thread.setDefaultUncaughtExceptionHandler(NeustartHandler(context.applicationContext))
    }

    private class NeustartHandler(private val app: Context) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, fehler: Throwable) {
            try {
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val jetzt = System.currentTimeMillis()
                val vorher = prefs.getLong(LETZTER_ABSTURZ, 0L)
                prefs.edit().putLong(LETZTER_ABSTURZ, jetzt).commit()

                // Normal nach 3 Sekunden neu starten, bei schnellen Wiederholungen nach 60 Sekunden
                val wartezeit = if (jetzt - vorher < 60_000L) 60_000L else 3_000L

                val start = Intent(app, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                )
                val pi = PendingIntent.getActivity(
                    app, 0, start,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
                val alarm = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                alarm.set(AlarmManager.RTC, jetzt + wartezeit, pi)
            } catch (_: Throwable) {
                // Im Absturz nichts weiter tun
            }
            Process.killProcess(Process.myPid())
            exitProcess(10)
        }
    }
}
