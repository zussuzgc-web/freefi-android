package com.freeturn.app.viewmodel.mylinks

import com.freeturn.app.domain.share.MyBindResult
import com.freeturn.app.domain.share.MyLinksApi
import com.freeturn.app.domain.share.MyLinksResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Фолбэк списка «Моих ссылок» через прокси-ручку соседнего хоста. */
class MyLinksViewModelTest {

    private val hosts = listOf("77.90.52.175:56257", "94.249.184.241:56001")
    private val vkId = "12345"

    private class FakeApi(
        private val direct: MyLinksResult,
        private val peer: MyLinksResult
    ) : MyLinksApi {
        val directCalls = mutableListOf<String>()
        val peerCalls = mutableListOf<String>()
        override suspend fun myBind(endpoint: String, link: String, vkId: String): MyBindResult =
            MyBindResult.Ok

        override suspend fun myLinks(endpoint: String, vkId: String, peer: Boolean): MyLinksResult {
            if (peer) peerCalls.add(endpoint) else directCalls.add(endpoint)
            return if (peer) this.peer else direct
        }
    }

    private fun ok(cid: String = "cid1") =
        MyLinksResult.Ok(listOf(com.freeturn.app.domain.share.MyLink(cid, "freefi://abc", "srv", 0L)))

    @Test
    fun `direct unreachable falls back to peer host`() = runTest {
        val api = FakeApi(MyLinksResult.Unreachable, ok())
        val result = MyLinksViewModel.loadHost(api, hosts[0], vkId, hosts)
        assertEquals(ok(), result)
        assertEquals(listOf(hosts[0]), api.directCalls)
        assertEquals(listOf(hosts[1]), api.peerCalls)
    }

    @Test
    fun `direct ok skips peer request`() = runTest {
        val api = FakeApi(ok(), ok())
        val result = MyLinksViewModel.loadHost(api, hosts[0], vkId, hosts)
        assertEquals(ok(), result)
        assertTrue(api.peerCalls.isEmpty())
    }

    @Test
    fun `rate limited direct falls back to peer`() = runTest {
        val api = FakeApi(MyLinksResult.RateLimited, ok())
        val result = MyLinksViewModel.loadHost(api, hosts[0], vkId, hosts)
        assertEquals(ok(), result)
        assertEquals(listOf(hosts[1]), api.peerCalls)
    }

    @Test
    fun `both paths unreachable stay unreachable`() = runTest {
        val api = FakeApi(MyLinksResult.Unreachable, MyLinksResult.Unreachable)
        val result = MyLinksViewModel.loadHost(api, hosts[0], vkId, hosts)
        assertEquals(MyLinksResult.Unreachable, result)
        assertEquals(listOf(hosts[0]), api.directCalls)
        assertEquals(listOf(hosts[1]), api.peerCalls)
    }

    @Test
    fun `rate limited on both paths stays rate limited`() = runTest {
        val api = FakeApi(MyLinksResult.RateLimited, MyLinksResult.RateLimited)
        val result = MyLinksViewModel.loadHost(api, hosts[0], vkId, hosts)
        assertEquals(MyLinksResult.RateLimited, result)
    }

    @Test
    fun `no other host means no peer call`() = runTest {
        val api = FakeApi(MyLinksResult.Unreachable, ok())
        val result = MyLinksViewModel.loadHost(api, hosts[0], vkId, listOf(hosts[0]))
        assertEquals(MyLinksResult.Unreachable, result)
        assertTrue(api.peerCalls.isEmpty())
    }
}
