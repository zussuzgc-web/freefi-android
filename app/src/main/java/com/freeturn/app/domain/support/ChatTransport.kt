package com.freeturn.app.domain.support

import com.freeturn.app.data.AppPreferences
import com.freeturn.app.data.server.Server
import com.freeturn.app.domain.share.StatusdClient
import com.freeturn.app.domain.share.SupportMessage
import com.freeturn.app.domain.share.SupportSendResult
import java.io.File

/**
 * Транспорт чата поддержки: перебор адресов чата (закреплённый, основные и
 * запасные из сборки, серверы пользователя) до первого ответившего. Удачный
 * адрес закрепляется в prefs - переписка лежит на нём, и опросы ходят туда же.
 */
class ChatTransport(
    private val prefs: AppPreferences,
    private val statusdClient: StatusdClient
) {

    /** Прочитать чат. null - ни один адрес не ответил: прежний список не трогаем. */
    suspend fun fetch(): List<SupportMessage>? {
        for (server in ChatHost.candidates(prefs)) {
            val messages = statusdClient.supportChat(server, prefs.payInstallId()) ?: continue
            ChatHost.pin(prefs, server)
            return messages
        }
        return null
    }

    /** Отправить сообщение. Перебор адресов до первого принявшего. */
    suspend fun send(text: String, cid: String): SupportSendResult {
        val installId = prefs.payInstallId()
        return tryHosts { server -> statusdClient.supportSend(server, installId, cid, text) }
    }

    suspend fun sendAttachment(
        file: File,
        name: String,
        mime: String,
        caption: String,
        cid: String
    ): SupportSendResult {
        val installId = prefs.payInstallId()
        return tryHosts { server ->
            statusdClient.supportAttachment(server, installId, cid, caption, file, name, mime)
        }
    }

    private suspend fun tryHosts(call: suspend (Server) -> SupportSendResult): SupportSendResult {
        for (server in ChatHost.candidates(prefs)) {
            val result = call(server)
            if (result == SupportSendResult.Unreachable) continue
            if (result == SupportSendResult.Ok) ChatHost.pin(prefs, server)
            return result
        }
        return SupportSendResult.Unreachable
    }
}
