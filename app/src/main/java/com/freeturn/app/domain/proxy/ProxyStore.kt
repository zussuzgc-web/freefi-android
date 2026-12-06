package com.freeturn.app.domain.proxy

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Состояние прокси между сервисом (пишет) и UI (читает). Process-global object:
 * сервис живёт вне графа DI, а состояние переживает его пересоздание.
 */
object ProxyStore {

    private const val MAX_LOG_LINES = 200
    private const val LOG_FLUSH_MS = 120L
    private const val ERROR_RESET_MS = 4_000L

    /** Диагностика статистики: есть ли файл buckets после flush и его размер. */
    var statsDiag: (() -> String?)? = null

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val _status = MutableStateFlow(ProxyStatus())
    val status: StateFlow<ProxyStatus> = _status.asStateFlow()

    /**
     * Тихие переподключения ядра смену фазы не эмитят, а UI о них знать должен
     * (случайный фон). Счётчик растёт на каждый реальный reconnect.
     */
    private val reconnectCounter = AtomicLong(0)
    private val _reconnectSeq = MutableStateFlow(0L)
    val reconnectSeq: StateFlow<Long> = _reconnectSeq.asStateFlow()

    fun noteReconnect() {
        _reconnectSeq.value = reconnectCounter.incrementAndGet()
    }

    /**
     * Подключению нужен вход в ВК (нет токена или ядро вернуло AUTH_EXPIRED):
     * ставится из ProxyViewModel/сервиса, снимает диалог входа.
     */
    private val _vkLoginNeeded = MutableStateFlow(false)
    val vkLoginNeeded: StateFlow<Boolean> = _vkLoginNeeded.asStateFlow()

    fun setVkLoginNeeded(needed: Boolean) {
        _vkLoginNeeded.value = needed
    }

    /**
     * Браузер открыт ради токена ВК: сервису автонажатия можно жать
     * «Продолжить как <Имя>». Ставится сервисом перед открытием браузера,
     * снимается, когда токен вернулся (ProxyViewModel.onVkLogin). Без флага
     * служба автонажатия мертва - никаких чужих кнопок она не трогает.
     */
    private val _vkAutoClick = MutableStateFlow(false)
    val vkAutoClick: StateFlow<Boolean> = _vkAutoClick.asStateFlow()

    fun setVkAutoClick(active: Boolean) {
        _vkAutoClick.value = active
    }

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val logSeq = AtomicLong(0)
    private val logBuffer = ArrayDeque<LogEntry>()
    private val flushScheduled = AtomicBoolean(false)
    // Пишется из UI, читается из горутин Go.
    @Volatile private var logsEnabled = true
    // Ставится один раз на старте процесса; store живёт вне графа DI.
    @Volatile private var file: LogFile? = null
    private val captchaSeq = AtomicLong(0)
    // Поколение показанной ошибки: таймер гасит только свою. Ошибки приходят из горутин
    // Go, сервиса и UI - хранить Job и отменять его было гонкой, а ошибку от ядра,
    // пришедшую следом за fail(), чужой таймер сбрасывал досрочно.
    private val errorSeq = AtomicLong(0)

    /** Команда старта принята: кнопка реагирует до того, как поднимется сервис. */
    fun starting() {
        errorSeq.incrementAndGet()
        _status.value = ProxyStatus(phase = ProxyPhase.Starting)
    }

    fun idle() {
        errorSeq.incrementAndGet()
        _status.value = ProxyStatus()
    }

    /** Сервис доломан. Ошибку не затираем - её ещё показывает кнопка. */
    fun finish() {
        if (_status.value.phase != ProxyPhase.Error) idle()
    }

    /**
     * Сессия не состоялась. Ошибка сама гаснет - иначе кнопка залипает в красном.
     * Исключение - ошибка ссылки на звонок ВК: она не гаснет, пока пользователь
     * не вставит ссылку (иначе кнопка «Вставить ссылку» исчезает через пару секунд,
     * а без неё из этой ошибки выхода нет).
     */
    fun fail(message: String) {
        val generation = errorSeq.incrementAndGet()
        val status = ProxyStatus(phase = ProxyPhase.Error, error = message)
        _status.value = status
        if (status.linkError) return
        scope.launch {
            delay(ERROR_RESET_MS)
            // Своё поколение: за 4 секунды состояние могла сменить и новая ошибка,
            // и ядро - гасить чужое нельзя.
            if (errorSeq.get() == generation && _status.value.phase == ProxyPhase.Error) idle()
        }
    }

    /** Фаза от ядра. Момент подключения ставится один раз - рестарт его не сбивает. */
    fun setPhase(phase: ProxyPhase, active: Int, total: Int, error: String = "") {
        // Ошибка от ядра - своё поколение: висящий таймер прошлого fail() её не снимет.
        if (phase == ProxyPhase.Error) errorSeq.incrementAndGet()
        _status.update {
            val connected = if (phase == ProxyPhase.Connected) {
                it.connectedSince ?: SystemClock.elapsedRealtime()
            } else {
                it.connectedSince
            }
            val captchaUrl = if (phase == ProxyPhase.Error) "" else it.captchaUrl
            // Подключились - квотное сообщение устарело: каналы поднялись.
            val quotaStuck = if (phase == ProxyPhase.Connected) false else it.quotaStuck
            it.copy(
                phase = phase,
                active = active,
                total = total,
                error = error,
                connectedSince = connected,
                captchaUrl = captchaUrl,
                quotaStuck = quotaStuck
            )
        }
    }

    /** Экран ушёл - опрос метрик встал, и замершие скорости показывать нечестно. */
    fun clearRates() {
        _status.update { it.copy(rxRate = 0, txRate = 0) }
    }

    fun setMetrics(active: Int, total: Int, rxRate: Long, txRate: Long, tunnelUp: Boolean) {
        _status.update {
            it.copy(active = active, total = total, rxRate = rxRate, txRate = txRate, tunnelUp = tunnelUp)
        }
    }

    /** Пустой [url] - капча снята. Фазу ведёт ядро, здесь только адрес окна. */
    fun setCaptcha(url: String) {
        _status.update {
            if (url.isBlank()) it.copy(captchaUrl = "")
            else it.copy(captchaUrl = url, captchaId = captchaSeq.incrementAndGet())
        }
    }

    fun setLogsEnabled(enabled: Boolean) {
        logsEnabled = enabled
    }

    fun attachFile(logFile: LogFile) {
        file = logFile
    }

    /** Собирает лог в [target] для отправки; false - писать было нечего. */
    suspend fun exportLogFile(target: java.io.File): Boolean = file?.export(target) ?: false

    fun log(message: String, level: LogLevel = LogLevel.Event) {
        // Файл ведём всегда: он нужен ровно тогда, когда экран логов был выключен, а
        // разбирать отвал уже поздно. Флаг гасит только вывод в UI.
        file?.append(message, level)
        // До гейта logsEnabled: ядро честно сообщает о квоте TURN VK (486) даже при
        // выключенном экране логов, а UI обязан показать причину вместо «Подключение…».
        if (message.contains("Allocation Quota", ignoreCase = true)) {
            _status.update { it.copy(quotaStuck = true) }
        }
        if (!logsEnabled) return
        val entry = LogEntry(logSeq.getAndIncrement(), message, level)
        synchronized(logBuffer) {
            logBuffer.addLast(entry)
            while (logBuffer.size > MAX_LOG_LINES) logBuffer.removeFirst()
        }
        scheduleFlush()
    }

    /** Только экран: файл ведёт историю через рестарты, ради которой он и заведён. */
    fun clearLogs() {
        synchronized(logBuffer) { logBuffer.clear() }
        _logs.value = emptyList()
    }

    /** Явное действие пользователя - единственное, что стирает файл. */
    fun clearLogFile() {
        clearLogs()
        file?.clear()
    }

    /**
     * Ядро сыплет строками пачками из своих горутин: публикуем срез не чаще
     * [LOG_FLUSH_MS]. Флаг снимается до публикации - строка следом закажет новый флаш.
     */
    private fun scheduleFlush() {
        if (!flushScheduled.compareAndSet(false, true)) return
        scope.launch {
            delay(LOG_FLUSH_MS)
            flushScheduled.set(false)
            _logs.value = synchronized(logBuffer) { logBuffer.toList() }
        }
    }
}
