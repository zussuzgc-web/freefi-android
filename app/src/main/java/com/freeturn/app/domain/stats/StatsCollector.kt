package com.freeturn.app.domain.stats

import android.content.Context
import android.net.TrafficStats
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.freeturn.app.domain.proxy.ProxyStore
import java.util.concurrent.atomic.AtomicReference

/**
 * Сборщик статистики. Никаких своих процессов/сервисов и wake-lock'ов:
 * корутина тикает только пока жива сессия VPN (сервис всё равно работает -
 * подключение потребляет радио и так), паузы между тиками - обычный delay,
 * Doze их сам приостанавливает. Записи на диск - редкие flush'и.
 *
 * Источник счётчиков: per-UID TrafficStats для uid процессаприложения; VPN-служба
 * живёт в том же процессе, поэтому счётчик покрывает и пред-канал, и
 * шифрованный tunnel-транспорт. После ребута счётчики сбрасываются - дельта
 * принимается как новая база (StatsStore).
 */
object StatsCollector {

    /** Период тика: минута - достаточная детализация для часовых корзин. */
    private const val TICK_MS = 60_000L
    /** Насколько часто сливать pending на диск во время работы. */
    private const val FLUSH_EVERY_TICKS = 2

    private val mutex = Mutex()
    private val jobRef = AtomicReference<Job?>(null)
    private val startMutex = Mutex()

    /** Запуск (идемпотентный). */
    suspend fun start(context: Context) {
        StatsStore.init(context)
        ProxyStore.log("Stats: сборщик статистики запускается")
        startMutex.withLock {
            if (jobRef.get()?.isActive == true) return
            val uid = Process.myUid()
            // База на момент старта: всё, что уже посчитано процессом до старта,
            // не относим к текущей сессии.
            var lastRx = 0L
            var lastTx = 0L
            var lastBaseApplied = false
            var ticks = 0
            val j = CoroutineScope(Dispatchers.IO).launch {
                while (isActive) {
                    delay(TICK_MS)
                    if (ticks == 0) ProxyStore.log("Stats: первый тик")
                    val remoteRx = nonzero(TrafficStats.getUidRxBytes(uid))
                    val remoteTx = nonzero(TrafficStats.getUidTxBytes(uid))
                    val rx = remoteRx
                    val tx = remoteTx

                    val dRx = if (!lastBaseApplied) { lastBaseApplied = true; 0L }
                        else if (rx >= lastRx) rx - lastRx else rx // счётчики сброшены - берём как есть
                    val dTx = if (!lastBaseApplied) { lastBaseApplied = true; 0L }
                        else if (tx >= lastTx) tx - lastTx else tx
                    if (ticks == 0) {
                        ProxyStore.log("Stats: тик counters rx=$rx tx=$tx")
                    }

                    lastRx = rx; lastTx = tx
                    ticks++
                    // Android двоит счётчики VPN-приложения: каждый байт проходит и
                    // через tun-интерфейс, и наружу шифрованным пакетом. Поэтому
                    // реальный объём - половина; разброс мелкий (заголовки).
                    StatsStore.record(System.currentTimeMillis() / 1000, dRx / 2, dTx / 2, TICK_MS / 1000)
                    if (ticks == 1) ProxyStore.log("Stats: record ok (первая запись)")
                    if (ticks % FLUSH_EVERY_TICKS == 0) {
                        StatsStore.flush()
                        if (ticks == FLUSH_EVERY_TICKS) {
                            val f = ProxyStore.statsDiag?.invoke()
                            ProxyStore.log("Stats: flush ok; файл=" + (f ?: "нет"))
                        }
                        StatsStore.updateBase(remoteRx, remoteTx)
                    }
                }
            }
            jobRef.set(j)
        }
    }

    /** Останов (итоговая запись секунд + синхронный flush: после него никакие
     * данные периода не остаются только в памяти). */
    fun stop() {
        val j = jobRef.getAndSet(null) ?: return
        j.cancel()
        runCatching {
            kotlinx.coroutines.runBlocking { StatsStore.flush() }
        }
    }

    /** Финальная очистка по кнопке: обнуляет и базы счётчиков. */
    suspend fun clear() {
        stop()
        val uid = Process.myUid()
        StatsStore.clear(nonzero(TrafficStats.getUidRxBytes(uid)), nonzero(TrafficStats.getUidTxBytes(uid)))
    }

    private fun nonzero(v: Long): Long = if (v >= 0) v else 0L
}
