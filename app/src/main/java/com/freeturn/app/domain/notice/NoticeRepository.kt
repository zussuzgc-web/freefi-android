package com.freeturn.app.domain.notice

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.freeturn.app.BuildConfig
import com.freeturn.app.R
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.service.ProxyNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Активное объявление: null - не показывать. */
data class AppNotice(val text: String)

/**
 * Глобальное объявление сервера (баннер на главном экране). Текст живёт на
 * статус-дэмоне ($PREFIX/notice.json, GET /notice) и правится админом из панели
 * приложения через control.sh - без пересборки APK. Хранит два состояния:
 * скрытое пользователем (тот же текст не показываем в баннере) и объявленное
 * (на новый текст выдаём системную нотификацию в канал объявлений).
 */
class NoticeRepository(
    private val context: Context,
    private val prefs: AppPreferences
) {

    private val _notice = MutableStateFlow<AppNotice?>(null)
    val notice: StateFlow<AppNotice?> = _notice.asStateFlow()

    /** Перечитать объявление с сервера; сервер недоступен - ужимаем в null. */
    suspend fun refresh() {
        val state = withContext(Dispatchers.IO) { fetchNotice() }
        val dismissed = prefs.noticeDismissedHash()
        _notice.value = state?.takeIf { it.text.hashCode() != dismissed }
        state?.let { announceIfNew(it) }
    }

    /** Скрыть текущее объявление (+запомнить хэш - тот же текст не вернётся). */
    suspend fun dismiss() {
        val current = _notice.value ?: return
        _notice.value = null
        prefs.dismissNotice(current.text.hashCode())
    }

    private fun fetchNotice(): AppNotice? {
        val raw = BuildConfig.PAY_HOST.trim()
        if (raw.isBlank()) return null
        return try {
            val conn = URL("http://$raw/notice").openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            try {
                if (conn.responseCode !in 200..299) return null
                val body = conn.inputStream.bufferedReader().readText()
                val obj = JSONObject(body)
                if (!obj.optBoolean("enabled")) return null
                val text = obj.optString("text").trim()
                if (text.isBlank()) null else AppNotice(text)
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Новый для этой установки текст = одно системное оповещение в канал
     * объявлений. Скрытый пользователем текст принято «объявленным»: шуметь
     * по нему нечему, баннер и оповещение живут на одном хэш-контракте.
     */
    private suspend fun announceIfNew(state: AppNotice) {
        val hash = state.text.hashCode()
        if (prefs.noticeAnnouncedHash() == hash) return
        val dismissed = prefs.noticeDismissedHash()
        if (dismissed == hash) {
            // Пользователь уже скрыл этот текст раньше, чем установка видела оповещение.
            prefs.setNoticeAnnouncedHash(hash)
            return
        }
        try {
            if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
                val pi = intent?.let {
                    PendingIntent.getActivity(
                        context, 0, it,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                }
                val notification = NotificationCompat.Builder(context, ProxyNotifier.CHANNEL_NOTICE)
                    .setSmallIcon(R.drawable.logo_diamond_24px)
                    .setContentTitle(context.getString(R.string.notice_notification_title))
                    .setContentText(state.text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(state.text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build()
                NotificationManagerCompat.from(context)
                    .notify(ProxyNotifier.NOTIF_ID_NOTICE, notification)
            }
            prefs.setNoticeAnnouncedHash(hash)
        } catch (_: SecurityException) {
            // Разрешение на оповещения отнято: остаётся баннер, нотификация — не страшно.
        } catch (_: Exception) {
            // Тихо: без оповещения баннер всё равно появится при следующем входе.
        }
    }
}
