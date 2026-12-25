package com.freeturn.app.domain.notice

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Поздравление с Новым годом: ровно в 00:00 1 января по местному времени.
 *
 * Будильник ставится через [AlarmManager.setAlarmClock] - он точный, не режется
 * Doze и не требует разрешения SCHEDULE_EXACT_ALARM. От «раньше/позже/случайно»
 * защищает приёмник: поздравление уходит, только если момент попадает в окно
 * 00:00-00:59 1 января, поздравление за этот год ещё не показано, и есть
 * разрешение на уведомления. Перевод часов, перезагрузка или случайный бродкаст
 * за пределами окна ничего не покажут.
 */
object NewYearNotifier {

    const val ACTION_FIRE = "com.freeturn.app.NEW_YEAR_FIRE"

    private const val CHANNEL_ID = "newyear_greetings"
    private const val NOTIFY_ID = 1231
    private const val REQUEST_CODE_FIRE = 12311
    private const val REQUEST_CODE_VIEW = 12312

    /** Пока живо окно 1 января (00:00-00:59), пропущенный будильник ещё доставит поздравление. */
    internal val WINDOW = java.time.Duration.ofHours(1)

    /**
     * Ставит будильник на ближайшее 00:00 1 января. Вызывается при каждом старте
     * приложения и после показа поздравления: повторная установка того же будильника
     * безвредна, а после прошедшего праздника цель сама уезжает на следующий год.
     *
     * setAlarmClock на Android 12+ требует SCHEDULE_EXACT_ALARM: без выданного
     * разрешения часть устройств кидала SecurityException прямо при старте
     * приложения (краш у клиентов). Если точный будильник не разрешён - ставим
     * неточный setAndAllowWhileIdle: сработает в пределах минут около 00:00,
     * окно приёмника (час) это покрывает. Весь метод под runCatching: любая
     * ошибка будильника не должна ронять приложение.
     */
    suspend fun schedule(context: Context, prefs: AppPreferences) {
        runCatching {
            val now = ZonedDateTime.now()
            var target = LocalDate.of(now.year, 1, 1).atStartOfDay(now.zone)
            if (now.toInstant().isAfter(target.toInstant().plus(WINDOW))) {
                target = LocalDate.of(now.year + 1, 1, 1).atStartOfDay(now.zone)
            }
            // Поздравляли - новый год начинается уже в следующем январе.
            if (prefs.newYearShownYearFlow.first() >= target.year) {
                target = LocalDate.of(target.year + 1, 1, 1).atStartOfDay(now.zone)
            }

            val manager = context.getSystemService(AlarmManager::class.java) ?: return
            val fire = PendingIntent.getBroadcast(
                context,
                REQUEST_CODE_FIRE,
                Intent(context, NewYearAlarmReceiver::class.java).setAction(ACTION_FIRE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val at = target.toInstant().toEpochMilli()
            val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                manager.canScheduleExactAlarms()
            if (exactAllowed) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire)
            }
        }
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.newyear_channel),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        channel.description = context.getString(R.string.newyear_channel_desc)
        manager.createNotificationChannel(channel)
    }

    internal fun notifyNow(context: Context) {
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
        val body = context.getString(R.string.newyear_body)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_snowflake_burst)
            .setContentTitle(context.getString(R.string.newyear_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFY_ID, notification)
    }
}

/**
 * Срабатывание будильника и перезагрузка устройства. Здесь тройная защита от
 * случайного поздравления: момент - только 1 января в час ночи, флаг «уже
 * поздравили» в DataStore и разрешение на уведомления.
 */
class NewYearAlarmReceiver : BroadcastReceiver(), KoinComponent {

    private val prefs: AppPreferences by inject()

    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    Intent.ACTION_BOOT_COMPLETED -> NewYearNotifier.schedule(context, prefs)
                    NewYearNotifier.ACTION_FIRE -> fire(context, prefs)
                }
            } finally {
                result.finish()
            }
        }
    }

    private suspend fun fire(context: Context, prefs: AppPreferences) {
        val now = ZonedDateTime.now()
        val jan1 = LocalDate.of(now.year, 1, 1).atStartOfDay(now.zone)
        val atMidnight = !Instant.now().isBefore(jan1.toInstant()) &&
            now.toInstant().isBefore(jan1.plus(NewYearNotifier.WINDOW).toInstant())
        if (!atMidnight) return
        if (prefs.newYearShownYearFlow.first() == now.year) return
        NewYearNotifier.notifyNow(context)
        prefs.setNewYearShownYear(now.year)
        // Праздник состоялся: следующий будильник - на следующий год.
        NewYearNotifier.schedule(context, prefs)
    }
}
