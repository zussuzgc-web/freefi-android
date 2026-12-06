package com.freeturn.app.domain.share

import com.freeturn.app.data.server.Server
import com.freeturn.app.data.share.FreeturnLink
import com.freeturn.app.data.share.ShareInfo
import com.freeturn.app.data.share.ShareLinkBuilder
import com.freeturn.app.domain.proxy.ProxyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Хранилище, нужное [LinkBinder]: токен ВК, активный сервер и отметка последнего
 * удачного bind. Выделено интерфейсом ради юнит-тестов (AppPreferences его реализует).
 */
interface MyLinkPrefs {
    /** vk_id из OAuth (цифры); null - входа нет/redirect не дал id - bind молчит. */
    suspend fun vkUserId(): String?
    suspend fun activeServer(): Server?
    suspend fun lastBound(): String?
    suspend fun markLastBound(key: String)
}

/**
 * Тихое закрепление ссылки активного сервера за ВК-аккаунтом (statusd /my/bind).
 * Триггер - переход в Connected (ProxyService): пользователь «в сети» и его
 * сервер точно доступен. Никогда не блокирует подключение и не алертит: ошибка
 * любого рода - строка в лог, следующее подключение попробует снова.
 */
class LinkBinder(
    private val prefs: MyLinkPrefs,
    private val api: MyLinksApi
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val inFlight = AtomicBoolean(false)

    /** Fire-and-forget с коалесценцией: частые триггеры дают один запрос. */
    fun bind() {
        if (!inFlight.compareAndSet(false, true)) return
        scope.launch {
            try {
                bindServer()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProxyStore.log("MyLinks: bind не удался: ${e.message}")
            } finally {
                inFlight.set(false)
            }
        }
    }

    /**
     * Один bind активного сервера. Идемпотентность по отпечатку
     * "(cid, endpoint, expires)": он запоминается в prefs только после
     * Ok/AlreadyBound, поэтому неизменный отпечаток повторно не отправляется
     * (иначе 429 на каждом Connected), а смена сервера, cid или срока подписки
     * (продление перезаписывает ссылку на сервере новым exp) отправляется заново.
     */
    suspend fun bindServer() {
        val vkId = prefs.vkUserId()?.trim().takeUnless { it.isNullOrBlank() } ?: return
        val server = prefs.activeServer() ?: return
        val address = server.client.serverAddress
        val host = StatusdClient.hostOf(address)
        val port = StatusdClient.effectiveStatusPort(server.client.statusPort, address)
        if (host.isBlank() || port <= 0) return
        val endpoint = "$host:$port"
        val expires = server.client.subscriptionExpiresEpoch
        val link = ShareLinkBuilder.build(
            server,
            ShareInfo(),
            userName = server.name,
            wgConf = null,
            clientId = server.client.clientId,
            expiresUnix = expires,
            statusPort = port
        )
        val cid = FreeturnLink.parse(link).getOrNull()?.clientId?.trim().orEmpty()
        if (cid.isBlank()) return
        val key = "$cid@$endpoint@$expires"
        if (prefs.lastBound() == key) return
        when (api.myBind(endpoint, link, vkId)) {
            MyBindResult.Ok, MyBindResult.AlreadyBound -> prefs.markLastBound(key)
            MyBindResult.RateLimited ->
                ProxyStore.log("MyLinks: bind $cid отложен (rate limited)")
            MyBindResult.Unreachable ->
                ProxyStore.log("MyLinks: bind $cid не удался (сервер недоступен)")
            else -> ProxyStore.log("MyLinks: bind $cid отклонён сервером")
        }
    }
}
