package com.freeturn.app.domain.stats

import android.content.Context
import com.freeturn.app.domain.proxy.ProxyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Локальная статистика VPN: часовые корзины (rx/tx/активные секунды) в каталоге
 * приложения. Данные никогда не покидают устройство. Пишется атомарно
 * (tmp + rename), записи редкие (только flush), старше ~13 месяцев обрезается.
 */

@Serializable
data class StatsBucket(
    /** Начало часа в epoch-секундах (UTC). */
    val hour: Long,
    val rx: Long,
    val tx: Long,
    /** Активных секунд туннеля внутри часа. */
    val seconds: Long
)

@Serializable
private data class StatsBucketsFile(val buckets: List<StatsBucket> = emptyList())

@Serializable
private data class StatsCountersState(val lastRx: Long = 0L, val lastTx: Long = 0L)

enum class StatsPeriod(val label: String) {
    DAY("День"), WEEK("Неделя"), MONTH("Месяц"), YEAR("Год")
}

@Serializable
data class StatsPoint(
    /** Для года - 1-е число месяца (epoch-секунды, UTC), иначе - начало точки. */
    val epoch: Long,
    val rx: Long,
    val tx: Long,
    val seconds: Long,
    val label: String
)

data class StatsView(
    val period: StatsPeriod,
    val points: List<StatsPoint>,
    /** Сумма за весь период по реальным корзинам. */
    val rxTotal: Long,
    val txTotal: Long,
    val secondsTotal: Long
)

object StatsStore {

    private const val KEEP_DAYS = 400
    private const val HOUR = 3600L
    private val DAY = 86400L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    // Неслитые дельты живого сеанса туннеля: hour -> [rx, tx, seconds].
    // Сливаются в buckets.json только на flush - редкие записи на диск.
    private val pending = HashMap<Long, LongArray>()
    @Volatile private var lastRx = 0L
    @Volatile private var lastTx = 0L

    private val _version = MutableStateFlow(0)
    /** Растёт на любое изменение данных - экран статистики перечитывает snapshot. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private var bucketsFile: File? = null
    private var stateFile: File? = null
    private val initialized = AtomicBoolean(false)

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val dir = File(context.applicationContext.filesDir, "stats")
        dir.mkdirs()
        bucketsFile = File(dir, "buckets.json")
        stateFile = File(dir, "counters.json")
        ProxyStore.statsDiag = {
            if (bucketsFile?.isFile == true) bucketsFile!!.absolutePath + " (" + bucketsFile!!.length() + ")" else null
        }
        scope.launch {
            val st = readJson<StatsCountersState>(stateFile)
            if (st != null) {
                mutex.withLock { lastRx = st.lastRx; lastTx = st.lastTx }
            }
        }
    }

    /**
     * Дельта тика сборщика. Отрицательная дельта (ребут оборудования, счётчики
     * обнулились) принимается как новая база без удержания в статистику.
     * @param seconds	фактическое время тика в активном состоянии.
     */
    suspend fun record(atEpochSec: Long, rxDelta: Long, txDelta: Long, seconds: Long) {
        mutex.withLock {
            if (rxDelta > 0 || txDelta > 0) {
                val hour = atEpochSec / HOUR * HOUR
                val cell = pending.getOrPut(hour) { longArrayOf(0L, 0L, 0L) }
                cell[0] += maxOf(0L, rxDelta)
                cell[1] += maxOf(0L, txDelta)
            }
            if (seconds > 0) {
                val hour = atEpochSec / HOUR * HOUR
                val cell = pending.getOrPut(hour) { longArrayOf(0L, 0L, 0L) }
                cell[2] += seconds
            }
            writeStateLocked()
        }
        bump()
    }

    /** Снимок данных БЕЗ мутации хранилища: файл + pending читаются по-копии. */
    suspend fun snapshot(zone: ZoneId, period: StatsPeriod): StatsView = mutex.withLock {
        val cur: List<StatsBucket> = mergedReadOnlyLocked()
        val now = ZonedDateTime.now(zone)
        val fromEpoch: Long
        val pointCount: Int
        when (period) {
            StatsPeriod.DAY -> {
                fromEpoch = now.toLocalDate().atStartOfDay(zone).toInstant().epochSecond
                pointCount = 24
            }
            StatsPeriod.WEEK -> {
                fromEpoch = now.toLocalDate().minusDays(6).atStartOfDay(zone).toInstant().epochSecond
                pointCount = 7
            }
            StatsPeriod.MONTH -> {
                fromEpoch = now.toLocalDate().minusDays(29).atStartOfDay(zone).toInstant().epochSecond
                pointCount = 30
            }
            StatsPeriod.YEAR -> {
                // Год показываем от января до декабря текущего года.
                fromEpoch = now.toLocalDate().withDayOfYear(1).atStartOfDay(zone).toInstant().epochSecond
                pointCount = 12
            }
        }

        // Агрегация корзин в точки (день: по часу; нед/мес: по локальным суткам; год: по месяцу).
        val pointKey = HashMap<Long, LongArray>()
        for (b in cur) {
            if (b.hour < fromEpoch) continue
            val start = Instant.ofEpochSecond(b.hour).atZone(zone)
            val key = when (period) {
                StatsPeriod.DAY -> b.hour
                StatsPeriod.WEEK, StatsPeriod.MONTH ->
                    start.toLocalDate().atStartOfDay(zone).toInstant().epochSecond
                StatsPeriod.YEAR ->
                    start.toLocalDate().withDayOfMonth(1).atStartOfDay(zone)
                        .toInstant().epochSecond
            }
            val e = pointKey.getOrPut(key) { longArrayOf(0L, 0L, 0L) }
            e[0] += b.rx; e[1] += b.tx; e[2] += b.seconds
        }

        val points = ArrayList<StatsPoint>(pointCount)
        for (i in 0 until pointCount) {
            val epoch: Long
            val label: String
            val hourStart: Long
            when (period) {
                StatsPeriod.DAY -> {
                    epoch = fromEpoch + i * HOUR
                    hourStart = epoch
                    label = String.format(Locale.ROOT, "%02d", Instant.ofEpochSecond(epoch).atZone(zone).hour)
                }
                StatsPeriod.WEEK -> {
                    val z = Instant.ofEpochSecond(fromEpoch).atZone(zone).toLocalDate()
                        .plusDays(i.toLong()).atStartOfDay(zone)
                    epoch = z.toInstant().epochSecond
                    hourStart = epoch
                    // Подписи оси - короткие дни недели (Пн, Вт...).
                    label = z.format(shortWeekday()).uppercase()
                }
                StatsPeriod.MONTH -> {
                    val z = Instant.ofEpochSecond(fromEpoch).atZone(zone).toLocalDate()
                        .plusDays(i.toLong()).atStartOfDay(zone)
                    epoch = z.toInstant().epochSecond
                    hourStart = epoch
                    // Числа месяца без ведущего нуля.
                    label = z.dayOfMonth.toString()
                }
                StatsPeriod.YEAR -> {
                    val z = Instant.ofEpochSecond(fromEpoch).atZone(zone).toLocalDate()
                        .plusMonths(i.toLong()).atStartOfDay(zone)
                    epoch = z.toInstant().epochSecond
                    hourStart = epoch
                    // Короткие названия месяцев (помещаются стабильно). Январь - слева.
                    label = z.format(shortMonth())
                }
            }
            val e = pointKey[hourStart] ?: longArrayOf(0L, 0L, 0L)
            points.add(StatsPoint(epoch, e[0], e[1], e[2], label))
        }

        var rxSum = 0L; var txSum = 0L; var secSum = 0L
        for (b in cur) {
            if (b.hour < fromEpoch) continue
            rxSum += b.rx; txSum += b.tx; secSum += b.seconds
        }
        StatsView(period, points, rxSum, txSum, secSum)
    }

    /** Сливает pending в buckets.json атомарно, чистит старое. */
    suspend fun flush() {
        mutex.withLock {
            if (pending.isEmpty()) return@withLock
            val file = bucketsFile ?: return@withLock
            val flat = mergePendingLocked()
            val cutoff = System.currentTimeMillis() / 1000 - KEEP_DAYS.toLong() * DAY
            val kept = flat.filter { it.hour >= cutoff }.sortedBy { it.hour }
            writeJson(file, StatsBucketsFile(kept))
        }
        bump()
    }

    /** Очистка кнопкой: счётчики базы ставятся в текущие значения (не роняются). */
    suspend fun clear(currentRx: Long, currentTx: Long) {
        mutex.withLock {
            pending.clear()
            bucketsFile?.takeIf { it.isFile }?.delete()
            stateFile?.takeIf { it.isFile }?.delete()
            lastRx = currentRx; lastTx = currentTx
            writeStateLocked()
        }
        bump()
    }

    /** Текущий «остаток» счётчиков канала после flush/clear. */
    fun currentBase(): Pair<Long, Long> = lastRx to lastTx

    /** Обновляет базу после flush (вызывается сборщиком). */
    suspend fun updateBase(rx: Long, tx: Long) {
        mutex.withLock { lastRx = rx; lastTx = tx; writeStateLocked() }
    }

    // ---- внутреннее ----

    /** Read-only слияние файла и pending (без записи на диск и без очистки).
     * Исправляет баг двойного сложения: раньше snapshot складывал файл + результат
     * записи pending в файл - периоды считались дважды, «время 21 мин → 12». */
    private fun mergedReadOnlyLocked(): List<StatsBucket> {
        val cur = readJson<StatsBucketsFile>(bucketsFile)?.buckets ?: emptyList()
        if (pending.isEmpty()) return cur
        val map = HashMap<Long, LongArray>()
        for (b in cur) {
            val e = map.getOrPut(b.hour) { longArrayOf(0L, 0L, 0L) }
            e[0] += b.rx; e[1] += b.tx; e[2] += b.seconds
        }
        for ((hour, cell) in pending) {
            val e = map.getOrPut(hour) { longArrayOf(0L, 0L, 0L) }
            e[0] += cell[0]; e[1] += cell[1]; e[2] += cell[2]
        }
        return map.entries.asSequence().sortedBy { it.key }
            .map { StatsBucket(it.key, it.value[0], it.value[1], it.value[2]) }
            .toList()
    }

    /** CSV: период (точки) в текст. Разделитель ';' - Excel-дружелюбный. */
    suspend fun csv(zone: ZoneId, period: StatsPeriod): String {
        val view = snapshot(zone, period)
        val sb = StringBuilder()
        sb.append("Метка;Получено Б;Отправлено Б;Секунд VPN\n")
        for (p in view.points) {
            sb.append(p.label).append(';').append(p.rx).append(';').append(p.tx)
                .append(';').append(p.seconds).append('\n')
        }
        return sb.toString()
    }

    private fun mergePendingLocked(): List<StatsBucket> {
        if (pending.isEmpty()) return emptyList()
        val cur = readJson<StatsBucketsFile>(bucketsFile)?.buckets ?: emptyList()
        val map = HashMap<Long, LongArray>()
        for (b in cur) {
            val e = map.getOrPut(b.hour) { longArrayOf(0L, 0L, 0L) }
            e[0] += b.rx; e[1] += b.tx; e[2] += b.seconds
        }
        for ((hour, cell) in pending) {
            val e = map.getOrPut(hour) { longArrayOf(0L, 0L, 0L) }
            e[0] += cell[0]; e[1] += cell[1]; e[2] += cell[2]
        }
        pending.clear()
        val cutoff = System.currentTimeMillis() / 1000 - KEEP_DAYS.toLong() * DAY
        val list = map.entries.asSequence()
            .filter { it.key >= cutoff }
            .sortedBy { it.key }
            .map { StatsBucket(it.key, it.value[0], it.value[1], it.value[2]) }
            .toList()
        bucketsFile?.let { writeJson(it, StatsBucketsFile(list)) }
        return list
    }

    private fun writeStateLocked() {
        val f = stateFile ?: return
        runCatching { writeJson(f, StatsCountersState(lastRx, lastTx)) }
            .onFailure { _version.value = _version.value }
    }

    private fun bump() {
        _version.value = _version.value + 1
    }

    private inline fun <reified T> readJson(file: File?): T? = runCatching {
        if (file == null || !file.isFile) return@runCatching null
        json.decodeFromString<T>(file.readText())
    }.getOrNull()

    private fun shortMonth() = DateTimeFormatter.ofPattern("LLL", Locale("ru"))

    private fun shortWeekday() = DateTimeFormatter.ofPattern("EEE", Locale("ru"))

    private inline fun <reified T> writeJson(file: File, value: T) {
        val tmp = File(file.parentFile, "." + file.name + ".tmp")
        try {
            tmp.writeText(json.encodeToString(value))
            if (file.isFile) file.delete()
            val ok = tmp.renameTo(file)
            if (!ok) {
                if (tmp.isFile) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                    ProxyStore.log("Stats: rename не удалось, fallback прямой записью")
                } else {
                    ProxyStore.log("Stats: файл пропал при переименовании")
                }
            }
        } catch (e: Throwable) {
            ProxyStore.log("Stats: ошибка записи ${file.absolutePath}: ${e.message}")
        }
    }
}
