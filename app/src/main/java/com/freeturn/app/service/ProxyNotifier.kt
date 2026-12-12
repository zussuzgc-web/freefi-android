package com.freeturn.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.freeturn.app.R
import com.freeturn.app.domain.proxy.ProxyPhase
import com.freeturn.app.domain.proxy.ProxyStatus
import com.freeturn.app.ui.screens.vkauth.VkLoginActivity
import java.util.Locale

/**
 * Нотификации сервиса: постоянный статус подключения и отдельный алерт ручной
 * капчи. Рисуется целиком из [ProxyStatus] - своего состояния не держит.
 */
class ProxyNotifier(private val service: Service) {

    companion object {
        const val NOTIF_ID_FG = 1
        private const val NOTIF_ID_CAPTCHA = 2
        const val NOTIF_ID_NOTICE = 3
        private const val NOTIF_ID_VK_AUTH = 4
        private const val CHANNEL_PROXY = "ProxyChannel"
        private const val CHANNEL_CAPTCHA = "CaptchaChannel"
        const val CHANNEL_NOTICE = "NoticeChannel"
        private const val CHANNEL_VK_AUTH = "VkAuthChannel"

        /**
         * Каналы заводятся один раз за процесс, из [android.app.Application]. В onCreate
         * сервиса эти две транзакции к NotificationManager ложились на главный поток
         * ровно в момент нажатия - вместе с ними в кадр не влезала анимация кнопки.
         */
        fun createChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PROXY,
                    context.getString(R.string.notif_channel_proxy),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_CAPTCHA,
                    context.getString(R.string.notif_channel_captcha),
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
            // Объявления сервера: обычная важность (без звука-рывка, заметно в шторке).
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_NOTICE,
                    context.getString(R.string.notif_channel_notice),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
            // Протухшая авторизация ВК: разовый алерт как у капчи.
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_VK_AUTH,
                    context.getString(R.string.notif_channel_vk_auth),
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }

        /** Уведомление снимает и тот, кто не в сервисе: после входа токен уже сохранён. */
        fun dismissVkAuth(context: Context) {
            NotificationManagerCompat.from(context).cancel(NOTIF_ID_VK_AUTH)
        }
    }

    private var shown: ProxyStatus? = null
    private var captchaShown = false
    private var vkAuthShown = false

    /**
     * Сессия свернута: перерисовки больше не рисуют строку. Снять нотификацию через
     * [close] должен shutdown сервиса, и тогда даже гонка «коллектор статуса успел
     * начать перерисовку до снятия» не воскресит её: либо close отработал первым и
     * update выходит сразу, либо update закончился - и close снимает только что
     * показанную строку. Без этого на Dispatchers.IO нотификация иногда оставалась
     * висеть после выключения VPN.
     */
    private var closed = false

    private val openApp: PendingIntent? by lazy {
        service.packageManager.getLaunchIntentForPackage(service.packageName)?.let {
            PendingIntent.getActivity(service, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
    }

    private val stopAction: PendingIntent by lazy {
        PendingIntent.getBroadcast(
            service,
            0,
            Intent(service, ProxyReceiver::class.java).setAction(ProxyActions.STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private val dismissVkAuthAction: PendingIntent by lazy {
        PendingIntent.getBroadcast(
            service,
            0,
            Intent(service, ProxyReceiver::class.java).setAction(ProxyActions.DISMISS_VK_AUTH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private val openVkLogin: PendingIntent by lazy {
        val intent = Intent(service, VkLoginActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        PendingIntent.getActivity(service, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    /** Первая нотификация для `startForeground` - до неё сессии ещё нет. */
    fun build(): Notification = build(ProxyStatus(phase = ProxyPhase.Connecting), tunnelMode = false)

    @Synchronized
    fun update(status: ProxyStatus, tunnelMode: Boolean) {
        if (closed) return
        if (status.captchaUrl.isNotEmpty()) showCaptcha() else cancelCaptcha()
        // Метрики тикают каждые 2 с: перерисовываем, только если что-то видимое изменилось.
        if (status.visible() == shown?.visible()) return
        shown = status
        notify(NOTIF_ID_FG, build(status, tunnelMode))
    }

    /** Сессия свернута: снимаем обе нотификации и глушим обновления. */
    @Synchronized
    fun close() {
        closed = true
        shown = null
        cancelCaptcha()
        cancelVkAuth()
        NotificationManagerCompat.from(service).cancel(NOTIF_ID_FG)
    }

    /** Новая сессия: нотификация снова живёт. */
    @Synchronized
    fun reopen() {
        closed = false
        shown = null
        // Алерты прошлой сессии не переживают рестарт: prefs-флаг мог быть уже снят
        // (вход в ВК), а экземплярный дедуп остался бы - новый алерт ВК не показался бы.
        vkAuthShown = false
    }

    private fun build(status: ProxyStatus, tunnelMode: Boolean): Notification {
        val connected = status.phase == ProxyPhase.Connected
        val title = when {
            connected && tunnelMode -> service.getString(R.string.tunnel_active)
            connected -> service.getString(R.string.proxy_active)
            status.phase == ProxyPhase.Error -> service.getString(R.string.notif_proxy_connect_error)
            else -> service.getString(R.string.notif_proxy_connecting)
        }
        // Сразу после коннекта метрик ещё нет (поллер тикает раз в 2 с) - строка была бы пустой.
        val details = listOfNotNull(streamsText(status), speedText(status))
            .takeIf { connected && it.isNotEmpty() }
            ?.joinToString(" • ")
            ?: status.friendlyError
            ?: service.getString(R.string.notif_proxy_title)
        return NotificationCompat.Builder(service, CHANNEL_PROXY)
            .setContentTitle(title)
            .setContentText(details)
            .setSmallIcon(R.drawable.ic_qs_tile_logo)
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(0, service.getString(R.string.notif_proxy_stop_action), stopAction)
            .build()
    }

    private fun streamsText(status: ProxyStatus): String? =
        if (status.total > 0) String.format(
            Locale.US,
            service.getString(R.string.notif_proxy_threads_format),
            status.active,
            status.total
        ) else null

    private fun speedText(status: ProxyStatus): String? =
        if (status.rxRate == 0L && status.txRate == 0L) null
        else "↓ ${rate(status.rxRate)} ↑ ${rate(status.txRate)}"

    private fun rate(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B/s"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB/s"
        else -> String.format(Locale.US, "%.1f MB/s", bytes / (1024f * 1024f))
    }

    /** Дедуп: пока предыдущий алерт не закрыт - повторно не шумим. */
    private fun showCaptcha() {
        if (captchaShown) return
        captchaShown = true
        notify(
            NOTIF_ID_CAPTCHA,
            NotificationCompat.Builder(service, CHANNEL_CAPTCHA)
                .setContentTitle(service.getString(R.string.notif_captcha_title))
                .setContentText(service.getString(R.string.notif_captcha_text))
                .setSmallIcon(R.drawable.ic_notification_captcha)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setContentIntent(openApp)
                .build()
        )
    }

    fun cancelCaptcha() {
        if (!captchaShown) return
        captchaShown = false
        NotificationManagerCompat.from(service).cancel(NOTIF_ID_CAPTCHA)
    }

    /** Дедуп тот же, что у капчи: повторный тик по уже висящему алерту молчит. */
    @Synchronized
    fun showVkAuth() {
        if (vkAuthShown) return
        vkAuthShown = true
        val text = service.getString(R.string.notif_vk_auth_text)
        notify(
            NOTIF_ID_VK_AUTH,
            NotificationCompat.Builder(service, CHANNEL_VK_AUTH)
                .setContentTitle(service.getString(R.string.notif_vk_auth_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(R.drawable.ic_qs_tile_logo)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setDeleteIntent(dismissVkAuthAction)
                .setContentIntent(openVkLogin)
                .build()
        )
    }

    @Synchronized
    fun cancelVkAuth() {
        if (!vkAuthShown) return
        vkAuthShown = false
        NotificationManagerCompat.from(service).cancel(NOTIF_ID_VK_AUTH)
    }

    // POST_NOTIFICATIONS могли отозвать: диалог капчи UI покажет и без алерта.
    private fun notify(id: Int, notification: Notification) {
        try {
            NotificationManagerCompat.from(service).notify(id, notification)
        } catch (_: SecurityException) {
        }
    }
}

/** Что видно в нотификации: скорость округляем, чтобы не дёргать её каждый тик. */
private fun ProxyStatus.visible() =
    listOf(phase, active, total, rxRate / 1024, txRate / 1024)
