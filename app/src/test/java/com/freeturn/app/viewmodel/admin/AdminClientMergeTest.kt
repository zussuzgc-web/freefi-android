package com.freeturn.app.viewmodel.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminClientMergeTest {

    private val unlimited = AdminClientMerge.UNLIMITED_EXPIRY.toString()
    private val finite = "2030-01-01T00:00:00Z"
    private val laterFinite = "2031-01-01T00:00:00Z"

    private fun client(
        id: String = "cid1",
        name: String = "User",
        expires: String = unlimited,
        serverId: String = "s1",
        pubkey: String? = null,
        blocked: Boolean = false
    ) = AdminClient(
        id = id,
        name = name,
        created_at = "",
        expires_at = expires,
        blocked = blocked,
        active = true,
        wg_pubkey = pubkey,
        serverId = serverId
    )

    @Test
    fun `dedupe keeps different cids on one server even with same name`() {
        val result = AdminClientMerge.dedupeClients(listOf(client(id = "a"), client(id = "b")))
        assertEquals(2, result.size)
    }

    @Test
    fun `dedupe keeps same cid on different servers`() {
        val result = AdminClientMerge.dedupeClients(
            listOf(client(id = "a", serverId = "s1"), client(id = "a", serverId = "s2"))
        )
        assertEquals(2, result.size)
    }

    @Test
    fun `dedupe collapses same server and cid and prefers finite expiry`() {
        val result = AdminClientMerge.dedupeClients(
            listOf(client(id = "a", name = "User"), client(id = "a", name = "USER ", expires = finite))
        )
        assertEquals(1, result.size)
        assertEquals(finite, result.single().expires_at)
    }

    @Test
    fun `legacy cleanup merges blank mirror into bound client without losing server`() {
        val result = AdminClientMerge.collapseLegacyPhantoms(
            listOf(
                client(id = "a", name = "User", serverId = ""),
                client(id = "a", name = "  user  ", expires = finite, serverId = "s2"),
                client(id = "b", name = "Other", serverId = "s1")
            )
        )
        assertEquals(2, result.size)
        assertEquals("s2", result.first().serverId)
        assertEquals(finite, result.first().expires_at)
        assertTrue(AdminClientMerge.finiteExpiry(result.first().expires_at) != null)
    }

    @Test
    fun `legacy cleanup keeps explicit clients on different servers`() {
        val result = AdminClientMerge.collapseLegacyPhantoms(
            listOf(
                client(id = "a", name = "User", serverId = "s1"),
                client(id = "a", name = "User", expires = finite, serverId = "s2")
            )
        )
        assertEquals(2, result.size)
        assertEquals(setOf("s1", "s2"), result.map { it.serverId }.toSet())
    }

    @Test
    fun `legacy cleanup keeps clients with different pubkeys`() {
        val result = AdminClientMerge.collapseLegacyPhantoms(
            listOf(
                client(id = "a", serverId = "s1", pubkey = "key1"),
                client(id = "a", serverId = "s2", pubkey = "key2")
            )
        )
        assertEquals(2, result.size)
    }

    @Test
    fun `merge takes maximum finite expiry over sentinel`() {
        assertEquals(laterFinite, AdminClientMerge.mergeExpiry(unlimited, finite, laterFinite))
    }

    @Test
    fun `merge keeps sentinel when there is no finite value`() {
        assertEquals(unlimited, AdminClientMerge.mergeExpiry(unlimited, null, "  "))
    }

    @Test
    fun `merge falls back to sentinel when no value is known`() {
        assertEquals(unlimited, AdminClientMerge.mergeExpiry(null, ""))
    }

    @Test
    fun `merge treats unparsable values as unlimited`() {
        assertEquals(unlimited, AdminClientMerge.mergeExpiry("0", "not-a-date"))
        assertEquals(finite, AdminClientMerge.mergeExpiry("0", finite))
    }

    @Test
    fun `pick skips blank pubkey and ip`() {
        val merged = AdminClientMerge.pickClient(
            client(id = "a", pubkey = "", expires = finite).copy(wg_ip = ""),
            client(id = "a", pubkey = "key", expires = unlimited).copy(wg_ip = "10.0.0.1")
        )
        assertEquals("key", merged.wg_pubkey)
        assertEquals("10.0.0.1", merged.wg_ip)
    }

    @Test
    fun `pick keeps blocked state of either duplicate`() {
        val merged = AdminClientMerge.pickClient(
            client(id = "a", blocked = true),
            client(id = "a", expires = finite)
        )
        assertTrue(merged.blocked)
        assertFalse(merged.expires_at == unlimited)
        assertEquals(finite, merged.expires_at)
    }
}
