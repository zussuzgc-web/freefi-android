package com.freeturn.app.data.config

import com.freeturn.app.data.DnsList
import com.freeturn.app.data.server.ServerOpts
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Зеркало `config.ClientJSON` из ядра. Декодер в Go строгий
 * (`DisallowUnknownFields`) и молча не теряет опечатки, поэтому имена полей
 * менять только вместе с Go-схемой. Схема обновляется синхронно с ядром:
 * новые опциональные поля (`vk.userToken`) появляются следом за правкой
 * в `config.ClientJSON`.
 */
@Serializable
data class CoreConfigJson(
    val peer: String,
    val clientId: String,
    val deviceId: String,
    val subUrl: String,
    val provider: String,
    val routes: Boolean,
    val turn: Turn,
    val proxy: Proxy,
    val vk: Vk,
    val obf: Obf,
    val dns: Dns,
    val log: Log,
    /** Только для `proxy.mode = tcp`: в udp ядро отвергает любое отличие от своего дефолта. */
    val kcp: Kcp? = null,
    val tunnel: Tunnel,
) {
    @Serializable
    data class Turn(val n: Int, val transport: String, val host: String, val port: String)

    @Serializable
    data class Proxy(val mode: String, val listen: String)

    @Serializable
    data class Kcp(
        val noDelay: Int,
        val interval: Int,
        val resend: Int,
        val nc: Int,
        val sndWnd: Int,
        val rcvWnd: Int,
        val mtu: Int,
        val ackNoDelay: Boolean,
    )

    @Serializable
    data class Vk(
        val links: List<String>,
        val streamsPerCred: Int,
        val manualCaptcha: Boolean,
        val platform: String,
        /**
         * Авторизованный режим ядра (CLI `-vk-user-token`). Nullable с дефолтом -
         * как поле kcp: null не сериализуется (explicitNulls=false), и конфиг без
         * токена остаётся приемлемым для ядра без этого поля.
         */
        val userToken: String? = null,
    )

    @Serializable
    data class Obf(val profile: String, val key: String, val timingMs: Int)

    @Serializable
    data class Dns(val mode: String, val servers: List<String>)

    @Serializable
    data class Log(val debug: Boolean)

    @Serializable
    data class Tunnel(val mode: String, val config: String, val mtu: Int)

    companion object {
        // Все поля явно: пропущенное ядро молча заменит своим дефолтом. Исключение -
        // kcp: null не сериализуется, и дефолты ARQ остаются за ядром.
        private val json = Json { encodeDefaults = true; explicitNulls = false }

        const val TRANSPORT_TCP = "tcp"
        const val TRANSPORT_UDP = "udp"
        const val PROXY_MODE_TCP = "tcp"
        const val PROXY_MODE_UDP = "udp"
        const val TUNNEL_MODE_NONE = "none"
        const val TUNNEL_MODE_WG = "wg"
        const val PLATFORM_MOBILE = "mobile"
        const val DEFAULT_YANDEX_TURN_ROOM = "01226426248404"

        fun encode(cfg: CoreConfigJson): String = json.encodeToString(cfg)
    }
}

/**
 * Конфиг ядра для `Mobile.start`/`startTunnel`.
 *
 * [carrierDns] - DNS физической сети; уходит в `dns.servers` только когда
 * ручного списка нет и включён свитч "DNS оператора".
 */
fun ClientConfig.toCoreJson(
    srv: ServerOpts,
    carrierDns: String? = null,
    ownClientId: String = "",
    deviceId: String = "",
): String {
    val manualDns = DnsList.normalize(customDns)
    val dnsServers = when {
        manualDns.isNotBlank() -> manualDns.split(",")
        useCarrierDns -> carrierDns?.split(",").orEmpty()
        else -> emptyList()
    }.map { it.trim() }.filter { it.isNotEmpty() }

    val obfOn = srv.obfEnabled && ObfProfile.isValidKey(srv.obfKey)
    // Ядро поднимает встроенный туннель только поверх udp; UI тоже гасит выбор tcp.
    val tcpMode = srv.tcpMode && !wireGuardActive
    val threadCap = if (rtcMethod == RtcMethod.VK_TEAMS_TURN) {
        ClientConfig.ANON_MAX_THREADS
    } else {
        ClientConfig.STABLE_MAX_THREADS
    }
    val n = (threads.takeIf { it > 0 } ?: ClientConfig.DEFAULT_THREADS)
        .coerceAtMost(threadCap)
    val spc = (streamsPerCred.takeIf { it > 0 } ?: ClientConfig.DEFAULT_STREAMS_PER_CRED)
        .coerceAtMost(n)
    val effectiveProvider = when (rtcMethod) {
        RtcMethod.VK_TEAMS_TURN -> Provider.VK_TEAMS
        RtcMethod.YANDEX_TURN -> Provider.YANDEX_TURN
        else -> provider
    }
    val vkLinks = when (rtcMethod) {
        RtcMethod.VK_TEAMS_TURN -> emptyList()
        RtcMethod.YANDEX_TURN -> listOf(
            rtcRoom.trim().ifBlank { vkLink.trim() }.ifBlank { CoreConfigJson.DEFAULT_YANDEX_TURN_ROOM }
        )
        else -> listOf(vkLink)
    }

    return CoreConfigJson.encode(
        CoreConfigJson(
            peer = serverAddress,
            clientId = clientId.ifBlank { ownClientId },
            deviceId = deviceId,
            // Подписок в приложении нет: узел всегда задан руками или ссылкой.
            subUrl = "",
            provider = effectiveProvider,
            // Маршрутами на Android рулит VpnService.
            routes = false,
            turn = CoreConfigJson.Turn(
                // Поле обязательное, а CLI без -n брал свой дефолт. Потолок 6 - для всех
                // конфигов, включая старые и пришедшие из ссылок с n=12.
                n = n,
                transport = if (useUdp) CoreConfigJson.TRANSPORT_UDP else CoreConfigJson.TRANSPORT_TCP,
                host = if (magicSwitch) magicTurn.trim() else "",
                port = "",
            ),
            proxy = CoreConfigJson.Proxy(
                mode = if (tcpMode) CoreConfigJson.PROXY_MODE_TCP else CoreConfigJson.PROXY_MODE_UDP,
                // В туннельном режиме порт не биндится (ядро берёт in-memory pipe),
                // но валидацию проходит и нужен прокси-режиму.
                listen = localPort,
            ),
            vk = CoreConfigJson.Vk(
                links = vkLinks,
                streamsPerCred = spc,
                manualCaptcha = manualCaptcha,
                platform = CoreConfigJson.PLATFORM_MOBILE,
                // Пустой токен не уезжает в JSON: ядро тогда работает как раньше.
                userToken = if (rtcMethod == RtcMethod.VK) vkUserToken.takeIf { it.isNotBlank() } else null,
            ),
            obf = CoreConfigJson.Obf(
                profile = if (obfOn) srv.obfProfile else ObfProfile.NONE,
                key = if (obfOn) srv.obfKey else "",
                // Без профиля ядро отвергает ненулевой пейсинг.
                timingMs = if (obfOn) srv.obfTimingMs else 0,
            ),
            dns = CoreConfigJson.Dns(mode = dnsMode, servers = dnsServers),
            log = CoreConfigJson.Log(debug = debugMode),
            kcp = if (tcpMode) srv.kcp.toCoreJson() else null,
            tunnel = CoreConfigJson.Tunnel(
                mode = if (wireGuardActive) CoreConfigJson.TUNNEL_MODE_WG
                else CoreConfigJson.TUNNEL_MODE_NONE,
                config = if (wireGuardActive) wireGuardConfig else "",
                mtu = ClientConfig.WG_MTU,
            ),
        )
    )
}

private fun KcpProfile.toCoreJson() = CoreConfigJson.Kcp(
    noDelay = noDelay,
    interval = interval,
    resend = resend,
    nc = nc,
    sndWnd = sndWnd,
    rcvWnd = rcvWnd,
    mtu = mtu,
    ackNoDelay = ackNoDelay,
)
