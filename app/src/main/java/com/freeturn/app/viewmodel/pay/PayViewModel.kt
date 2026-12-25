package com.freeturn.app.viewmodel.pay

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.config.KcpProfile
import com.freeturn.app.data.config.ObfProfile
import com.freeturn.app.data.config.ProxyMode
import com.freeturn.app.data.config.SshConfig
import com.freeturn.app.data.config.TunnelTransport
import com.freeturn.app.data.server.Server
import com.freeturn.app.data.server.ServerOpts
import com.freeturn.app.data.server.ServersSnapshot
import com.freeturn.app.data.share.FreeturnLink
import com.freeturn.app.domain.share.CreateOrderResult
import com.freeturn.app.domain.share.LinkImportBus
import com.freeturn.app.domain.share.PayHosts
import com.freeturn.app.domain.share.PayOrderState
import com.freeturn.app.domain.share.PayPlans
import com.freeturn.app.domain.share.StatusRelays
import com.freeturn.app.domain.share.StatusdClient
import com.freeturn.app.domain.share.SubscriptionSyncer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class PayErrorReason { SERVER_UNREACHABLE, UNKNOWN_CID, RATE_LIMITED, SERVER_NOT_CONFIGURED, NO_VK_POOL, GENERIC }

enum class PayMode { EXTEND, NEW }

/** Строка выбора сервера для продления: из снимка серверов приложения. */
data class PayServerUi(
    val id: String,
    val name: String,
    /** Статусный endpoint сервера: host:port. */
    val peerText: String,
    /** Окончание подписки в epoch-секундах; 0 = бессрочно. */
    val expiresEpoch: Long,
    /** Можно ли оплатить продление: валидный cid и статусный порт. */
    val payable: Boolean
)

/** Фазы экрана оплаты: список тарифов -> создание заказа -> ожидание -> итог. */
sealed interface PayPhase {
    data object Loading : PayPhase

    /** Платежи выключены на сервере. */
    data object Disabled : PayPhase

    /** Список доступных тарифов. */
    data class Ready(
        val currency: String,
        val plans: List<PayPlans.Plan>,
        val mode: PayMode,
        /** Есть ли в приложении оплачиваемые серверы (иначе extend-режим скрыт). */
        val hasServers: Boolean,
        /** Сервер, на который пойдёт продление; для новых подписок null. */
        val selectedServer: PayServerUi?,
        /** false - сегмент «Новая подписка» неактивен (сервер не продаёт new). */
        val supportsNew: Boolean = true
    ) : PayPhase

    /** POST /pay/create ушёл и не вернулся. */
    data object Creating : PayPhase

    /** Заказ создан, ждём оплату; polling длится, пока не придёт итог. */
    data class AwaitingPayment(
        val orderId: String,
        val payUrl: String,
        val amount: Long,
        val currency: String,
        val months: Int
    ) : PayPhase

    /** Оплата прошла; для новых подписок [link] - freefi:// ссылка на импорт. */
    data class Paid(
        val expiresEpoch: Long?,
        val type: String,
        val link: String? = null
    ) : PayPhase

    /**
     * Платёж прошёл, но применение не удалось (failed_admin) - деньги у
     * платёжного провайдера, а подписка не продлилась/не создалась.
     */
    data object ApplyFailed : PayPhase

    /** canceled / expired / опрос прервался окном заказа - оплата не завершена. */
    data object NotPaid : PayPhase

    data class Error(val reason: PayErrorReason) : PayPhase
}

class PayViewModel(
    private val prefs: AppPreferences,
    private val statusd: StatusdClient,
    private val subscriptionSyncer: SubscriptionSyncer,
    private val linkBus: LinkImportBus
) : ViewModel() {

    private val _phase = MutableStateFlow<PayPhase>(PayPhase.Loading)
    val phase: StateFlow<PayPhase> = _phase.asStateFlow()

    // Декор = локальный тумблер пользователя И серверный флаг (без VPN обнов-
    // ления: владелец гасит декор у всех через decor.json на статус-дэмоне).
    val decor: StateFlow<Boolean> = combine(
        prefs.seasonalDecorFlow, prefs.decorRemoteFlow
    ) { local, remote -> local && remote }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _mode = MutableStateFlow(PayMode.EXTEND)
    val mode: StateFlow<PayMode> = _mode.asStateFlow()

    private val _selectedId = MutableStateFlow<String?>(null)
    val selectedId: StateFlow<String?> = _selectedId.asStateFlow()

    val serversUi: StateFlow<List<PayServerUi>> = prefs.serversSnapshot
        .map { snap -> snap.list.map { payServerUi(it) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var pollJob: Job? = null

    init {
        load()
    }

    /** Первым взять активный оплачиваемый сервер, иначе первый оплачиваемый. */
    private fun chooseDefaultId(snap: ServersSnapshot, payable: List<PayServerUi>): String? =
        (payable.firstOrNull { it.id == snap.activeId } ?: payable.firstOrNull())?.id

    private fun payServerUi(s: Server): PayServerUi {
        val host = StatusdClient.hostOf(s.client.serverAddress)
        val port = StatusdClient.effectiveStatusPort(s.client.statusPort, s.client.serverAddress)
        val cid = s.client.clientId.trim()
        return PayServerUi(
            id = s.id,
            name = s.name,
            peerText = "$host:$port",
            expiresEpoch = s.client.subscriptionExpiresEpoch,
            payable = cidHexValid(cid) && port > 0 && host.isNotBlank()
        )
    }

    /** Загрузка тарифов и резюм незавершённого заказа (init, "Повторить", смена
     *  режима/сервера, возврат "К тарифам"). Вызывается и при повторном входе на
     *  вкладку: активный заказ с прошлого захода может уже примениться сервером. */
    fun load() {
        pollJob?.cancel()
        _phase.value = PayPhase.Loading
        viewModelScope.launch {
            val snap = prefs.serversSnapshot.first()
            val payable = snap.list.map { payServerUi(it) }.filter { it.payable }
            if (!payable.any { it.id == _selectedId.value }) {
                _selectedId.value = chooseDefaultId(snap, payable)
            }
            val asNew = _mode.value == PayMode.NEW || payable.isEmpty()
            if (asNew) _mode.value = PayMode.NEW
            val payHosts = payHostServers()
            if (asNew && payHosts.isEmpty()) {
                _phase.value = PayPhase.Error(PayErrorReason.SERVER_NOT_CONFIGURED)
                return@launch
            }

            // Незавершённый заказ (приложение умерло/закрылось во время оплаты).
            // New резюмим: если заказ уже applied, сразу Paid с ссылкой, Ready не
            // показываем. Extend не резюмируем: новая дата появится через sync.
            val pending = prefs.payPendingOrder()
            when {
                pending == null -> Unit
                pending.type != "new" ||
                    (pending.createdAtMillis > 0L &&
                        System.currentTimeMillis() - pending.createdAtMillis > PendingOrderMaxAgeMillis) ->
                    // Заказ слишком старый (TTL сервера давно истёк) или это extend:
                    // резюмить бессмысленно, просто стираем.
                    prefs.clearPendingOrder()
                else -> {
                    val st = orderStatusOnHosts(payHosts, pending.orderId, pending.cid)
                    when (st?.state) {
                        "applied" -> {
                            // Оплачена и применена, пока нас не было: перепрыгнуть Ready.
                            prefs.clearPendingOrder()
                            _phase.value = PayPhase.Paid(
                                expiresEpoch = st.expires.takeIf { it > 0L },
                                type = "new",
                                link = st.link
                            )
                            // Купленный сервер сразу появляется в списке под
                            // введённым до оплаты названием.
                            importPaidServer(st.link ?: "", pending.installId ?: "")
                            return@launch
                        }
                        "canceled", "expired", "failed_admin" -> prefs.clearPendingOrder()
                        // Статус недоступен (сервер off) или заказ ещё pending: загрузку
                        // не блокируем, резюм попробуем при следующем входе на вкладку.
                        else -> Unit
                    }
                }
            }

            val plans: PayPlans
            if (asNew) {
                plans = fetchPlansFromHosts(payHosts) ?: run {
                    _phase.value = PayPhase.Error(PayErrorReason.SERVER_UNREACHABLE)
                    return@launch
                }
            } else {
                val sel = payable.firstOrNull { it.id == _selectedId.value }
                val server = snap.list.firstOrNull { it.id == sel?.id } ?: run {
                    _phase.value = PayPhase.Error(PayErrorReason.UNKNOWN_CID)
                    return@launch
                }
                // Statusd сервера напрямую без VPN может не отвечать (закрыт
                // провайдером): идём через его ретранслятор, а тарифы (они общие)
                // в крайнем случае берём с платёжного шлюза.
                plans = statusd.fetchPlans(server)
                    ?: StatusRelays.forServer(server)?.let { statusd.fetchPlans(it) }
                    ?: fetchPlansFromHosts(payHosts)
                    ?: run {
                        _phase.value = PayPhase.Error(PayErrorReason.SERVER_UNREACHABLE)
                        return@launch
                    }
            }
            _phase.value = when {
                !plans.enabled || plans.plans.isEmpty() -> PayPhase.Disabled
                asNew && !plans.supportsNew -> PayPhase.Error(PayErrorReason.SERVER_NOT_CONFIGURED)
                asNew -> PayPhase.Ready(
                    currency = plans.currency,
                    plans = plans.plans.sortedBy { it.months },
                    mode = PayMode.NEW,
                    hasServers = payable.isNotEmpty(),
                    selectedServer = null,
                    supportsNew = plans.supportsNew
                )
                else -> PayPhase.Ready(
                    currency = plans.currency,
                    plans = plans.plans.sortedBy { it.months },
                    mode = PayMode.EXTEND,
                    hasServers = payable.isNotEmpty(),
                    selectedServer = payable.first { it.id == _selectedId.value },
                    supportsNew = plans.supportsNew
                )
            }
        }
    }

    /** Сегмент-переключатель «Продление» / «Новая подписка»: перезагрузка тарифов. */
    fun selectMode(value: PayMode) {
        if (_mode.value == value) return
        pollJob?.cancel()
        _mode.value = value
        load()
    }

    /** Выбор сервера продления: неизвестный id игнорируем молча (лист просто закрывается). */
    fun selectServer(id: String) {
        if (!serversUi.value.any { it.id == id && it.payable }) return
        _selectedId.value = id
        if (_mode.value == PayMode.EXTEND) {
            pollJob?.cancel()
            load()
        }
    }

    /** cid - 32 hex в нижнем регистре: сервер ждёт только a-f/0-9. */
    private fun cidHexValid(cid: String): Boolean =
        cid.length == 32 && cid.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * Виртуальные платёжные хосты из BuildConfig.PAY_HOST (список host:port):
     * покупка новых подписок идёт на первый ответивший, а не на локальные
     * серверы. Пусто = PAY_HOST задан мусорно - новые подписки недоступны.
     */
    private fun payHostServers(): List<Server> = PayHosts.servers()

    /** Тарифы с первого ответившего платёжного хоста; null - ни один не ответил. */
    private suspend fun fetchPlansFromHosts(hosts: List<Server>): PayPlans? {
        for (host in hosts) {
            statusd.fetchPlans(host)?.let { return it }
        }
        return null
    }

    /** Статус заказа на том хосте, где он создан: ищем по всем платёжным хостам. */
    private suspend fun orderStatusOnHosts(
        hosts: List<Server>,
        orderId: String,
        cid: String?
    ): PayOrderState? {
        for (host in hosts) {
            statusd.orderStatus(host, orderId, cid)?.let { return it }
        }
        return null
    }

    /** Выбрать тариф: создать заказ и открыть страницу оплаты. */
    fun buy(months: Int) {
        // Гвард от двойного тапа: Creating выставляем синхронно до корутины,
        // иначе между тапом и Creating оставался бы асинхронный зазор (DataStore
        // first()) и два быстрых тапа создавали бы два заказа.
        if (_phase.value !is PayPhase.Ready) return
        pollJob?.cancel()
        _phase.value = PayPhase.Creating
        viewModelScope.launch {
            val asNew = _mode.value == PayMode.NEW
            var server: Server? = null
            var cid: String? = null
            var installId: String? = null
            if (asNew) {
                installId = prefs.payInstallId()
                if (payHostServers().isEmpty()) {
                    _phase.value = PayPhase.Error(PayErrorReason.SERVER_NOT_CONFIGURED)
                    return@launch
                }
            } else {
                server = prefs.serversSnapshot.first().list.firstOrNull {
                    it.id == _selectedId.value && payServerUi(it).payable
                }
                cid = server?.client?.clientId?.trim()?.lowercase()
                if (server == null || cid.isNullOrBlank()) {
                    _phase.value = PayPhase.Error(PayErrorReason.UNKNOWN_CID)
                    return@launch
                }
            }
            val type = if (asNew) "new" else "extend"
            // Новая подписка: перебор платёжных хостов до первого, кто создал
            // заказ. Продление: сначала statusd сервера, а если он без VPN не
            // отвечает - прозрачный ретранслятор того же statusd. Сеть/таймаут
            // (null) - пробуем следующий адрес.
            var createdOn: Server? = server
            val created: CreateOrderResult? = if (asNew) {
                var res: CreateOrderResult? = null
                for (host in payHostServers()) {
                    val r = statusd.createOrder(host, months, type, cid, installId)
                    if (r != null) {
                        createdOn = host
                        res = r
                        break
                    }
                }
                res
            } else {
                var res = statusd.createOrder(server!!, months, type, cid, installId)
                if (res == null) {
                    StatusRelays.forServer(server!!)?.let { relay ->
                        val r = statusd.createOrder(relay, months, type, cid, installId)
                        if (r != null) {
                            createdOn = relay
                            res = r
                        }
                    }
                }
                res
            }
            when (created) {
                null -> _phase.value = PayPhase.Error(PayErrorReason.SERVER_UNREACHABLE)
                is CreateOrderResult.Success -> {
                    // Заказ где-то на сервере и теперь может примениться без нас:
                    // запомнить и резюмить при следующем входе на вкладку.
                    prefs.savePendingOrder(created.orderId, created.cid ?: cid, type, installId)
                    _phase.value = PayPhase.AwaitingPayment(
                        orderId = created.orderId,
                        payUrl = created.payUrl,
                        amount = created.amount,
                        currency = created.currency,
                        months = months
                    )
                    if (asNew) {
                        // cid у new - second factor /pay/status, его даёт сам create.
                        // Без него сервер отвечает 400, поэтому отдаём его в polling.
                        startPolling(createdOn!!, "new", created.cid, created.orderId, null, waitMs = created.expiresInSec * 1000L + 60_000L, installId = installId)
                    } else {
                        startPolling(createdOn!!, "extend", cid, created.orderId, server!!.id, waitMs = created.expiresInSec * 1000L + 60_000L)
                    }
                }
                CreateOrderResult.Disabled -> _phase.value = PayPhase.Disabled
                CreateOrderResult.UnknownCid -> _phase.value = PayPhase.Error(PayErrorReason.UNKNOWN_CID)
                is CreateOrderResult.Error -> _phase.value = when (created.code) {
                    "rate_limited" -> PayPhase.Error(PayErrorReason.RATE_LIMITED)
                    "no_link_host" -> PayPhase.Error(PayErrorReason.SERVER_NOT_CONFIGURED)
                    "no_vk_pool" -> PayPhase.Error(PayErrorReason.NO_VK_POOL)
                    "remote_unreachable" -> PayPhase.Error(PayErrorReason.SERVER_UNREACHABLE)
                    else -> PayPhase.Error(PayErrorReason.GENERIC)
                }
            }
        }
    }

    /**
     * Опрос /pay/status раз в 10с до итога. Живёт в корутине VM, поэтому
     * переживает сворачивание приложения: юзер вернётся - фаза уже Paid.
     * [cid] уходит в /pay/status и для new: second factor у заказа - cid,
     * который create вернул вместе с ним. По любому итогу pending стирается.
     */
    private fun startPolling(
        server: Server,
        type: String,
        cid: String?,
        orderId: String,
        serverId: String?,
        waitMs: Long,
        installId: String? = null
    ) {
        pollJob = viewModelScope.launch {
            // Окно ждём из expires_in заказа (TTL сервера, сек) + запас на медленные
            // решения; кламп снизу 20 минут - если сервер вернул мусор/0, не валимся.
            val waitUntil = System.currentTimeMillis() + maxOf(waitMs, 20L * 60_000L)
            while (isActive && System.currentTimeMillis() < waitUntil) {
                delay(PollIntervalMillis)
                val st = statusd.orderStatus(server, orderId, cid) ?: continue
                when (st.state) {
                    "paid", "applied" -> {
                        // New-заказ завершается только applied: ссылка приезжает вместе с ним.
                        if (type == "new" && st.state != "applied") Unit else {
                            _phase.value = PayPhase.Paid(
                                expiresEpoch = st.expires.takeIf { it > 0L },
                                type = type,
                                link = st.link.takeIf { type == "new" }
                            )
                            prefs.clearPendingOrder()
                            if (type == "new") {
                                // Сервер куплен: добавить в список под введённым
                                // названием автоматически.
                                importPaidServer(st.link ?: "", installId ?: "")
                            }
                            if (type == "extend" && serverId != null) {
                                // Сразу поднимаем новую дату конкретного сервера, иначе её
                                // увидит только очередной 60с-sync главного экрана.
                                subscriptionSyncer.refresh(serverId)
                            }
                            return@launch
                        }
                    }
                    "failed_admin" -> {
                        _phase.value = PayPhase.ApplyFailed
                        prefs.clearPendingOrder()
                        if (type == "extend" && serverId != null) {
                            subscriptionSyncer.refresh(serverId)
                        }
                        return@launch
                    }
                    "canceled", "expired" -> {
                        _phase.value = PayPhase.NotPaid
                        prefs.clearPendingOrder()
                        return@launch
                    }
                    // pending или неопознанный state - просто продолжаем ждать.
                    else -> Unit
                }
            }
            // Окно истекло, итог не получен: приравниваем к «не завершена» - юзер
            // сможет вернуться к тарифам или увидеть новую дату через sync. Pending
            // не стираем: заказ мог оплатиться позже, резюм это покажет при следующем
            // входе на вкладку (или он умрёт по возрасту).
            _phase.update { if (it is PayPhase.AwaitingPayment) PayPhase.NotPaid else it }
        }
    }

    /** Пользователь отказался ждать: polling остановлен, показываем тарифы заново. */
    fun backToPlans() {
        pollJob?.cancel()
        load()
    }

    // Название будущего сервера: пользователь вводит его в «Новой подписке»
    // ещё до оплаты, купленный сервер появится в списке с этим именем.
    private val _newServerName = MutableStateFlow("")
    val newServerName: StateFlow<String> = _newServerName.asStateFlow()

    fun setNewServerName(value: String) {
        _newServerName.value = value.take(64)
    }

    /**
     * Автоимпорт купленной подписки: разбор freefi:// и запись в список
     * серверов с введённым названием (vk-ссылки в new-подписке нет -
     * пользователь вписывает свою в настройках сервера). Молча: формат
     * серверной ссылки стабилен, при сбое показываем ручной импорт (link).
     */
    private fun importPaidServer(link: String, installId: String) {
        if (link.isBlank()) return
        viewModelScope.launch {
            val parsed = FreeturnLink.parse(link).getOrNull() ?: return@launch
            val name = _newServerName.value.trim().ifBlank {
                "Мой сервер " + installId.takeLast(4)
            }
            val wgConf = parsed.wgConf.trim()
            prefs.addServer(
                Server(
                    name = name,
                    ssh = SshConfig(),
                    client = ClientConfig(
                        serverAddress = parsed.peer,
                        vkLink = "",
                        provider = parsed.provider,
                        useUdp = parsed.transport == "udp",
                        threads = parsed.n.takeIf { it > 0 } ?: ClientConfig.DEFAULT_THREADS,
                        streamsPerCred = parsed.streamsPerCred.takeIf { it > 0 }
                            ?: ClientConfig.DEFAULT_STREAMS_PER_CRED,
                        tunnelTransport = if (wgConf.isNotEmpty()) TunnelTransport.WIREGUARD
                        else TunnelTransport.NONE,
                        wireGuardConfig = wgConf,
                        subscriptionExpiresEpoch = parsed.expires,
                        statusPort = parsed.statusPort,
                        clientId = parsed.clientId.trim(),
                        rtcMethod = parsed.rtcMethod,
                        rtcTransport = parsed.rtcTransport.ifBlank { "vp8channel" },
                        rtcRoom = parsed.rtcRoom,
                        rtcKey = parsed.rtcKey,
                        rtcToken = parsed.rtcToken
                    ),
                    opts = ServerOpts(
                        obfProfile = parsed.obfProfile.ifBlank { ObfProfile.NONE },
                        obfKey = parsed.obfKey,
                        proxyMode = if (parsed.mode == ProxyMode.TCP) ProxyMode.TCP else ProxyMode.UDP,
                        kcp = parsed.kcp ?: KcpProfile.DEFAULT
                    ),
                    isImported = true
                ),
                activate = true
            )
            _newServerName.value = ""
        }
    }

    /** «Подключить» после покупки новой подписки: отдать ссылку на импорт. */
    fun importNewLink(link: String) {
        if (link.isNotBlank()) linkBus.offer(link)
    }

    private companion object {
        const val PollIntervalMillis = 10_000L

        /** Резюм заказа дольше недели не делаем: TTL сервера давно истёк. */
        const val PendingOrderMaxAgeMillis = 7L * 24 * 60 * 60 * 1000
    }
}
