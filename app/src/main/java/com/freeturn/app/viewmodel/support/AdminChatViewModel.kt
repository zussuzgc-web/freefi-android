package com.freeturn.app.viewmodel.support

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.data.config.SshConfig
import com.freeturn.app.data.server.Server
import com.freeturn.app.data.server.ServersSnapshot
import com.freeturn.app.domain.share.ShareRepository
import com.freeturn.app.domain.share.StatusdClient
import com.freeturn.app.domain.share.SupportAttachment
import com.freeturn.app.domain.share.SupportMessage
import com.freeturn.app.domain.support.AdminUnreadTracker
import com.freeturn.app.domain.support.SupportAttachmentStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64

/**
 * Консоль чата поддержки (сторона админа): сводки чатов собираются со ВСЕХ
 * серверов с SSH параллельно, прямой SSH-путь с jump-фолбэком через другие
 * серверы (как в панели). Открытый чат опрашивается, пока он на экране.
 */
class AdminChatViewModel(
    application: Application,
    private val prefs: AppPreferences,
    private val shareRepo: ShareRepository,
    private val unreadTracker: AdminUnreadTracker,
    private val statusdClient: StatusdClient,
    private val attachmentStore: SupportAttachmentStore
) : AndroidViewModel(application) {

    companion object {
        /** Интервал опроса открытого чата, мс. */
        const val CHAT_POLL_INTERVAL_MS = 15_000L
        /** Лимит подписи к вложению, символов (как у сообщений на сервере). */
        const val MAX_CAPTION_LEN = 2000
        private const val REFRESH_DIRECT_TIMEOUT_MS = 15_000
        private const val REFRESH_JUMP_TIMEOUT_MS = 30_000
    }

    /** Строка списка чатов: сводка + сервер, где она снята. */
    data class ChatEntry(
        val serverId: String,
        val serverName: String,
        val installId: String,
        val cid: String,
        /** Последнее сообщение, если уже читали этот чат (превью). */
        val preview: String = "",
        val count: Int,
        /** Epoch-секунды последнего сообщения. */
        val updated: Long
    )

    /** Открытый чат: идентификаторы + живая переписка. */
    data class Conversation(
        val serverId: String,
        val serverName: String,
        val installId: String,
        val cid: String,
        val messages: List<SupportMessage> = emptyList(),
        val loading: Boolean = false,
        val sending: Boolean = false,
        val sendingAttachmentName: String? = null
    )

    data class State(
        val chats: List<ChatEntry> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
        /** null = показан список, не-null = открыт разговор. */
        val conversation: Conversation? = null
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Сериализация агрегации: параллельные обновления не перетирают сводки. */
    private val refreshMutex = Mutex()

    /** serverId -> id сервера, через который последний раз удачно прошёл jump-фолбэк. */
    private val lastGoodJumpByServer = HashMap<String, String>()

    /** Превью прочитанных чатов в памяти: (serverId/installId) -> последний текст. */
    private val previews = HashMap<String, String>()

    /** Серверы с настроенным SSH - по ним и агрегируем. */
    private fun serversWithSsh(snapshot: ServersSnapshot): List<Server> =
        snapshot.list.filter { it.ssh.ip.isNotBlank() }

    /** Кандидаты jump через другие серверы: последний удачный первым. */
    private fun jumpCandidates(server: Server, snapshot: ServersSnapshot): List<Server> {
        val others = serversWithSsh(snapshot).filter { it.id != server.id }
        val rememberedId = lastGoodJumpByServer[server.id]
        val remembered = rememberedId?.let { id -> others.firstOrNull { it.id == id } }
        return if (remembered != null) listOf(remembered) + (others - remembered) else others
    }

    /**
     * SSH-операция с фолбэком: прямой путь (короткий таймаут), затем jump через
     * другие серверы (длинный). Удачный jump запоминается до следующего сбоя.
     */
    private suspend fun <T> withFallback(
        server: Server,
        snapshot: ServersSnapshot,
        op: suspend (via: SshConfig?, timeoutMs: Int) -> Result<T>
    ): Result<T> {
        val direct = op(null, REFRESH_DIRECT_TIMEOUT_MS)
        if (direct.isSuccess) return direct
        var lastError: Throwable? = direct.exceptionOrNull()
        for (jump in jumpCandidates(server, snapshot)) {
            val jumped = op(jump.ssh, REFRESH_JUMP_TIMEOUT_MS)
            if (jumped.isSuccess) {
                lastGoodJumpByServer[server.id] = jump.id
                return jumped
            }
            if (jump.id == lastGoodJumpByServer[server.id]) {
                lastGoodJumpByServer.remove(server.id)
            }
            lastError = jumped.exceptionOrNull() ?: lastError
        }
        return Result.failure(lastError ?: IllegalStateException("сервер недоступен"))
    }

    init {
        refreshList()
    }

    /** Собрать сводки чатов со всех серверов с SSH параллельно. */
    fun refreshList() {
        viewModelScope.launch {
            refreshMutex.lock()
            try {
                val snapshot = prefs.serversSnapshot.first()
                val servers = serversWithSsh(snapshot)
                if (servers.isEmpty()) {
                    _state.update { it.copy(chats = emptyList(), loading = false, error = null) }
                    return@launch
                }
                _state.update { it.copy(loading = true) }
                val results = coroutineScope {
                    servers.map { server ->
                        async {
                            val summaries = withFallback(server, snapshot) { via, timeout ->
                                shareRepo.supportList(server.ssh, via = via, execTimeoutMs = timeout)
                            }.getOrNull() ?: emptyList()
                            server to summaries
                        }
                    }.awaitAll()
                }
                val entries = mutableListOf<ChatEntry>()
                for ((server, summaries) in results) {
                    // Свежие чаты сверху в пределах одного сервера.
                    for (s in summaries.sortedByDescending { it.updated }) {
                        if (s.installId.isBlank()) continue
                        entries += ChatEntry(
                            serverId = server.id,
                            serverName = server.name,
                            installId = s.installId,
                            cid = s.cid,
                            preview = s.lastText.ifBlank {
                                previews[server.id + "/" + s.installId].orEmpty()
                            },
                            count = s.n,
                            updated = s.updated
                        )
                    }
                }
                _state.update {
                    it.copy(chats = entries, loading = false, error = null)
                }
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message) }
            } finally {
                refreshMutex.unlock()
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun downloadAttachment(att: SupportAttachment, onResult: (File?) -> Unit) {
        val conv = _state.value.conversation ?: return onResult(null)
        if (att.id.isBlank()) {
            _state.update { it.copy(error = "Не удалось скачать вложение: файл недоступен.") }
            return onResult(null)
        }
        viewModelScope.launch {
            try {
                val snapshot = prefs.serversSnapshot.first()
                val server = snapshot.list.firstOrNull { it.id == conv.serverId }
                if (server == null) {
                    _state.update { it.copy(error = "Не удалось скачать вложение: сервер недоступен.") }
                    return@launch onResult(null)
                }
                val data = withContext(Dispatchers.IO) {
                    statusdClient.supportFile(server, conv.installId, att.id)
                }
                if (data == null) {
                    _state.update { it.copy(error = "Не удалось скачать вложение: файл недоступен.") }
                    return@launch onResult(null)
                }
                val file = withContext(Dispatchers.IO) {
                    attachmentStore.saveDownloaded(att.name.ifBlank { "attachment" }, data.second)
                }
                onResult(file)
            } catch (_: Exception) {
                _state.update { it.copy(error = "Не удалось скачать вложение: файл недоступен.") }
                onResult(null)
            }
        }
    }

    /** Открыть чат: история читается сразу, затем чат опрашивается, пока открыт. */
    fun openChat(entry: ChatEntry) {
        if (_state.value.conversation?.let {
                it.serverId == entry.serverId && it.installId == entry.installId
            } == true
        ) return
        _state.update {
            it.copy(
                conversation = Conversation(
                    serverId = entry.serverId,
                    serverName = entry.serverName,
                    installId = entry.installId,
                    cid = entry.cid,
                    loading = true
                )
            )
        }
        viewModelScope.launch {
            loadMessages()
            startChatPolling()
        }
    }

    /** Вернуться из разговора к списку (опрос разговора гасится). */
    fun closeConversation() {
        stopChatPolling()
        _state.update { it.copy(conversation = null) }
    }

    /** Перечитать историю открытого чата. */
    suspend fun loadMessages() {
        val conv = _state.value.conversation ?: return
        val snapshot = prefs.serversSnapshot.first()
        val server = snapshot.list.firstOrNull { it.id == conv.serverId } ?: return
        val messages = withFallback(server, snapshot) { via, timeout ->
            shareRepo.supportRead(server.ssh, conv.installId, via = via, execTimeoutMs = timeout)
        }.getOrNull()
        if (messages == null) {
            // Сбой чтения: снимаем спиннер и объясняем, а не крутимся вечно.
            _state.update {
                val cur = it.conversation ?: return@update it
                if (cur.serverId != conv.serverId || cur.installId != conv.installId) {
                    return@update it
                }
                it.copy(
                    conversation = cur.copy(loading = false),
                    error = "Не удалось загрузить чат с сервера (SSH). Нажмите «Обновить»."
                )
            }
            return
        }
        // Сортируем по времени на случай перемешанного ответа сервера.
        val sorted = messages.sortedBy { it.t }
        previews[conv.serverId + "/" + conv.installId] =
            sorted.lastOrNull { it.from == "user" || it.text.isNotBlank() }?.text.orEmpty()
        // Админ увидел чат: кружок непрочитанных для этого чата гасим.
        sorted.lastOrNull()?.let { unreadTracker.markSeen(conv.serverId, conv.installId, it.t) }
        _state.update {
            val cur = it.conversation ?: return@update it
            if (cur.serverId != conv.serverId || cur.installId != conv.installId) {
                // Открыли другой чат, пока читали этот - не перетираем.
                return@update it
            }
            it.copy(conversation = cur.copy(messages = sorted, loading = false))
        }
    }

    /**
     * Вложение админа в открытый чат. Файл - временная копия из
     * [SupportAttachmentStore]; после попытки отправки удаляем её всегда
     * (как на стороне пользователя). Успех -> перезагрузка истории.
     */
    fun sendAttachment(
        file: File,
        name: String,
        mime: String,
        caption: String,
        onDone: (Boolean) -> Unit = {}
    ) {
        val conv = _state.value.conversation
        if (conv == null) {
            attachmentStore.delete(file)
            return onDone(false)
        }
        if (conv.sending) {
            attachmentStore.delete(file)
            return onDone(false)
        }
        _state.update {
            val cur = it.conversation ?: return@update it
            it.copy(conversation = cur.copy(sending = true, sendingAttachmentName = name))
        }
        viewModelScope.launch {
            var ok = false
            try {
                val snapshot = prefs.serversSnapshot.first()
                val server = snapshot.list.firstOrNull { it.id == conv.serverId }
                val b64 = withContext(Dispatchers.IO) {
                    Base64.getEncoder().encodeToString(file.readBytes())
                }
                ok = server != null && withFallback(server, snapshot) { via, timeout ->
                    shareRepo.supportReplyAttachment(
                        server.ssh, conv.installId, b64, name, mime,
                        caption.take(MAX_CAPTION_LEN),
                        via = via,
                        execTimeoutMs = timeout
                    )
                }.isSuccess
            } catch (_: Exception) {
                ok = false
            } finally {
                attachmentStore.delete(file)
            }
            _state.update {
                val cur = it.conversation ?: return@update it
                it.copy(conversation = cur.copy(sending = false, sendingAttachmentName = null))
            }
            if (ok) {
                loadMessages()
            } else {
                _state.update {
                    it.copy(error = "Вложение не отправлено: сервер недоступен (SSH).")
                }
            }
            onDone(ok)
        }
    }

    /** Ответ админа в открытый чат; успех -> мгновенная перезагрузка истории. */
    fun reply(text: String, onDone: (Boolean) -> Unit = {}) {
        val t = text.trim()
        if (t.isEmpty()) return onDone(false)
        val conv = _state.value.conversation ?: return onDone(false)
        if (conv.sending) return onDone(false)
        _state.update {
            val cur = it.conversation ?: return@update it
            it.copy(conversation = cur.copy(sending = true))
        }
        viewModelScope.launch {
            try {
                val snapshot = prefs.serversSnapshot.first()
                val server = snapshot.list.firstOrNull { it.id == conv.serverId }
                if (server == null) {
                    _state.update {
                        val cur = it.conversation ?: return@update it
                        it.copy(conversation = cur.copy(sending = false))
                    }
                    onDone(false)
                    return@launch
                }
                val ok = withFallback(server, snapshot) { via, timeout ->
                    shareRepo.supportReply(server.ssh, conv.installId, t, via = via, execTimeoutMs = timeout)
                }.isSuccess
                if (ok) {
                    _state.update {
                        val cur = it.conversation ?: return@update it
                        it.copy(conversation = cur.copy(sending = false))
                    }
                    loadMessages()
                } else {
                    _state.update {
                        val cur = it.conversation ?: return@update it
                        it.copy(
                            conversation = cur.copy(sending = false),
                            error = "Ответ не отправлен: сервер недоступен (SSH)."
                        )
                    }
                }
                onDone(ok)
            } catch (_: Exception) {
                _state.update { it.copy(conversation = _state.value.conversation?.copy(sending = false)) }
                onDone(false)
            }
        }
    }

    /**
     * Удалить историю открытого чата. Переписка может лежать на любом из
     * хостов чата (основной или запасной, куда уходил пользователь), поэтому
     * чистим на всех серверах с SSH; успех - если удалилось там, где нашли чат.
     */
    fun deleteChat(onDone: (Boolean) -> Unit = {}) {
        val conv = _state.value.conversation ?: return onDone(false)
        viewModelScope.launch {
            try {
                val snapshot = prefs.serversSnapshot.first()
                val servers = snapshot.list.filter { it.ssh.ip.isNotBlank() }
                if (servers.isEmpty()) {
                    onDone(false)
                    return@launch
                }
                val results = coroutineScope {
                    servers.map { server ->
                        async {
                            server.id to withFallback(server, snapshot) { via, timeout ->
                                shareRepo.supportDelete(server.ssh, conv.installId, via = via, execTimeoutMs = timeout)
                            }.isSuccess
                        }
                    }.awaitAll().toMap()
                }
                val ok = results[conv.serverId] == true
                if (ok) {
                    stopChatPolling()
                    previews.remove(conv.serverId + "/" + conv.installId)
                    _state.update {
                        it.copy(
                            conversation = null,
                            // Чат мог быть и на других серверах - убираем все его следы.
                            chats = it.chats.filterNot { c -> c.installId == conv.installId }
                        )
                    }
                } else {
                    _state.update {
                        it.copy(error = "Удалить не удалось: сервер недоступен (SSH).")
                    }
                }
                onDone(ok)
            } catch (_: Exception) {
                _state.update { it.copy(error = "Удалить не удалось: сервер недоступен (SSH).") }
                onDone(false)
            }
        }
    }

    /** Периодический опрос открытого чата. */
    private var chatPollingJob: Job? = null

    private fun startChatPolling() {
        if (chatPollingJob?.isActive == true) return
        chatPollingJob = viewModelScope.launch {
            while (true) {
                delay(CHAT_POLL_INTERVAL_MS)
                loadMessages()
            }
        }
    }

    private fun stopChatPolling() {
        chatPollingJob?.cancel()
        chatPollingJob = null
    }

    override fun onCleared() {
        stopChatPolling()
        super.onCleared()
    }
}
