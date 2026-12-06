package com.freeturn.app.domain.support

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * «Приложение на экране»: считает старт/стоп активити (App.onCreate
 * регистрирует колбэки). Фоновым поллерам (непрочитанные админ-чата по SSH)
 * хватает этой частоты - в фоне SSH-опрос не греет батарею.
 */
object AppForeground {
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    fun onActivityStarted() {
        _visible.value = true
    }

    fun onActivityStopped() {
        _visible.value = false
    }
}
