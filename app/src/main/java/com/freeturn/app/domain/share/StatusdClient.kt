package com.freeturn.app.domain.share

import android.content.Context
import com.freeturn.app.data.server.Server
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.freeturn.app.domain.support.SupportAttachmentStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

data class SupportAttachment(
    val id: String = "",
    val name: String = "",
    val mime: String = "",
    val size: Long = 0L
)

/** Сообщение чата поддержки: from = "user" (пользователь) или "admin" (поддержка). */
data class SupportMessage(
    val t: Long,
    val from: String,
    val text: String,
    val attachment: SupportAttachment? = null
)

/** Комната «Быстрого RTC», выданная сервером по подписке. */
data class FastRtcRoom(
    val room: String,
    val key: String,
    val expires: Long
)

/** Итог отправки сообщения в чат поддержки. */
sealed class SupportSendResult {
    data object Ok : SupportSendResult()
    data object RateLimited : SupportSendResult()
    data object TooLong : SupportSendResult()
    data object TooLarge : SupportSendResult()
    data object BadType : SupportSendResult()
    data object QuotaExceeded : SupportSendResult()
    data object BadInput : SupportSendResult()
    /** Сеть/таймаут/некорректный ответ. */
    data object Unreachable : SupportSendResult()
}

/**
 * HTTP-статус подписки гостя: statusd - небольшой Go-демон на сервере
 * (порт туннеля + 1, см. server-control 56-statusd.sh). Гость без SSH не
 * умеет share-list, поэтому тянет JSON напрямую по ?cid=. Любая ошибка
 * тихо -> null: UI живёт снимком из ссылки, пока statusd недоступен.
 */
class StatusdClient(context: Context) {

    private val appContext = context.applicationContext

    /** null - транспорт/парсинг не сошёлся или клиент не найден. */
    suspend fun fetch(server: Server): MySubscription? = withContext(Dispatchers.IO) {
        val c = server.client
        if (c.clientId.isBlank()) return@withContext null
        val statusPort = StatusdClient.effectiveStatusPort(c.statusPort, c.serverAddress)
        if (statusPort <= 0) return@withContext null
        val host = StatusdClient.hostOf(c.serverAddress)
        if (host.isBlank()) return@withContext null
        val query = URLEncoder.encode(c.clientId.trim(), Charsets.UTF_8.name())
        val conn = (URL("http://$host:$statusPort/status?cid=$query").openConnection() as HttpURLConnection)
            .apply {
                connectTimeout = 4_000
                readTimeout = 4_000
                requestMethod = "GET"
            }
        try {
            if (conn.responseCode != 200) return@withContext null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            runCatching {
                val o = JSONObject(body)
                if (!o.optBoolean("found", false)) return@runCatching null
                MySubscription(
                    found = true,
                    expiresEpoch = o.optLong("expires", 0L).takeIf { it > 0L },
                    expired = o.optBoolean("expired", false),
                    online = o.optBoolean("online", false)
                )
            }.getOrNull()
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** Общая точка платёжных ручек statusd: порт как у /status. null = адрес не разобран. */
    private fun payEndpoint(server: Server): String? {
        val c = server.client
        val port = effectiveStatusPort(c.statusPort, c.serverAddress)
        if (port <= 0) return null
        val host = hostOf(c.serverAddress).takeIf { it.isNotBlank() } ?: return null
        return "http://$host:$port"
    }

    /**
     * Запрос к платёжным ручкам. Код не только 200: не-2xx тела тоже читаем - там ошибка
     * {"ok":false,...}. null = сеть/таймаут (unreachable).
     */
    private fun payRequest(
        endpoint: String,
        path: String,
        method: String,
        body: String?
    ): Pair<Int, String>? {
        val conn = (URL("$endpoint/$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 8_000
            requestMethod = method
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        return try {
            body?.let { b ->
                conn.outputStream.use { it.write(b.toByteArray(Charsets.UTF_8)) }
            }
            val stream = if (conn.responseCode < 400) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            conn.responseCode to text
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Быстрый RTC: сервер проверяет подписку и возвращает уникальные комнату/ключ.
     * Ошибка или недоступность -> null (пользователь увидит понятный fail).
     */
    suspend fun fetchFastRoom(server: Server, installId: String): FastRtcRoom? =
        withContext(Dispatchers.IO) {
            val endpoint = payEndpoint(server) ?: return@withContext null
            val payload = JSONObject()
                .put("cid", server.client.clientId.trim())
                .put("install_id", installId.trim())
                .put("fresh", true)
            val (code, body) = payRequest(endpoint, "rtc/room", "POST", payload.toString())
                ?: return@withContext null
            if (code != 200) return@withContext null
            runCatching {
                val o = JSONObject(body)
                if (!o.optBoolean("ok", false)) return@runCatching null
                val room = o.optString("room")
                val key = o.optString("key")
                if (room.isBlank() || key.length != 64) return@runCatching null
                FastRtcRoom(room, key, o.optLong("expires", 0L))
            }.getOrNull()
        }

    /** Тарифы продления. null = недоступен; enabled=false - платежи выключены. */
    suspend fun fetchPlans(server: Server): PayPlans? = withContext(Dispatchers.IO) {
        val endpoint = payEndpoint(server) ?: return@withContext null
        val (code, body) = payRequest(endpoint, "pay/plans", "GET", null) ?: return@withContext null
        if (code != 200) return@withContext null
        runCatching {
            val o = JSONObject(body)
            if (!o.optBoolean("enabled", false)) {
                return@runCatching PayPlans(enabled = false, currency = o.optString("currency"), plans = emptyList())
            }
            val arr = o.optJSONArray("plans") ?: JSONArray()
            val plans = buildList {
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    val months = p.optInt("months", 0)
                    val amount = p.optLong("amount", 0L)
                    if (months > 0 && amount > 0L) add(PayPlans.Plan(months, amount))
                }
            }
            PayPlans(
                enabled = true,
                currency = o.optString("currency", "RUB"),
                plans = plans,
                supportsNew = o.optBoolean("supports_new", true)
            )
        }.getOrNull()
    }

    /**
     * Создание заказа. null = сеть/парсинг не сошлись (unreachable).
     * [type] - "extend" (продление, [cid] обязателен) или "new" (новая подписка,
     * second factor - [installId]); сервер для new закрепляет заказ за cid и
     * возвращает его в ответе - Success этого cid раздаёт дальше.
     */
    suspend fun createOrder(
        server: Server,
        months: Int,
        type: String,
        cid: String?,
        installId: String?
    ): CreateOrderResult? =
        withContext(Dispatchers.IO) {
            val endpoint = payEndpoint(server) ?: return@withContext null
            val payload = JSONObject().put("months", months).put("type", type)
            // cid принимается сервером в нижнем регистре: приводим заранее, а правку
            // со стороны carried-поля тоже не пропускаем.
            if (!cid.isNullOrBlank()) payload.put("cid", cid.trim().lowercase())
            if (!installId.isNullOrBlank()) payload.put("install_id", installId.trim())
            val (code, body) = payRequest(endpoint, "pay/create", "POST", payload.toString())
                ?: return@withContext null
            runCatching {
                val o = JSONObject(body)
                if (o.optBoolean("ok", false)) {
                    val orderId = o.optString("order_id")
                    val payUrl = o.optString("pay_url")
                    if (orderId.isBlank() || payUrl.isBlank()) return@runCatching null
                    CreateOrderResult.Success(
                        orderId = orderId,
                        payUrl = payUrl,
                        amount = o.optLong("amount", 0L),
                        currency = o.optString("currency", "RUB"),
                        expiresInSec = o.optLong("expires_in", 900L),
                        type = o.optString("type", type),
                        // Сервер возвращает cid только для new; /pay/status по такому
                        // заказу требует его же.
                        cid = o.optString("cid").ifBlank { null }
                    )
                } else {
                    val err = o.optString("error")
                    when (err) {
                        "payments_disabled" -> CreateOrderResult.Disabled
                        "unknown_cid" -> CreateOrderResult.UnknownCid
                        else -> CreateOrderResult.Error(err.ifBlank { "http_$code" })
                    }
                }
            }.getOrNull()
        }

    /**
     * Состояние заказа (опрос во время оплаты). null = недоступен/не найден.
     * [cid] - second factor заказа: для extend это cid подписки, для new - cid,
     * вернувшийся из /pay/create; без него /pay/status для new отвечает 400.
     */
    suspend fun orderStatus(server: Server, orderId: String, cid: String?): PayOrderState? =
        withContext(Dispatchers.IO) {
            val endpoint = payEndpoint(server) ?: return@withContext null
            val order = URLEncoder.encode(orderId.trim(), Charsets.UTF_8.name())
            var path = "pay/status?order=$order"
            if (!cid.isNullOrBlank()) {
                path += "&cid=" + URLEncoder.encode(cid.trim(), Charsets.UTF_8.name())
            }
            val (code, body) =
                payRequest(endpoint, path, "GET", null)
                    ?: return@withContext null
            if (code != 200) return@withContext null
            runCatching {
                val o = JSONObject(body)
                if (!o.optBoolean("ok", false)) return@runCatching null
                PayOrderState(
                    state = o.optString("state"),
                    months = o.optInt("months", 0),
                    amount = o.optLong("amount", 0L),
                    expires = o.optLong("expires", 0L),
                    type = o.optString("type", "extend"),
                    link = o.optString("link").takeIf { it.isNotBlank() }
                )
            }.getOrNull()
        }

    /**
     * Отправка сообщения пользователя в чат поддержки (support/send). cid пуст
     * у гостя без привязки - опускается в пейлоаде. Код не только 200: ошибки
     * приходят телом {"ok":false,...}, как у платёжных ручек.
     */
    suspend fun supportSend(
        server: Server,
        installId: String,
        cid: String,
        text: String
    ): SupportSendResult = withContext(Dispatchers.IO) {
        val endpoint = payEndpoint(server) ?: return@withContext SupportSendResult.Unreachable
        val payload = JSONObject().put("install_id", installId.trim()).put("text", text)
        if (cid.isNotBlank()) payload.put("cid", cid.trim())
        val (code, body) = payRequest(endpoint, "support/send", "POST", payload.toString())
            ?: return@withContext SupportSendResult.Unreachable
        runCatching {
            val o = JSONObject(body)
            if (o.optBoolean("ok", false)) SupportSendResult.Ok
            else supportErrorResult(o.optString("error"))
        }.getOrElse { SupportSendResult.Unreachable }
    }

    suspend fun supportAttachment(
        server: Server,
        installId: String,
        cid: String,
        caption: String,
        file: File,
        name: String,
        mime: String
    ): SupportSendResult = withContext(Dispatchers.IO) {
        val endpoint = payEndpoint(server) ?: return@withContext SupportSendResult.Unreachable
        if (!file.isFile || file.length() > SupportAttachmentStore.MAX_BYTES) {
            return@withContext SupportSendResult.TooLarge
        }
        val boundary = "----FreeFiBoundary" + UUID.randomUUID().toString().replace("-", "")
        val safeName = sanitizeHeader(name, 200, "attachment")
        val safeMime = sanitizeHeader(mime, 200, "application/octet-stream")
        val preamble = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"install_id\"\r\n\r\n")
            append(installId.trim()).append("\r\n")
            if (cid.isNotBlank()) {
                append("--").append(boundary).append("\r\n")
                append("Content-Disposition: form-data; name=\"cid\"\r\n\r\n")
                append(cid.trim()).append("\r\n")
            }
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"caption\"\r\n\r\n")
            append(caption.take(2000)).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"file\"; filename=\"")
            append(safeName).append("\"\r\n")
            append("Content-Type: ").append(safeMime).append("\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val closing = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val conn = (URL("$endpoint/support/attachment").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 120_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setFixedLengthStreamingMode(preamble.size.toLong() + file.length() + closing.size)
        }
        try {
            conn.outputStream.use { out ->
                out.write(preamble)
                FileInputStream(file).use { it.copyTo(out, 64 * 1024) }
                out.write(closing)
            }
            val stream = if (conn.responseCode < 400) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            runCatching {
                val o = JSONObject(body)
                if (o.optBoolean("ok", false)) SupportSendResult.Ok
                else {
                    val error = o.optString("error")
                    if (error == "internal") SupportSendResult.Unreachable
                    else supportErrorResult(error)
                }
            }.getOrElse { SupportSendResult.Unreachable }
        } catch (_: Exception) {
            SupportSendResult.Unreachable
        } finally {
            conn.disconnect()
        }
    }

    suspend fun supportFile(
        server: Server,
        installId: String,
        id: String
    ): Pair<String, ByteArray>? = withContext(Dispatchers.IO) {
        val endpoint = payEndpoint(server) ?: return@withContext null
        val query = URLEncoder.encode(installId.trim(), Charsets.UTF_8.name())
        val fileId = URLEncoder.encode(id.trim(), Charsets.UTF_8.name())
        val conn = (URL("$endpoint/support/file?install_id=$query&id=$fileId").openConnection() as HttpURLConnection)
            .apply {
                connectTimeout = 15_000
                readTimeout = 120_000
                requestMethod = "GET"
            }
        try {
            if (conn.responseCode != 200) return@withContext null
            val mime = conn.contentType?.substringBefore(';')?.trim()
                ?.takeIf { it.isNotBlank() && it.none { c -> c.isISOControl() } }
                ?: "application/octet-stream"
            val bytes = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > SupportAttachmentStore.MAX_BYTES) return@use null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            } ?: return@withContext null
            if (bytes.isEmpty()) return@withContext null
            if (mime.startsWith("application/json", ignoreCase = true)) return@withContext null
            mime to bytes
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** Чат поддержки по install_id. null = статусд недоступен (не сбрасываем локальный список). */
    suspend fun supportChat(server: Server, installId: String): List<SupportMessage>? =
        withContext(Dispatchers.IO) {
            val endpoint = payEndpoint(server) ?: return@withContext null
            val query = URLEncoder.encode(installId.trim(), Charsets.UTF_8.name())
            val (code, body) = payRequest(endpoint, "support/chat?install_id=$query", "GET", null)
                ?: return@withContext null
            if (code != 200) return@withContext null
            runCatching { parseSupportChat(body) }.getOrNull()
        }

    companion object {
        internal fun supportErrorResult(error: String): SupportSendResult = when (error) {
            "rate_limited" -> SupportSendResult.RateLimited
            "too_long" -> SupportSendResult.TooLong
            "too_large" -> SupportSendResult.TooLarge
            "bad_type" -> SupportSendResult.BadType
            "quota_exceeded" -> SupportSendResult.QuotaExceeded
            else -> SupportSendResult.BadInput
        }

        internal fun parseSupportChat(body: String): List<SupportMessage> {
            val o = JSONObject(body)
            if (!o.optBoolean("ok", false)) return emptyList()
            val arr = o.optJSONArray("messages") ?: JSONArray()
            return buildList {
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val attachment = runCatching { m.optJSONObject("attachment") }
                        .getOrNull()
                        ?.let { a ->
                            val id = a.optString("id")
                            if (id.isBlank()) null else SupportAttachment(
                                id = id,
                                name = a.optString("name"),
                                mime = a.optString("mime"),
                                size = a.optLong("size", 0L)
                            )
                        }
                    add(
                        SupportMessage(
                            t = m.optLong("t", 0L),
                            from = m.optString("from", "user"),
                            text = m.optString("text", ""),
                            attachment = attachment
                        )
                    )
                }
            }
        }

        internal fun sanitizeHeader(value: String, max: Int, fallback: String): String =
            value.map { c -> if (c.isISOControl() || c == '"') '_' else c }
                .joinToString("")
                .take(max)
                .trim()
                .ifBlank { fallback }

        /**
         * Host/port из serverAddress: "1.2.3.4", "1.2.3.4:56000", "[::1]:56000".
         * Порт туннеля не нужен - статус живёт на отдельном порту сервера.
         */
        internal fun hostOf(address: String): String {
            var a = address.trim()
            if (a.startsWith("[") && a.contains(']')) return a.substringAfter('[').substringBefore(']')
            val colon = a.lastIndexOf(':')
            if (colon > 0 && a.substring(colon + 1).toIntOrNull() != null) {
                a = a.substring(0, colon)
            }
            return a
        }

        /**
         * Effective statusd port: explicit from the link (sp), else server default
         * «core port + 1» from the peer address (server-control 56-statusd.sh).
         * Covers records imported before sp existed in links - no re-import needed.
         * An unreachable statusd silently returns null, UI stays on the link snapshot.
         */
        internal fun effectiveStatusPort(statusPort: Int, address: String): Int {
            if (statusPort > 0) return statusPort.coerceIn(0, 65535)
            val a = address.trim()
            // "[::1]:56000" -> tail ":56000"; "1.2.3.4:56256" -> whole address.
            val tail = if (a.contains(']')) a.substringAfterLast(']') else a
            val peerPort = tail.substringAfterLast(':').toIntOrNull() ?: return 0
            return (peerPort + 1).coerceIn(0, 65535)
        }
    }
}