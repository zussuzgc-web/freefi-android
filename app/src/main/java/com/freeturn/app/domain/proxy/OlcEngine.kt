package com.freeturn.app.domain.proxy

import com.freeturn.core.mobile.Mobile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Управление вторым сетевым стеком (olcrtc). Первый (VK) живёт в [ProxyEngine]
 * и не затрагивается. Сериализация вызовов - на стороне ProxyService.
 */
class OlcEngine {

    val state: String get() = try { Mobile.olcState() } catch (_: Throwable) { "idle" }

    val isRunning: Boolean get() = state == "running"

    /** Старт ещё идёт: останавливать и поднимать заново нельзя, пока не вернётся вызов ядра. */
    val isBusy: Boolean get() = state == "running" || state == "starting"

    suspend fun start(configJson: String, tunFd: Int, protector: SocketProtector?) =
        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            if (protector != null) {
                Mobile.setOlcProtect(com.freeturn.core.mobile.OlcProtector { fd -> protector.protect(fd.toInt()) })
            }
            Mobile.startOlcTunnel(configJson, tunFd.toLong())
        }

    suspend fun stop() = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
        stopNow()
    }

    /** Синхронный вариант для onDestroy: scope сервиса уже может быть отменён. */
    fun stopNow() {
        runCatching { Mobile.stopOlcTunnel() }
    }
}
