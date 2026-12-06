package com.freeturn.app.domain.support

import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.server.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Разбор BuildConfig.CHAT_HOST: от него зависит, куда уйдёт чат поддержки. */
class ChatHostTest {

    private fun server(address: String, statusPort: Int) =
        Server(name = "t", client = ClientConfig(serverAddress = address, statusPort = statusPort))

    @Test
    fun `parses host and port`() {
        val server = ChatHost.parse("77.90.52.175:56257")
        assertEquals("77.90.52.175", server?.client?.serverAddress)
        assertEquals(56257, server?.client?.statusPort)
        assertEquals(ChatHost.GLOBAL_ID, server?.id)
    }

    @Test
    fun `trims spaces`() {
        val server = ChatHost.parse("  77.90.52.175:56257  ")
        assertEquals("77.90.52.175", server?.client?.serverAddress)
        assertEquals(56257, server?.client?.statusPort)
    }

    @Test
    fun `keeps hostname`() {
        val server = ChatHost.parse("support.example.com:8080")
        assertEquals("support.example.com", server?.client?.serverAddress)
        assertEquals(8080, server?.client?.statusPort)
    }

    @Test
    fun `rejects junk`() {
        assertNull(ChatHost.parse(""))
        assertNull(ChatHost.parse("   "))
        assertNull(ChatHost.parse("77.90.52.175"))
        assertNull(ChatHost.parse(":56257"))
        assertNull(ChatHost.parse("77.90.52.175:"))
        assertNull(ChatHost.parse("77.90.52.175:abc"))
        assertNull(ChatHost.parse("77.90.52.175:0"))
        assertNull(ChatHost.parse("77.90.52.175:70000"))
    }

    @Test
    fun `parses list with primary and backup`() {
        val list = ChatHost.parseList("77.90.52.175:56257, 94.249.184.241:56001")
        assertEquals(2, list.size)
        assertEquals("77.90.52.175", list[0].client.serverAddress)
        assertEquals(56257, list[0].client.statusPort)
        assertEquals("94.249.184.241", list[1].client.serverAddress)
        assertEquals(56001, list[1].client.statusPort)
        assertTrue(list[0].id.startsWith(ChatHost.GLOBAL_ID))
        assertTrue(list[1].id.startsWith(ChatHost.GLOBAL_ID))
    }

    @Test
    fun `skips junk parts in list`() {
        val list = ChatHost.parseList("77.90.52.175:56257, broken, ,94.249.184.241:56001")
        assertEquals(2, list.size)
    }

    @Test
    fun `empty list stays empty`() {
        assertTrue(ChatHost.parseList("").isEmpty())
        assertTrue(ChatHost.parseList(" , ,").isEmpty())
    }

    @Test
    fun `endpoint keeps explicit status port`() {
        assertEquals("94.249.184.241:56001", ChatHost.endpointOf(server("94.249.184.241:56256", 56001)))
    }

    @Test
    fun `endpoint derives port from address when unset`() {
        assertEquals("77.90.52.175:56257", ChatHost.endpointOf(server("77.90.52.175:56256", 0)))
    }

    @Test
    fun `hasEndpoint rejects broken addresses`() {
        assertTrue(ChatHost.hasEndpoint(server("77.90.52.175", 56257)))
        assertFalse(ChatHost.hasEndpoint(server("", 56257)))
        assertFalse(ChatHost.hasEndpoint(server("77.90.52.175", 0)))
    }
}
