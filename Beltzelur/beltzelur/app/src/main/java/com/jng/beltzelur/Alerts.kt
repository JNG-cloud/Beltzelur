package com.jng.beltzelur

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

val ES: Locale = Locale.forLanguageTag("es-ES")

fun shortDate(iso: String): String {
    val d = LocalDate.parse(iso)
    return d.dayOfWeek.getDisplayName(TextStyle.SHORT, ES).trimEnd('.') + " " + d.dayOfMonth + " " +
            d.month.getDisplayName(TextStyle.SHORT, ES).trimEnd('.')
}

fun cm(v: Double): String = if (v < 1) "<1 cm" else "${v.roundToInt()} cm"

class SnowWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result = try {
        Alerts.check(applicationContext)
        Result.success()
    } catch (e: Exception) {
        Result.retry()
    }
}

object Alerts {
    private const val CHANNEL = "nieve"

    fun schedule(c: Context) {
        val wm = WorkManager.getInstance(c)
        if (!Store.alertsOn(c)) {
            wm.cancelUniqueWork("avisos-nieve")
            return
        }
        val req = PeriodicWorkRequestBuilder<SnowWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork("avisos-nieve", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** Revisa todas las zonas y avisa de días nuevos con nieve. Devuelve cuántos avisos ha lanzado. */
    fun check(c: Context): Int {
        val threshold = Store.threshold(c)
        val window = Store.days(c)
        val model = Store.model(c)
        val today = LocalDate.now()
        val notified = Store.notified(c)
        // Olvida avisos de días ya pasados
        notified.removeAll { key -> runCatching { LocalDate.parse(key.substringAfter("|")).isBefore(today) }.getOrDefault(true) }

        var sent = 0
        var failures = 0
        val spots = Store.spots(c)
        for (spot in spots) {
            val days = try { SnowApi.fetch(spot, model) } catch (e: Exception) { failures++; continue }
            val limit = today.plusDays(window.toLong() - 1)
            val inWindow = days.filter { !LocalDate.parse(it.date).isAfter(limit) }
            val snowy = inWindow.filter { (it.snowCm ?: 0.0) >= threshold }
            val fresh = snowy.filter { !notified.contains("${spot.id}|${it.date}") }
            if (fresh.isEmpty()) continue
            val total = inWindow.sumOf { it.snowCm ?: 0.0 }
            val top = fresh.maxBy { it.snowCm ?: 0.0 }
            val lines = fresh.joinToString(" · ") { "${shortDate(it.date)}: ${cm(it.snowCm ?: 0.0)}" }
            notify(c, spot.id.hashCode(),
                "Nieve en ${spot.name}: ${cm(top.snowCm ?: 0.0)} el ${shortDate(top.date)}",
                "$lines\nTotal $window días: ${cm(total)} (${SnowApi.label(model)})")
            fresh.forEach { notified.add("${spot.id}|${it.date}") }
            sent++
        }
        Store.setNotified(c, notified)
        if (failures == spots.size && spots.isNotEmpty()) throw Exception("Sin conexión con Open-Meteo")
        return sent
    }

    fun canNotify(c: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
                c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun notify(c: Context, id: Int, title: String, text: String) {
        if (!canNotify(c)) return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Avisos de nieve", NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_snow)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(id, n)
    }
}
