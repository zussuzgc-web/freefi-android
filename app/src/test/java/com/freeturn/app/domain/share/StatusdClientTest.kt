package com.freeturn.app.domain.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusdClientTest {

    @Test
    fun `explicit status port wins`() {
        assertEquals(56001, StatusdClient.effectiveStatusPort(56001, "1.2.3.4:56000"))
        assertEquals(65535, StatusdClient.effectiveStatusPort(70000, "1.2.3.4:56000"))
    }

    @Test
    fun `status port derived from peer port plus one`() {
        assertEquals(56257, StatusdClient.effectiveStatusPort(0, "77.90.52.175:56256"))
        assertEquals(56001, StatusdClient.effectiveStatusPort(0, "1.2.3.4:56000"))
    }

    @Test
    fun `ipv6 derived from bracketed address`() {
        assertEquals(56001, StatusdClient.effectiveStatusPort(0, "[::1]:56000"))
    }

    @Test
    fun `no resolvable peer port yields zero`() {
        assertEquals(0, StatusdClient.effectiveStatusPort(0, "1.2.3.4"))
        assertEquals(0, StatusdClient.effectiveStatusPort(0, ""))
        assertEquals(0, StatusdClient.effectiveStatusPort(0, "example.com"))
    }

    @Test
    fun `host extracted from ipv4 and ipv6 addresses`() {
        assertEquals("1.2.3.4", StatusdClient.hostOf("1.2.3.4"))
        assertEquals("1.2.3.4", StatusdClient.hostOf("1.2.3.4:56256"))
        assertEquals("::1", StatusdClient.hostOf("[::1]:56000"))
        assertEquals("example.com", StatusdClient.hostOf("example.com"))
        assertEquals("", StatusdClient.hostOf(""))
    }

    @Test
    fun `support chat parses attachment metadata`() {
        val body = """{"ok":true,"messages":[{"t":100,"from":"user","text":"log","attachment":{"id":"a1","name":"freefy-log.txt","mime":"text/plain","size":12}}]}"""
        val messages = StatusdClient.parseSupportChat(body)
        assertEquals(1, messages.size)
        val attachment = messages[0].attachment
        assertNotNull(attachment)
        assertEquals("a1", attachment!!.id)
        assertEquals("freefy-log.txt", attachment.name)
        assertEquals("text/plain", attachment.mime)
        assertEquals(12L, attachment.size)
    }

    @Test
    fun `support chat tolerates missing and garbage attachments`() {
        val withoutField = StatusdClient.parseSupportChat(
            """{"ok":true,"messages":[{"t":1,"from":"admin","text":"hi"}]}"""
        )
        assertEquals(1, withoutField.size)
        assertNull(withoutField[0].attachment)

        val garbage = StatusdClient.parseSupportChat(
            """{"ok":true,"messages":[{"t":2,"from":"user","text":"x","attachment":"oops"},{"t":3,"from":"user","text":"y","attachment":{"name":"no-id"}},{"t":4,"from":"user","text":"z"}]}"""
        )
        assertEquals(3, garbage.size)
        assertTrue(garbage.all { it.attachment == null })
    }

    @Test
    fun `support error codes map to send results`() {
        assertEquals(SupportSendResult.RateLimited, StatusdClient.supportErrorResult("rate_limited"))
        assertEquals(SupportSendResult.TooLong, StatusdClient.supportErrorResult("too_long"))
        assertEquals(SupportSendResult.TooLarge, StatusdClient.supportErrorResult("too_large"))
        assertEquals(SupportSendResult.BadType, StatusdClient.supportErrorResult("bad_type"))
        assertEquals(SupportSendResult.QuotaExceeded, StatusdClient.supportErrorResult("quota_exceeded"))
        assertEquals(SupportSendResult.BadInput, StatusdClient.supportErrorResult("bad_input"))
        assertEquals(SupportSendResult.BadInput, StatusdClient.supportErrorResult("internal"))
        assertEquals(SupportSendResult.BadInput, StatusdClient.supportErrorResult(""))
    }
}