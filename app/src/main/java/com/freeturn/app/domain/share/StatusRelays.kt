package com.freeturn.app.domain.share

import com.freeturn.app.BuildConfig
import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.server.Server

/**
 * Ретрансляторы statusd для серверов, закрытых провайдером без VPN.
 * [BuildConfig.STATUS_RELAYS]: "target_host:target_port=relay_host:relay_port"
 * через запятую. Ретранслятор - прозрачный TCP-проброс на statusd целевого
 * сервера: запросы идут теми же путями, отвечает сам statusd сервера.
 */
object StatusRelays {

    private const val GLOBAL_ID = "status-relay"

    private val relays: Map<String, Server> by lazy { parseList(BuildConfig.STATUS_RELAYS) }

    /** Ретранслятор для statusd сервера; null - прямого адреса нет или он не настроен. */
    fun forServer(server: Server): Server? {
        val host = StatusdClient.hostOf(server.client.serverAddress)
        val port = StatusdClient.effectiveStatusPort(server.client.statusPort, server.client.serverAddress)
        if (host.isBlank() || port <= 0) return null
        return relays["$host:$port"]
    }

    internal fun parseList(raw: String): Map<String, Server> {
        val out = LinkedHashMap<String, Server>()
        raw.split(',').forEachIndexed { i, part ->
            val eq = part.indexOf('=')
            if (eq <= 0) return@forEachIndexed
            val target = part.substring(0, eq).trim()
            val relay = part.substring(eq + 1).trim()
            val tColon = target.lastIndexOf(':')
            if (tColon <= 0) return@forEachIndexed
            val tHost = target.substring(0, tColon).trim()
            val tPort = target.substring(tColon + 1).toIntOrNull() ?: return@forEachIndexed
            if (tHost.isBlank() || tPort !in 1..65535) return@forEachIndexed
            val rColon = relay.lastIndexOf(':')
            if (rColon <= 0) return@forEachIndexed
            val rHost = relay.substring(0, rColon).trim()
            val rPort = relay.substring(rColon + 1).toIntOrNull() ?: return@forEachIndexed
            if (rHost.isBlank() || rPort !in 1..65535) return@forEachIndexed
            out["$tHost:$tPort"] = Server(
                id = "$GLOBAL_ID-$i",
                name = "relay",
                client = ClientConfig(serverAddress = rHost, statusPort = rPort)
            )
        }
        return out
    }
}
