package apexled.app.alerts

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import apexled.app.MainActivity

/** Entrega os alertas ao piloto: vibração e notificação de alta prioridade (a fita sozinha não consegue avisar a própria queda). */
class Alerter(private val context: Context) {
    private var lastMarginBuzz = 0L

    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    fun onAlerts(previous: Set<AppAlert>, now: Set<AppAlert>, haptic: Boolean, nowMs: Long) {
        val raised = now - previous
        if (haptic && raised.isNotEmpty()) {
            val strongest = raised.maxBy { it.priority }
            if (strongest != AppAlert.MARGIN_EXHAUSTED) buzz(longArrayOf(0, 600, 200, 600, 200, 600))
            else if (nowMs - lastMarginBuzz > 4_000) { lastMarginBuzz = nowMs; buzz(longArrayOf(0, 150, 100, 150)) }
        }
        val important = now.filter { it != AppAlert.MARGIN_EXHAUSTED }
        if (important.isEmpty()) cancel() else if (important.toSet() != previous.filter { it != AppAlert.MARGIN_EXHAUSTED }.toSet()) {
            notify(important.maxBy { it.priority }.message)
        }
    }

    private fun buzz(pattern: LongArray) {
        runCatching { vibrator?.takeIf { it.hasVibrator() }?.vibrate(VibrationEffect.createWaveform(pattern, -1)) }
    }

    private fun notify(text: String) {
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return
        val sys = context.getSystemService(NotificationManager::class.java)
        if (sys.getNotificationChannel(CHANNEL) == null) {
            sys.createNotificationChannel(NotificationChannel(CHANNEL, "Alertas de segurança", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Apex LED: atenção")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        @SuppressLint("MissingPermission")
        val ok = runCatching { nm.notify(ALERT_ID, n) }.isSuccess   // permissão já checada acima; protege contra revogação em corrida
        if (!ok) return
    }

    private fun cancel() { runCatching { NotificationManagerCompat.from(context).cancel(ALERT_ID) } }

    private companion object {
        const val CHANNEL = "alertas"
        const val ALERT_ID = 43
    }
}
