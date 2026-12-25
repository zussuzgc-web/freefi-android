package com.freeturn.app.data.config

import java.security.SecureRandom

object DnsMode {
    const val AUTO = "auto"
    const val PLAIN = "plain"
    const val DOH = "doh"
    val VALUES = listOf(AUTO, PLAIN, DOH)
}

object Provider {
    const val VK = "vk"
    const val VK_TEAMS = "vk_teams"
    const val YANDEX_TURN = "yandex_turn"
    val VALUES = listOf(VK, VK_TEAMS, YANDEX_TURN)
}

/** Метод обхода: VK остаётся в старом ядре, остальные идут через olcrtc. */
object RtcMethod {
    const val VK = "vk"
    /** Пользовательский метод: сервер сам выдаёт комнату и ключ по подписке. */
    const val FAST = "fast"
    const val TELEMOST = "telemost"
    const val WBSTREAM = "wbstream"
    /** Скрытый технический метод для пилота на s1. В пользовательском UI не показываем. */
    const val JITSI = "jitsi"
    /** TURN-провайдер vk_teams: анонимные TURN-данные VK Teams, без VK-логина. */
    const val VK_TEAMS_TURN = "vk_teams"
    /** TURN-провайдер yandex_turn: TURN-данные Telemost по ID комнаты, без аккаунта. */
    const val YANDEX_TURN = "yandex_turn"
    /** RTC-метод vkteams: WebRTC SFU VK Teams через olcrtc (vp8channel). */
    const val VKTEAMS = "vkteams"
    val VALUES = listOf(VK, FAST, TELEMOST, WBSTREAM, JITSI, VK_TEAMS_TURN, YANDEX_TURN, VKTEAMS)
    val RTC_VALUES = listOf(FAST, TELEMOST, WBSTREAM, JITSI, VKTEAMS)

    fun normalize(value: String): String = if (value in VALUES) value else VK
    fun isRtc(value: String): Boolean = value in RTC_VALUES
    fun isGuestTurn(value: String): Boolean = value == VK_TEAMS_TURN || value == YANDEX_TURN
}

object ObfProfile {
    const val NONE = "none"
    const val RTPOPUS = "rtpopus"
    const val RTPOPUS2 = "rtpopus2"
    const val RTPOPUS3 = "rtpopus3"
    val VALUES = listOf(NONE, RTPOPUS, RTPOPUS2, RTPOPUS3)

    // Пейсинг (-obf-timing), мс. 20 = ptime Opus, эталон для мимикрии; выше 60 поток
    // уже не похож на живой звонок и упирается в потолок ~1 пакет на интервал.
    const val TIMING_OFF = 0
    const val TIMING_MAX = 60
    const val TIMING_STEP = 5

    private val KEY_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun isValidKey(key: String): Boolean = key.matches(KEY_REGEX)

    fun generateKey(): String =
        ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
}

// Ядро не принимает IPv6-адреса в скобках.
object HostPort {
    private val REGEX = Regex("""^[\w.\-]+:\d{1,5}$""")

    fun isValid(value: String): Boolean =
        value.matches(REGEX) && value.substringAfterLast(":").toInt() in 1..65535
}

object ClientId {
    private val ID_REGEX = Regex("^[0-9a-f]{32}$")

    fun isValid(id: String): Boolean = id.matches(ID_REGEX)

    fun generate(): String =
        ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
}

/** Режим проброса (-mode): udp - датаграммы WireGuard, tcp - поток Xray/sing-box. */
object ProxyMode {
    const val UDP = "udp"
    const val TCP = "tcp"
    val VALUES = listOf(UDP, TCP)
}

object TunnelTransport {
    const val NONE = "none"
    const val WIREGUARD = "wireguard"
    const val DEFAULT_TUNNEL_NAME = "freefy-wg"
    val VALUES = listOf(NONE, WIREGUARD)
}

object SplitTunnelMode {
    const val ALL = "all"
    const val INCLUDE = "include"
    const val EXCLUDE = "exclude"
    val VALUES = listOf(ALL, INCLUDE, EXCLUDE)
}
