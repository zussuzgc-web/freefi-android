package com.freeturn.app.domain.share

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.freeturn.app.MainActivity
import com.freeturn.app.R
import com.freeturn.app.data.AppPreferences
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Разовые напоминания об окончании подписки: за 3 дня и за 1 день.
 * Чисто локальные событие-driven проверки: не опрос - срабатывают на каждое
 * обновление срока (sync ее каждые 60 секунд при активном VPN и на экранах).
 * Флаги «уже напомнили» в DataStore; сбрасываются автоматически, когда до конца
 * снова больше N дней (пользователь продлил).
 */
object SubscriptionReminders {

    private const val CHANNEL_ID = "subscription_reminders"
    private var channelsReady = false

    /** Вызывать после каждого обновления срока подписки. */
    suspend fun check(context: Context, prefs: AppPreferences, expiresEpoch: Long?) {
        if (expiresEpoch == null || expiresEpoch <= 0L) return
        val daysLeft = ((expiresEpoch - Instant.now().epochSecond + 86399L) / 86400L).coerceAtLeast(0L)

        // Продлили - сбрасываем флаги: в следующий раз напоминание может сработать снова.
        withContext(Dispatchers.IO) {
            val snap3 = prefs.remind3ShownFlow.first()
            val snap1 = prefs.remind1ShownFlow.first()
            if ((daysLeft > 3L && snap3) || (daysLeft > 1L && snap1)) {
                if (snap3 && daysLeft > 3L) prefs.setRemind3Shown(false)
                if (snap1 && daysLeft > 1L) prefs.setRemind1Shown(false)
            }
        }

        val snapshot3 = prefs.remind3ShownFlow.first()
        val snapshot1 = prefs.remind1ShownFlow.first()

        when {
            // За 3 дня: самое раннее напоминание (разово); слово согласуем с числом.
            daysLeft <= 3L && !snapshot3 -> {
                notify(context, context.getString(R.string.remind3_title),
                    context.getString(R.string.remind3_body, "$daysLeft ${daysWord(daysLeft)}"))
                prefs.setRemind3Shown(true)
            }
            // За 1 день (и меньше): финальное напоминание (разово) - фиксированный текст.
            daysLeft <= 1L && !snapshot1 -> {
                notify(context, context.getString(R.string.remind1_title),
                    context.getString(R.string.remind1_body))
                prefs.setRemind1Shown(true)
            }
        }
    }

    private fun daysWord(n: Long): String = when {
        n % 10L == 1L && n % 100L != 11L -> "день"
        n % 10L in 2L..4L && n % 100L !in 12L..14L -> "дня"
        else -> "дней"
    }

    private fun ensureChannel(context: Context) {
        if (channelsReady) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.remind_channel),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        channel.description = context.getString(R.string.remind_channel_desc)
        manager.createNotificationChannel(channel)
        channelsReady = true
    }

    private fun notify(context: Context, title: String, body: String) {
        ensureChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return
        } else {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.vpn_key_24px)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(4217, notification)
    }
}
