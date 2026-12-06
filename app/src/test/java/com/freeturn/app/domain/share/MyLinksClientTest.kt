package com.freeturn.app.domain.share

import com.freeturn.app.data.share.FreeturnLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MyLinksClientTest {

    @Test
    fun `bind body ok`() {
        assertEquals(MyBindResult.Ok, MyLinksClient.parseBindBody(200, """{"ok":true}"""))
    }

    @Test
    fun `bind error codes map to results`() {
        assertEquals(MyBindResult.AlreadyBound, MyLinksClient.parseBindBody(200, """{"ok":false,"error":"already_bound"}"""))
        assertEquals(MyBindResult.NoCid, MyLinksClient.parseBindBody(400, """{"ok":false,"error":"no_cid"}"""))
        assertEquals(MyBindResult.BadLink, MyLinksClient.parseBindBody(400, """{"ok":false,"error":"bad_link"}"""))
        assertEquals(MyBindResult.UnknownCid, MyLinksClient.parseBindBody(404, """{"ok":false,"error":"unknown_cid"}"""))
        assertEquals(MyBindResult.RateLimited, MyLinksClient.parseBindBody(429, """{"ok":false,"error":"rate_limited"}"""))
    }

    @Test
    fun `bind garbage body is unreachable`() {
        assertEquals(MyBindResult.Unreachable, MyLinksClient.parseBindBody(200, "not json"))
        assertEquals(MyBindResult.Unreachable, MyLinksClient.parseBindBody(500, ""))
        assertEquals(MyBindResult.Unreachable, MyLinksClient.parseBindBody(500, """{"ok":false,"error":"weird"}"""))
    }

    @Test
    fun `links body parses entries`() {
        val body = """
            {"ok":true,"links":[
                {"cid":"cid1","link":"freefi://abc","name":"Server 1","bound_at":1700000000},
                {"cid":"cid2","link":"freeturn://def","name":"","bound_at":0}
            ]}
        """.trimIndent()
        val result = MyLinksClient.parseLinksBody(200, body) as MyLinksResult.Ok
        assertEquals(2, result.links.size)
        assertEquals("cid1", result.links[0].cid)
        assertEquals("freefi://abc", result.links[0].link)
        assertEquals("Server 1", result.links[0].name)
        assertEquals(1700000000L, result.links[0].boundAt)
        assertEquals("cid2", result.links[1].cid)
        assertTrue(FreeturnLink.looksLikeLink(result.links[1].link))
    }

    @Test
    fun `links entries without link are skipped`() {
        val body = """{"ok":true,"links":[{"cid":"a","name":"x"},{"link":"freefi://abc","cid":"b"}]}"""
        val result = MyLinksClient.parseLinksBody(200, body) as MyLinksResult.Ok
        assertEquals(1, result.links.size)
        assertEquals("b", result.links[0].cid)
    }

    @Test
    fun `links error and garbage are mapped`() {
        assertEquals(MyLinksResult.RateLimited, MyLinksClient.parseLinksBody(429, """{"ok":false,"error":"rate_limited"}"""))
        assertEquals(MyLinksResult.Unreachable, MyLinksClient.parseLinksBody(500, """{"ok":false,"error":"internal"}"""))
        assertEquals(MyLinksResult.Unreachable, MyLinksClient.parseLinksBody(200, "garbage"))
        assertEquals(MyLinksResult.Unreachable, MyLinksClient.parseLinksBody(500, ""))
    }

    @Test
    fun `links empty list stays empty`() {
        val result = MyLinksClient.parseLinksBody(200, """{"ok":true,"links":[]}""") as MyLinksResult.Ok
        assertTrue(result.links.isEmpty())
    }
}
