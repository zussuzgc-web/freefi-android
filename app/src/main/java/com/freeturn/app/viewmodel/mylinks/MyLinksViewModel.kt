package com.freeturn.app.viewmodel.mylinks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.domain.share.MyHosts
import com.freeturn.app.domain.share.MyLink
import com.freeturn.app.domain.share.MyLinksApi
import com.freeturn.app.domain.share.MyLinksResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

enum class MyLinksError { Unreachable, RateLimited }

data class MyLinksState(
    val loading: Boolean = true,
    val links: List<MyLink> = emptyList(),
    val error: MyLinksError? = null
)

/**
 * «Мои ссылки»: список закреплённых за ВК-аккаунтом ссылок со всех хостов
 * MyHosts. Хост, недоступный напрямую (или с rate limit), дотягивается через
 * прокси-ручку соседнего хоста. Повтор в списке (одна ссылка на двух хостах)
 * схлопывается по cid.
 */
class MyLinksViewModel(
    private val prefs: AppPreferences,
    private val api: MyLinksApi
) : ViewModel() {

    private val _state = MutableStateFlow(MyLinksState())
    val state = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = MyLinksState(loading = true)
            val vkId = prefs.vkUserId()?.trim()?.takeIf { it.isNotBlank() }
            if (vkId == null) {
                _state.value = MyLinksState(loading = false)
                return@launch
            }
            val hosts = MyHosts.hosts()
            val results = coroutineScope {
                hosts.map { host ->
                    async { loadHost(api, host, vkId, hosts) }
                }.awaitAll()
            }
            val ok = results.filterIsInstance<MyLinksResult.Ok>()
            _state.value = when {
                ok.isNotEmpty() -> MyLinksState(
                    loading = false,
                    links = ok.flatMap { it.links }.distinctBy { it.cid }
                )
                results.any { it is MyLinksResult.RateLimited } ->
                    MyLinksState(loading = false, error = MyLinksError.RateLimited)
                else -> MyLinksState(loading = false, error = MyLinksError.Unreachable)
            }
        }
    }

    companion object {
        internal suspend fun loadHost(
            api: MyLinksApi,
            host: String,
            vkId: String,
            hosts: List<String>
        ): MyLinksResult {
            val direct = runCatching { api.myLinks(host, vkId) }
                .getOrDefault(MyLinksResult.Unreachable)
            if (direct is MyLinksResult.Ok) return direct
            val viaPeer = hosts.filter { it != host }.map { peer ->
                runCatching { api.myLinks(peer, vkId, peer = true) }
                    .getOrDefault(MyLinksResult.Unreachable)
            }
            return viaPeer.firstOrNull { it !is MyLinksResult.Unreachable } ?: direct
        }
    }
}
