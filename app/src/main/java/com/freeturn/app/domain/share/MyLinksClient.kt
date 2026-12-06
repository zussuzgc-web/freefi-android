package com.freeturn.app.domain.share

import com.freeturn.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Итог /my/bind: ссылка закреплена или нет. Ошибки приходят кодом в теле {"ok":false,...}. */
sealed class MyBindResult {
    data object Ok : MyBindResult()
    /** Ссылка уже закреплена за этим ВК-аккаунтом - считаем успехом. */
    data object AlreadyBound : MyBindResult()
    data object NoCid : MyBindResult()
    data object BadLink : MyBindResult()
    data object UnknownCid : MyBindResult()
    data object RateLimited : MyBindResult()
    /** Сеть/нечитаемый ответ. */
    data object Unreachable : MyBindResult()
}

/** Итог /my/links. */
sealed class MyLinksResult {
    data class Ok(val links: List<MyLink>) : MyLinksResult()
    data object RateLimited : MyLinksResult()
    data object Unreachable : MyLinksResult()
}

/** Одна закреплённая ссылка из /my/links. */
data class MyLink(
    val cid: String,
    val link: String,
    val name: String,
    /** Epoch-секунды закрепления; 0 = сервер не сообщил. */
    val boundAt: Long
)

/**
 * Транспорт «Моих ссылок» к statusd. Выделен интерфейсом ради чистых юнит-тестов
 * [LinkBinder] и [com.freeturn.app.viewmodel.mylinks.MyLinksViewModel]: подменяется фейком.
 */
interface MyLinksApi {
    /** POST /my/bind: закрепить [link] за ВК-аккаунтом [vkId] на statusd [endpoint] "host:port". */
    suspend fun myBind(endpoint: String, link: String, vkId: String): MyBindResult

    /**
     * GET /my/links?vk_id=...: список закреплённых ссылок. [peer] - прокси-ручка
     * /my/peer/links: хост пересылает запрос в хранилище СОСЕДНЕГО сервера
     * (хранения раздельные по серверам), используется как фолбэк, когда свой
     * хост напрямую недоступен.
     */
    suspend fun myLinks(endpoint: String, vkId: String, peer: Boolean = false): MyLinksResult
}

/**
 * HTTP-клиент ручек /my/bind и /my/links (statusd). Таймауты 8 с: фича тихая,
 * спешить некуда. Разбор тела вынесен в companion-функции - тестируется без сети.
 */
class MyLinksClient : MyLinksApi {

    override suspend fun myBind(endpoint: String, link: String, vkId: String): MyBindResult =
        withContext(Dispatchers.IO) {
            val ep = endpoint.trim()
            if (ep.isBlank() || link.isBlank() || vkId.isBlank()) return@withContext MyBindResult.Unreachable
            val payload = JSONObject().put("link", link.trim()).put("vk_id", vkId.trim())
            val (code, body) = request(ep, "my/bind", "POST", payload.toString())
                ?: return@withContext MyBindResult.Unreachable
            parseBindBody(code, body)
        }

    override suspend fun myLinks(endpoint: String, vkId: String, peer: Boolean): MyLinksResult =
        withContext(Dispatchers.IO) {
            val ep = endpoint.trim()
            if (ep.isBlank() || vkId.isBlank()) return@withContext MyLinksResult.Unreachable
            val path = if (peer) "my/peer/links?vk_id=${vkId.trim()}" else "my/links?vk_id=${vkId.trim()}"
            val (code, body) = request(ep, path, "GET", null)
                ?: return@withContext MyLinksResult.Unreachable
            parseLinksBody(code, body)
        }

    private fun request(
        endpoint: String,
        path: String,
        method: String,
        body: String?
    ): Pair<Int, String>? {
        val conn = (URL("http://$endpoint/$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            requestMethod = method
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        return try {
            body?.let { b -> conn.outputStream.use { it.write(b.toByteArray(Charsets.UTF_8)) } }
            val stream = if (conn.responseCode < 400) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            conn.responseCode to text
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        internal fun parseBindBody(code: Int, body: String): MyBindResult = runCatching {
            val o = JSONObject(body)
            if (o.optBoolean("ok", false)) {
                MyBindResult.Ok
            } else when (o.optString("error")) {
                "already_bound" -> MyBindResult.AlreadyBound
                "no_cid" -> MyBindResult.NoCid
                "bad_link" -> MyBindResult.BadLink
                "unknown_cid" -> MyBindResult.UnknownCid
                "rate_limited" -> MyBindResult.RateLimited
                else -> MyBindResult.Unreachable
            }
        }.getOrDefault(MyBindResult.Unreachable)

        internal fun parseLinksBody(code: Int, body: String): MyLinksResult = runCatching {
            val o = JSONObject(body)
            if (!o.optBoolean("ok", false)) {
                return@runCatching when (o.optString("error")) {
                    "rate_limited" -> MyLinksResult.RateLimited
                    else -> MyLinksResult.Unreachable
                }
            }
            val arr = o.optJSONArray("links") ?: JSONArray()
            MyLinksResult.Ok(
                buildList {
                    for (i in 0 until arr.length()) {
                        val e = arr.optJSONObject(i) ?: continue
                        val link = e.optString("link")
                        if (link.isBlank()) continue
                        add(
                            MyLink(
                                cid = e.optString("cid"),
                                link = link,
                                name = e.optString("name"),
                                boundAt = e.optLong("bound_at", 0L)
                            )
                        )
                    }
                }
            )
        }.getOrDefault(MyLinksResult.Unreachable)
    }
}

/**
 * Адреса восстановления «Моих ссылок» из сборки (BuildConfig.MY_HOSTS): с них
 * тянется список закреплённых ссылок. Bind при этом уходит на statusd активного
 * сервера - он знает свою ссылку, общий хост не обязан.
 */
object MyHosts {

    /** Адреса "host:port" из сборки в порядке приоритета. */
    fun hosts(): List<String> = parseList(BuildConfig.MY_HOSTS)

    /** "host:port[,host:port...]" -> адреса; мусорные части молча выбрасываются. */
    internal fun parseList(raw: String): List<String> =
        raw.split(',')
            .map { it.trim() }
            .filter { it.contains(':') && it.substringBeforeLast(':').isNotBlank() }
            .filter { (it.substringAfterLast(':').toIntOrNull() ?: 0) in 1..65535 }
}
