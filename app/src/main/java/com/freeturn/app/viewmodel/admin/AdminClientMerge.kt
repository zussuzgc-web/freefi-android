package com.freeturn.app.viewmodel.admin

import java.time.Instant

internal object AdminClientMerge {
    val UNLIMITED_EXPIRY: Instant = Instant.parse("9999-12-31T23:59:59Z")

    fun finiteExpiry(value: String?): Long? = try {
        value?.let { Instant.parse(it).takeIf { parsed -> parsed.isBefore(UNLIMITED_EXPIRY) }?.epochSecond }
    } catch (_: Exception) {
        null
    }

    fun mergeExpiry(vararg values: String?): String {
        val parsed = values.mapNotNull { value ->
            value?.takeIf { it.isNotBlank() }?.let { it to finiteExpiry(it) }
        }
        return parsed.filter { it.second != null }.maxByOrNull { it.second!! }?.first
            ?: UNLIMITED_EXPIRY.toString()
    }

    fun pickClient(a: AdminClient, b: AdminClient): AdminClient {
        val ea = finiteExpiry(a.expires_at)
        val eb = finiteExpiry(b.expires_at)
        val newer = when {
            ea == null && eb == null -> a
            ea == null -> b
            eb == null -> a
            else -> if (eb >= ea) b else a
        }
        return newer.copy(
            blocked = a.blocked || b.blocked,
            vk_link = listOf(a.vk_link, b.vk_link).firstOrNull { it.isNotBlank() } ?: "",
            wg_pubkey = a.wg_pubkey?.takeIf { it.isNotBlank() } ?: b.wg_pubkey?.takeIf { it.isNotBlank() },
            wg_ip = a.wg_ip?.takeIf { it.isNotBlank() } ?: b.wg_ip?.takeIf { it.isNotBlank() },
            created_at = listOf(a.created_at, b.created_at).firstOrNull { it.isNotBlank() } ?: ""
        )
    }

    fun dedupeClients(clients: List<AdminClient>): List<AdminClient> {
        val byKey = linkedMapOf<String, AdminClient>()
        for (c in clients) {
            val key = c.serverId + "/" + c.id
            val cur = byKey[key]
            byKey[key] = if (cur == null) c else pickClient(cur, c)
        }
        return byKey.values.toList()
    }

    fun collapseLegacyPhantoms(clients: List<AdminClient>): List<AdminClient> {
        val groups = linkedMapOf<String, MutableList<AdminClient>>()
        for (c in clients) {
            val identity = c.id + "/" + c.name.trim().lowercase() + "/" + c.wg_pubkey?.takeIf { it.isNotBlank() }.orEmpty()
            groups.getOrPut(identity) { mutableListOf() } += c
        }
        val result = mutableListOf<AdminClient>()
        for (group in groups.values) {
            val blanks = group.filter { it.serverId.isBlank() }
            val bound = group.filter { it.serverId.isNotBlank() }
            if (bound.isEmpty()) {
                result += blanks.reduce { a, b -> pickClient(a, b) }
            } else {
                for (base in bound) {
                    var merged = base
                    for (blank in blanks) merged = pickClient(merged, blank)
                    result += merged.copy(
                        serverId = base.serverId,
                        serverName = base.serverName,
                        serverAddress = base.serverAddress
                    )
                }
            }
        }
        return result
    }
}
