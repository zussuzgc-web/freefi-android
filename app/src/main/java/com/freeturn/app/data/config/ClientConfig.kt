package com.freeturn.app.data.config

data class ClientConfig(
    val serverAddress: String = "",
    val vkLink: String = "",
    val provider: String = Provider.VK,
    val threads: Int = DEFAULT_THREADS,
    val streamsPerCred: Int = DEFAULT_STREAMS_PER_CRED,
    val useUdp: Boolean = false,
    val manualCaptcha: Boolean = false,
    val localPort: String = DEFAULT_LOCAL_PORT,
    val debugMode: Boolean = false,
    val useCarrierDns: Boolean = true,
    val dnsMode: String = DnsMode.AUTO,
    val customDns: String = "",
    val syncServerSwitches: Boolean = true,
    val magicSwitch: Boolean = false,
    val magicTurn: String = "",
    val tunnelTransport: String = TunnelTransport.NONE,
    val wireGuardConfig: String = "",
    val wireGuardTunnelName: String = TunnelTransport.DEFAULT_TUNNEL_NAME,
    val splitTunnelMode: String = SplitTunnelMode.EXCLUDE,
    /**
     * Package-имена для include/exclude (разделители: запятая/пробел/перенос строки).
     * Пустой в exclude-режиме = дефолтный список рос-сервисов (см. [splitTunnelSelection]).
     */
    val splitTunnelApps: String = "",
    val logsEnabled: Boolean = true,
    /** Unix-секунды окончания подписки (из share-ссылки); 0 = бессрочно. Для гостя без SSH — источник информации о сроке. */
    val subscriptionExpiresEpoch: Long = 0L,
    /** TCP-порт HTTP-statusd на сервере (порт прослушки туннеля + 1); 0 = статус недоступен. */
    val statusPort: Int = 0,
    val clientId: String = "",
    /** Метод обхода: vk = текущее ядро, telemost/wbstream = olcrtc. */
    val rtcMethod: String = RtcMethod.VK,
    /** Транспорт olcrtc (vp8channel для telemost/wbstream). */
    val rtcTransport: String = "vp8channel",
    /** Комната Telemost/WB Stream, созданная админом. */
    val rtcRoom: String = "",
    /** 64-hex ключ шифрования olcrtc (из ссылки). */
    val rtcKey: String = "",
    /** Опциональный токен провайдера. */
    val rtcToken: String = "",
    /**
     * Токен ВК для авторизованного режима ядра (`-vk-user-token`). Живёт только
     * на устройстве: хранится в AppPreferences, в [com.freeturn.app.data.server.ServerJson]
     * и ссылки не попадает, поэтому поля здесь - носитель для [toCoreJson].
     */
    val vkUserToken: String = "",
    /** Момент получения [vkUserToken] (epochMillis); ядро считает токен живым сутки. */
    val vkUserTokenAt: Long = 0L
) {
    val wireGuardActive: Boolean
        get() = tunnelTransport == TunnelTransport.WIREGUARD && wireGuardConfig.isNotBlank()

    companion object {
        const val DEFAULT_LOCAL_PORT = "127.0.0.1:9000"
        const val DEFAULT_THREADS = 6
        const val DEFAULT_STREAMS_PER_CRED = 6
        const val ANON_MAX_THREADS = 10
        const val ANON_FALLBACK_THREADS = 6
        /** Потолок потоков для всех конфигов: 6 стабильнее 12 при квоте ВК и обрывах. */
        const val STABLE_MAX_THREADS = 6
        // Не настройка, а константа транспорта: WG идёт поверх TURN (STUN-обёртка +
        // UDP + IP), дефолтные 1420 фрагментируются. 1280 - минимум IPv6, живёт везде.
        // Серверная сторона держит то же значение (control.sh, WG_MTU).
        const val WG_MTU = 1280
    }
}

fun ClientConfig.withAnonFallbackThreads(): ClientConfig =
    if (rtcMethod == RtcMethod.VK_TEAMS_TURN) {
        copy(
            threads = ClientConfig.ANON_FALLBACK_THREADS,
            streamsPerCred = ClientConfig.ANON_FALLBACK_THREADS
        )
    } else {
        this
    }

fun ClientConfig.effectiveAnonThreads(): Int {
    if (rtcMethod != RtcMethod.VK_TEAMS_TURN) return 0
    return (threads.takeIf { it > 0 } ?: ClientConfig.DEFAULT_THREADS)
        .coerceAtMost(ClientConfig.ANON_MAX_THREADS)
}
