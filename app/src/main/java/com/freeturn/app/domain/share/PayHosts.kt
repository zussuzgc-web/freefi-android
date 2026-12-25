package com.freeturn.app.domain.share

import com.freeturn.app.BuildConfig
import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.server.Server

/**
 * Платёжные хосты из сборки ([BuildConfig.PAY_HOST]): "host:port[,host:port...]".
 * Первый - основной, остальные - запасные: прямой адрес боевого сервера без VPN
 * закрыт у части провайдеров, поэтому при сетевой ошибке перебор уходит на
 * следующий адрес. Мусорные части строки молча выбрасываются.
 */
object PayHosts {

    const val GLOBAL_ID = "pay-host"

    /** Адреса в порядке приоритета; пусто - платёжные хосты не настроены. */
    fun servers(): List<Server> = parseList(BuildConfig.PAY_HOST)

    internal fun parseList(raw: String): List<Server> =
        raw.split(',')
            .mapIndexedNotNull { i, part -> parse(part)?.copy(id = "$GLOBAL_ID-$i") }

    private fun parse(raw: String): Server? {
        val s = raw.trim()
        val colon = s.lastIndexOf(':')
        if (colon <= 0) return null
        val port = s.substring(colon + 1).toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val host = s.substring(0, colon).trim()
        if (host.isBlank()) return null
        return Server(
            id = GLOBAL_ID,
            name = "pay",
            client = ClientConfig(serverAddress = host, statusPort = port)
        )
    }
}
