package com.freeturn.app.domain.support

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.freeturn.app.MainActivity
import com.freeturn.app.R
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.domain.support.ChatTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Непрочитанные ответы поддержки: фон-опрос чата через общий транспорт (см.
 * [ChatTransport]), кружок в навигации и системное оповещение об ответе админа.
 */
class SupportUnreadTracker(
    private val context: Context,
    private val prefs: AppPreferences,
    private val transport: ChatTransport
) {

    companion object {
        private const val POLL_INTERVAL_MS = 60_000L
        private const val NOTIF_ID = 4
        private const val CHANNEL_SUPPORT = "SupportChannel"

        /** Идемпотентно: вызвать один раз за процесс (App.onCreate). */
        fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SUPPORT,
                    context.getString(R.string.notif_channel_support),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _hasUnread = MutableStateFlow(false)
    val hasUnread: StateFlow<Boolean> = _hasUnread.asStateFlow()

    /** t последнего сообщения админа, про которое уже оповестили (не спамим повторно). */
    @Volatile
    private var notifiedThrough = 0L

    /** Запустить фоновый опрос (живёт, пока жив процесс приложения). */
    fun start() {
        createChannel(context)
        scope.launch {
            while (true) {
                runCatching { poll() }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun poll() {
        val messages = transport.fetch() ?: return
        val lastAdmin = messages.filter { it.from == "admin" }.maxOfOrNull { it.t } ?: 0L
        if (lastAdmin == 0L) {
            _hasUnread.value = false
            cancelNotification()
            return
        }
        val seen = prefs.chatLastSeen()
        val unread = lastAdmin > seen
        _hasUnread.value = unread
        if (unread && lastAdmin > notifiedThrough) {
            notifiedThrough = lastAdmin
            notify(messages.last { it.from == "admin" }.text)
        }
        if (!unread) cancelNotification()
    }

    /**
     * Пользователь увидел чат (экран открыт и история загружена): всё, что было
     * до t, больше не считается непрочитанным.
     */
    suspend fun markSeen(lastAdminEpoch: Long) {
        if (lastAdminEpoch <= 0L) return
        if (lastAdminEpoch > prefs.chatLastSeen()) prefs.setChatLastSeen(lastAdminEpoch)
        _hasUnread.value = false
        notifiedThrough = lastAdminEpoch
        cancelNotification()
    }

    private fun notify(text: String) {
        val short = text.take(140)
        val intent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_SUPPORT)
            .setSmallIcon(R.drawable.chat_24px)
            .setContentTitle(context.getString(R.string.notif_support_title))
            .setContentText(short)
            .setStyle(NotificationCompat.BigTextStyle().bigText(short))
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIF_ID, notification)
        }
    }

    private fun cancelNotification() {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIF_ID)
        }
    }
}
