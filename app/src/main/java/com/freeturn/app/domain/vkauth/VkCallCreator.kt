package com.freeturn.app.domain.vkauth

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class VkCallCreator {

    private var lastAttemptAt = 0L

    suspend fun create(token: String): Result<String> = withContext(Dispatchers.IO) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAttemptAt < COOLDOWN_MS) {
            return@withContext Result.failure(IllegalStateException("cooldown"))
        }
        lastAttemptAt = now
        request(token)
    }

    private fun request(token: String): Result<String> {
        return try {
            val conn = URL(CALLS_START_URL).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.doOutput = true
            try {
                val body = "access_token=${URLEncoder.encode(token, "UTF-8")}&v=$API_VERSION"
                conn.setFixedLengthStreamingMode(body.toByteArray().size)
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write(body.toByteArray()) }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                val json = stream?.bufferedReader()?.readText().orEmpty()
                val response = JSONObject(json).optJSONObject("response")
                val link = response?.optString("join_link").orEmpty().trim()
                if (link.isBlank()) Result.failure(IllegalStateException("no_join_link"))
                else Result.success(link)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        const val CALLS_OPEN_URL = "https://vk.ru/call"
        private const val CALLS_START_URL = "https://api.vk.ru/method/calls.start"
        private const val API_VERSION = "5.131"
        private const val TIMEOUT_MS = 10_000
        private const val COOLDOWN_MS = 60_000L
    }
}
