package com.freeturn.app.domain.support

import com.freeturn.app.BuildConfig
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.server.Server
import com.freeturn.app.domain.share.StatusdClient
import kotlinx.coroutines.flow.first

/**
 * Хосты чата поддержки. Чат нужен пользователю как раз тогда, когда его сервер
 * недоступен, поэтому он не привязан к выбранному серверу: обращения идут на
 * общий адрес BuildConfig.CHAT_HOST (как платежи на PAY_HOST). Адресов может
 * быть несколько через запятую: первый - основной, остальные - запасные, к ним
 * автоматически уходим, если основной не отвечает. Если в сборке адресов нет
 * вовсе - запасной путь, серверы пользователя.
 */
object ChatHost {

    /** Префикс id виртуальных «общих» серверов: в списке серверов их нет. */
    const val GLOBAL_ID = "chat-host"

    /** Адреса чата из сборки в порядке приоритета; пусто - сборка без общего хоста. */
    fun globals(): List<Server> = parseList(BuildConfig.CHAT_HOST)

    /** "host:port[,host:port...]" -> виртуальные серверы; мусорные части молча выбрасываются. */
    internal fun parseList(raw: String): List<Server> =
        raw.split(',')
            .mapIndexed { i, part -> parse(part)?.copy(id = "$GLOBAL_ID-$i") }
            .filterNotNull()

    /** "host:port" -> виртуальный сервер; null - строка пустая или мусорная. */
    internal fun parse(raw: String): Server? {
        val s = raw.trim()
        val colon = s.lastIndexOf(':')
        if (colon <= 0) return null
        val port = s.substring(colon + 1).toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val host = s.substring(0, colon).trim()
        if (host.isBlank()) return null
        return Server(
            id = GLOBAL_ID,
            name = "support",
            client = ClientConfig(serverAddress = host, statusPort = port)
        )
    }

    /** Адрес чата сервера в виде "host:port" - им и сравниваем кандидатов. */
    fun endpointOf(server: Server): String {
        val address = server.client.serverAddress
        val host = StatusdClient.hostOf(address)
        val port = StatusdClient.effectiveStatusPort(server.client.statusPort, address)
        return "$host:$port"
    }

    /** У сервера есть осмысленный адрес чата (host:port). */
    fun hasEndpoint(server: Server): Boolean =
        endpointOf(server).let { ep ->
            val host = ep.substringBeforeLast(':')
            val port = ep.substringAfterLast(':').toIntOrNull() ?: 0
            host.isNotBlank() && port in 1..65535
        }

    /** Серверы пользователя: активный первым, остальные следом. */
    private suspend fun userServers(prefs: AppPreferences): List<Server> =
        prefs.serversSnapshot.first().let { snap ->
            listOfNotNull(snap.active) + snap.list.filterNot { it.id == snap.activeId }
        }

    /**
     * Кандидаты в порядке попыток: закреплённый адрес (там лежит переписка),
     * адреса из сборки, серверы пользователя. Без повторов по адресу чата.
     */
    suspend fun candidates(prefs: AppPreferences): List<Server> {
        val globals = globals().filter { hasEndpoint(it) }
        val users = userServers(prefs).filter { hasEndpoint(it) }
        val pinned = prefs.chatEndpoint()?.let { ep ->
            (globals + users).firstOrNull { endpointOf(it) == ep }
        }
        return (listOfNotNull(pinned) + globals + users).distinctBy { endpointOf(it) }
    }

    /** Закрепить адрес чата, где лежит переписка (запись в prefs только при смене). */
    suspend fun pin(prefs: AppPreferences, server: Server) {
        val ep = endpointOf(server)
        if (ep.isNotBlank() && prefs.chatEndpoint() != ep) prefs.setChatEndpoint(ep)
    }

    /**
     * cid клиента пользователя (для карточки чата в админ-панели): берётся с
     * сервера пользователя, а не с общего хоста чата. Пусто у гостя без привязки.
     */
    suspend fun userCid(prefs: AppPreferences): String =
        userServers(prefs).firstOrNull()?.client?.clientId?.trim() ?: ""
}
