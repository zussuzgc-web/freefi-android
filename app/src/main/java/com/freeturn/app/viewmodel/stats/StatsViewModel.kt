package com.freeturn.app.viewmodel.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.net.TrafficStats
import android.os.Process
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.domain.stats.StatsCollector
import com.freeturn.app.domain.stats.StatsPeriod
import com.freeturn.app.domain.stats.StatsStore
import com.freeturn.app.domain.stats.StatsView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.time.ZoneId

data class StatsUiState(
    val period: StatsPeriod = StatsPeriod.DAY,
    val view: StatsView? = null,
    val loading: Boolean = true
)

/**
 * Статистика VPN: локальные часовые корзины [StatsStore]. Обновление по версии
 * данных (сборщик бампит её на каждом тике) + лёгкий 30-секундный refresh.
 */
class StatsViewModel(
    private val prefs: AppPreferences
) : ViewModel() {

    private val _state = MutableStateFlow(StatsUiState())
    val state: StateFlow<StatsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            StatsStore.version.collect { refresh() }
        }
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                refresh()
            }
        }
    }

    fun setPeriod(period: StatsPeriod) {
        _state.value = _state.value.copy(period = period)
        refresh(period)
    }

    fun refresh(period: StatsPeriod = _state.value.period) {
        viewModelScope.launch {
            // Чтение buckets.json может быть заметным - только не на Main.
            val view = withContext(Dispatchers.IO) {
                StatsStore.snapshot(ZoneId.systemDefault(), period)
            }
            _state.value = _state.value.copy(view = view, loading = false, period = period)
        }
    }

    /** «Очистить»: обнуляет данные; базы счётчиков поднимаются на текущие значения. */
    fun clear() {
        viewModelScope.launch {
            val uid = Process.myUid()
            // Сборщик не гасим: при включённом VPN он продолжает писать уже
            // «чистые» счётчики (clear сам поднимает базы, дельты не врут).
            StatsStore.clear(
                if (TrafficStats.getUidRxBytes(uid) >= 0) TrafficStats.getUidRxBytes(uid) else 0L,
                if (TrafficStats.getUidTxBytes(uid) >= 0) TrafficStats.getUidTxBytes(uid) else 0L
            )
            refresh(_state.value.period)
        }
    }
}
