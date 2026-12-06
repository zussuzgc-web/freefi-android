package com.freeturn.app.domain.support

import android.content.Context
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.domain.share.ShareRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Непрочитанные обращения пользователей для админа: опрос сводок чатов
 * (support-list со всех серверов с SSH), пока приложение на экране и админ
 * хоть раз входил в панель. Кружок — на пункте «Чат поддержки» и на
 * шестерёнке. Оповещений админу нет (они не нужны).
 */
class AdminUnreadTracker(
    private val context: Context,
    private val prefs: AppPreferences,
    private val shareRepo: ShareRepository
) {

    companion object {
        private const val POLL_INTERVAL_MS = 60_000L
        private const val REFRESH_TIMEOUT_MS = 15_000
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _hasUnread = MutableStateFlow(false)
    val hasUnread: StateFlow<Boolean> = _hasUnread.asStateFlow()

    fun start() {
        scope.launch {
            while (true) {
                runCatching { poll() }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun poll() {
        // Опрос только на экране: SSH-прогоны в фоне не нужны.
        if (!AppForeground.visible.value) return
        val adminPrefs = context.getSharedPreferences("admin_prefs", Context.MODE_PRIVATE)
        val adminMode = adminPrefs.getBoolean("chat_visible", false) ||
            adminPrefs.getBoolean("logged_in", false)
        if (!adminMode) {
            _hasUnread.value = false
            return
        }
        val snapshot = prefs.serversSnapshot.first()
        val servers = snapshot.list.filter { it.ssh.ip.isNotBlank() }
        if (servers.isEmpty()) {
            _hasUnread.value = false
            return
        }
        val summaries = coroutineScope {
            servers.map { server ->
                async {
                    runCatching {
                        shareRepo.supportList(server.ssh, execTimeoutMs = REFRESH_TIMEOUT_MS)
                    }.getOrNull()?.getOrDefault(emptyList())
                        ?.map { (server.id to it) }
                        ?: emptyList()
                }
            }.awaitAll().flatten()
        }
        val seen = prefs.adminChatSeen()
        val unread = summaries.any { (serverId, s) ->
            s.lastFrom == "user" && (seen[adminKey(serverId, s.installId)] ?: 0L) < s.updated
        }
        _hasUnread.value = unread
    }

    /**
     * Админ открыл чат (история загружена): всё, что было до [lastEpoch],
     * прочитано. Ключ "<serverId>/<installId>".
     */
    suspend fun markSeen(serverId: String, installId: String, lastEpoch: Long) {
        if (lastEpoch <= 0L) return
        val key = adminKey(serverId, installId)
        val seen = prefs.adminChatSeen()
        if ((seen[key] ?: 0L) >= lastEpoch) return
        prefs.setAdminChatSeen(seen + (key to lastEpoch))
        _hasUnread.value = false
        // Пересчёт сразу, а не через минуту: в других чатах могло остаться непрочитанное.
        scope.launch { runCatching { poll() } }
    }

    private fun adminKey(serverId: String, installId: String) = "$serverId/$installId"
}
