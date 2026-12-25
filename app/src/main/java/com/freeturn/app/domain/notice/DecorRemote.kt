package com.freeturn.app.domain.notice

import com.freeturn.app.data.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Серверный флаг сезонного декора (GET /decor на статус-дэмоне): владелец
 * включает/выключает декор у всех без обновления приложения. Успешный ответ
 * кэшируется в prefs; ни один хост не ответил - берём кэш (дефолт true).
 */
object DecorRemote {

    suspend fun refresh(prefs: AppPreferences): Boolean = withContext(Dispatchers.IO) {
        // Платёжные хосты в порядке приоритета, как в NoticeRepository.fetchNotice.
        for (host in com.freeturn.app.domain.share.PayHosts.servers()) {
            val url = "http://${host.client.serverAddress}:${host.client.statusPort}/decor"
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 3_000
                conn.readTimeout = 3_000
                try {
                    if (conn.responseCode !in 200..299) continue
                    val body = conn.inputStream.bufferedReader().readText()
                    val enabled = JSONObject(body).optBoolean("enabled")
                    // Хост может уйти после чтения - пишем только от живого ответа.
                    prefs.setDecorRemote(enabled)
                    return@withContext enabled
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                continue
            }
        }
        prefs.decorRemoteFlow.first()
    }
}
