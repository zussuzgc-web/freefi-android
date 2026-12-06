package com.freeturn.app.domain.share

import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.server.Server
import com.freeturn.app.data.share.FreeturnLink
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Тихий bind ссылки к ВК: что отправляется, когда молчим и что запоминаем. */
private fun testServer(cid: String) = Server(
    name = "srv",
    client = ClientConfig(serverAddress = "1.2.3.4:56000", statusPort = 56001, clientId = cid)
)

class LinkBinderTest {

    private class FakePrefs(
        var vkId: String? = "12345",
        var server: Server? = testServer("cid123"),
        var bound: String? = null
    ) : MyLinkPrefs {
        override suspend fun vkUserId(): String? = vkId
        override suspend fun activeServer(): Server? = server
        override suspend fun lastBound(): String? = bound
        override suspend fun markLastBound(key: String) {
            bound = key
        }
    }

    private class FakeApi(
        var bindResult: MyBindResult = MyBindResult.Ok
    ) : MyLinksApi {
        val binds = mutableListOf<Pair<String, String>>()
        var bindVkId: String? = null
        override suspend fun myBind(endpoint: String, link: String, vkId: String): MyBindResult {
            binds.add(endpoint to link)
            bindVkId = vkId
            return bindResult
        }

        override suspend fun myLinks(endpoint: String, vkId: String, peer: Boolean): MyLinksResult =
            MyLinksResult.Ok(emptyList())
    }

    private val endpoint = "1.2.3.4:56001"

    @Test
    fun `no vk id skips network`() = runTest {
        val prefs = FakePrefs(vkId = null)
        val api = FakeApi()
        LinkBinder(prefs, api).bindServer()
        assertTrue(api.binds.isEmpty())
    }

    @Test
    fun `no active server skips network`() = runTest {
        val prefs = FakePrefs(server = null)
        val api = FakeApi()
        LinkBinder(prefs, api).bindServer()
        assertTrue(api.binds.isEmpty())
    }

    @Test
    fun `link without cid skips network`() = runTest {
        val prefs = FakePrefs(server = testServer(""))
        val api = FakeApi()
        LinkBinder(prefs, api).bindServer()
        assertTrue(api.binds.isEmpty())
        assertNull(prefs.bound)
    }

    @Test
    fun `bind sends endpoint link and vk id and marks pair`() = runTest {
        val prefs = FakePrefs()
        val api = FakeApi()
        LinkBinder(prefs, api).bindServer()
        assertEquals(1, api.binds.size)
        assertEquals(endpoint, api.binds[0].first)
        assertEquals("12345", api.bindVkId)
        assertEquals("cid123", FreeturnLink.parse(api.binds[0].second).getOrNull()?.clientId)
        assertEquals("cid123@$endpoint@0", prefs.bound)
    }

    @Test
    fun `unchanged pair is not resent`() = runTest {
        val prefs = FakePrefs()
        val api = FakeApi()
        val binder = LinkBinder(prefs, api)
        binder.bindServer()
        binder.bindServer()
        assertEquals(1, api.binds.size)
    }

    @Test
    fun `changed host is resent to new endpoint`() = runTest {
        val prefs = FakePrefs()
        val api = FakeApi()
        val binder = LinkBinder(prefs, api)
        binder.bindServer()
        prefs.server = testServer("cid123").copy(
            client = prefs.server!!.client.copy(serverAddress = "5.6.7.8:56000", statusPort = 56001)
        )
        binder.bindServer()
        assertEquals(2, api.binds.size)
        assertEquals("5.6.7.8:56001", api.binds[1].first)
        assertEquals("cid123@5.6.7.8:56001@0", prefs.bound)
    }

    @Test
    fun `already bound counts as success`() = runTest {
        val prefs = FakePrefs()
        val api = FakeApi(bindResult = MyBindResult.AlreadyBound)
        LinkBinder(prefs, api).bindServer()
        assertEquals("cid123@$endpoint@0", prefs.bound)
    }

    @Test
    fun `renewal with same pair but new expiry is re-bound`() = runTest {
        val prefs = FakePrefs()
        val api = FakeApi()
        val binder = LinkBinder(prefs, api)
        binder.bindServer()
        // Продление: cid и endpoint не изменились, срок подписки вырос.
        prefs.server = testServer("cid123").copy(
            client = prefs.server!!.client.copy(subscriptionExpiresEpoch = 1800000000L)
        )
        binder.bindServer()
        assertEquals(2, api.binds.size)
        assertEquals(endpoint, api.binds[1].first)
        assertEquals("cid123@$endpoint@1800000000", prefs.bound)
        // Неизменный отпечаток после этого снова не отправляется.
        binder.bindServer()
        assertEquals(2, api.binds.size)
    }

    @Test
    fun `rate limited is not stored and is retried`() = runTest {
        val prefs = FakePrefs()
        val api = FakeApi(bindResult = MyBindResult.RateLimited)
        val binder = LinkBinder(prefs, api)
        binder.bindServer()
        assertNull(prefs.bound)
        api.bindResult = MyBindResult.Ok
        binder.bindServer()
        assertEquals(2, api.binds.size)
        assertEquals("cid123@$endpoint@0", prefs.bound)
    }

    @Test
    fun `unreachable is not stored`() = runTest {
        val prefs = FakePrefs()
        val api = FakeApi(bindResult = MyBindResult.Unreachable)
        LinkBinder(prefs, api).bindServer()
        assertNull(prefs.bound)
    }
}
