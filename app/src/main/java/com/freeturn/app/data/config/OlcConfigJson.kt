package com.freeturn.app.data.config

import org.json.JSONObject

/** Конфиг olcrtc для мобильного моста. Ключи совпадают с Go-фасадом. */
object OlcConfigJson {
    private const val LIVENESS_INTERVAL_MS = 20000
    private const val LIVENESS_TIMEOUT_MS = 60000
    private const val LIVENESS_FAILURES = 10

    fun encode(
        method: String,
        room: String,
        key: String,
        token: String,
        deviceId: String,
        dns: String
    ): String = JSONObject().apply {
        put("provider", olcProvider(method))
        put("transport", if (method == RtcMethod.JITSI || method == RtcMethod.FAST) {
            "datachannel"
        } else {
            "vp8channel"
        })
        put("room", room)
        put("key", key)
        if (token.isNotBlank()) put("token", token)
        put("deviceID", deviceId)
        put("socksPort", 1080)
        if (dns.isNotBlank()) {
            val withPort = when {
                dns.startsWith("[") -> dns
                dns.count { it == ':' } >= 2 -> "[$dns]:53"
                dns.contains(':') -> dns
                else -> "$dns:53"
            }
            put("dns", withPort)
            put("relayDns", relayDns(withPort))
        }
        put("vp8Fps", 30)
        put("vp8Batch", 64)
        put("livenessIntervalMs", LIVENESS_INTERVAL_MS)
        put("livenessTimeoutMs", LIVENESS_TIMEOUT_MS)
        put("livenessFailures", LIVENESS_FAILURES)
    }.toString()

    private fun olcProvider(method: String): String = when (method) {
        RtcMethod.FAST, RtcMethod.JITSI -> "jitsi"
        else -> method
    }

    /** DNS, которым резолвит сервер-выход (8.8.8.8), если физический DNS локальный/приватный. */
    private fun relayDns(dnsWithPort: String): String {
        val host = when {
            dnsWithPort.startsWith("[") -> dnsWithPort.substringAfter("[").substringBefore("]")
            dnsWithPort.count { it == ':' } == 1 -> dnsWithPort.substringBefore(':')
            else -> dnsWithPort
        }
        val octets = host.split(".").mapNotNull { it.toIntOrNull() }
        val isPrivateV4 = octets.size == 4 && (
            octets[0] == 10 ||
                octets[0] == 127 ||
                (octets[0] == 172 && octets[1] in 16..31) ||
                (octets[0] == 192 && octets[1] == 168) ||
                (octets[0] == 100 && octets[1] in 64..127) ||
                (octets[0] == 169 && octets[1] == 254)
            )
        return if (isPrivateV4) "8.8.8.8:53" else dnsWithPort
    }
}
