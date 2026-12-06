package com.freeturn.app.viewmodel.support

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.domain.share.SupportMessage
import com.freeturn.app.domain.share.SupportSendResult
import com.freeturn.app.domain.support.ChatHost
import com.freeturn.app.domain.support.ChatTransport
import com.freeturn.app.domain.support.SupportAttachmentStore
import com.freeturn.app.domain.support.SupportUnreadTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Чат поддержки (сторона пользователя): отправка сообщений и вложений и опрос
 * ответов, пока экран открыт. Адрес чата общий (см. [ChatHost]), не зависит от
 * выбранного сервера; если основной недоступен, транспорт сам уходит на
 * запасной - чат должен работать и когда сервер пользователя недоступен.
 */
class SupportChatViewModel(
    private val prefs: AppPreferences,
    private val transport: ChatTransport,
    private val unreadTracker: SupportUnreadTracker,
    private val attachmentStore: SupportAttachmentStore
) : ViewModel() {

    companion object {
        /** Интервал опроса чата, мс. */
        const val POLL_INTERVAL_MS = 5_000L
        /** Лимит длины сообщения/подписи (совпадает с сервером). */
        const val MAX_TEXT_LEN = 2000
    }

    data class State(
        val messages: List<SupportMessage> = emptyList(),
        val sending: Boolean = false,
        val sendingAttachmentName: String? = null,
        /** null / "unreachable" / "rate_limited" / "too_long" / "too_large" /
         * "bad_type" / "quota_exceeded" / "bad_input". */
        val error: String? = null,
        val pollActive: Boolean = false
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Перечитать чат. null - ни один адрес не ответил: прежний список не трогаем. */
    suspend fun refresh() {
        val messages = transport.fetch() ?: return
        _state.update { it.copy(messages = messages) }
        // Экран открыт - пользователь всё видит: кружок гасим.
        messages.filter { it.from == "admin" }.maxOfOrNull { it.t }?.let {
            unreadTracker.markSeen(it)
        }
    }

    /** [onSent] вызывается с true только при успешной отправке (ввод очищает экран). */
    fun send(text: String, onSent: (Boolean) -> Unit = {}) {
        val t = text.trim()
        if (t.isEmpty() || t.length > MAX_TEXT_LEN) return
        if (_state.value.sending) return
        _state.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                val cid = ChatHost.userCid(prefs)
                handle(transport.send(t, cid), onSent)
            } catch (_: Exception) {
                fail("unreachable", onSent)
            }
        }
    }

    fun sendAttachment(
        file: File,
        name: String,
        mime: String,
        caption: String,
        onSent: (Boolean) -> Unit = {}
    ) {
        if (_state.value.sending) {
            attachmentStore.delete(file)
            _state.update { it.copy(error = "unreachable") }
            onSent(false)
            return
        }
        if (!file.isFile || file.length() > SupportAttachmentStore.MAX_BYTES) {
            attachmentStore.delete(file)
            fail("too_large", onSent)
            return
        }
        _state.update { it.copy(sending = true, sendingAttachmentName = name, error = null) }
        viewModelScope.launch {
            try {
                val cid = ChatHost.userCid(prefs)
                handle(
                    transport.sendAttachment(file, name, mime, caption.take(MAX_TEXT_LEN), cid),
                    onSent
                )
            } catch (_: Exception) {
                fail("unreachable", onSent)
            } finally {
                attachmentStore.delete(file)
                _state.update { it.copy(sendingAttachmentName = null) }
            }
        }
    }

    private suspend fun handle(result: SupportSendResult, onSent: (Boolean) -> Unit) {
        when (result) {
            SupportSendResult.Ok -> {
                refresh()
                _state.update { it.copy(sending = false) }
                onSent(true)
            }
            SupportSendResult.RateLimited -> fail("rate_limited", onSent)
            SupportSendResult.TooLong -> fail("too_long", onSent)
            SupportSendResult.TooLarge -> fail("too_large", onSent)
            SupportSendResult.BadType -> fail("bad_type", onSent)
            SupportSendResult.QuotaExceeded -> fail("quota_exceeded", onSent)
            SupportSendResult.BadInput -> fail("bad_input", onSent)
            SupportSendResult.Unreachable -> fail("unreachable", onSent)
        }
    }

    private fun fail(code: String, onSent: (Boolean) -> Unit) {
        _state.update { it.copy(sending = false, error = code) }
        onSent(false)
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    /** Периодический опрос чата, пока экран открыт. */
    private var pollingJob: Job? = null

    fun startPolling() {
        if (pollingJob?.isActive == true) return
        _state.update { it.copy(pollActive = true) }
        pollingJob = viewModelScope.launch {
            refresh()
            while (true) {
                delay(POLL_INTERVAL_MS)
                refresh()
            }
        }
    }

    fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
        _state.update { it.copy(pollActive = false) }
    }
}
