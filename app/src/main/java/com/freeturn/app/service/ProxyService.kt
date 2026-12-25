package com.freeturn.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.freeturn.app.R
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.data.CoreCommand
import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.config.OlcConfigJson
import com.freeturn.app.data.config.Provider
import com.freeturn.app.data.config.RtcMethod
import com.freeturn.app.data.config.effectiveAnonThreads
import com.freeturn.app.data.config.toCoreJson
import com.freeturn.app.data.config.withAnonFallbackThreads
import com.freeturn.app.domain.proxy.LogLevel
import com.freeturn.app.domain.proxy.OlcEngine
import com.freeturn.app.domain.proxy.ProxyEngine
import com.freeturn.app.domain.proxy.ProxyPhase
import com.freeturn.app.domain.proxy.ProxyStore
import com.freeturn.app.domain.proxy.SocketProtector
import com.freeturn.app.domain.proxy.Socks5Server
import com.freeturn.app.domain.proxy.TunnelSetup
import com.freeturn.app.domain.proxy.TunHandle
import com.freeturn.app.domain.proxy.TunnelWatchdog
import com.freeturn.app.domain.share.LinkBinder
import com.freeturn.app.domain.share.SubscriptionSyncer
import com.freeturn.app.domain.stats.StatsCollector
import com.freeturn.app.domain.vkauth.VkOAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.koin.android.ext.android.inject

/**
 * Foreground-`VpnService`: держит tun-интерфейс и жизненный цикл сессии
 * [ProxyEngine]. Трафик идёт мимо - его ведёт ядро.
 *
 * Сессия адресуется id ядра ([session]): отмена корутины её не рвёт (`establish`
 * и вызовы ядра блокирующие), поэтому каждый шаг сверяется с текущим id, а
 * отменённую заявку ядро отбрасывает само.
 */
class ProxyService : VpnService() {

    private val prefs: AppPreferences by inject()
    private val engine: ProxyEngine by inject()
    private val olcEngine: OlcEngine by inject()
    private val subscriptionSyncer: SubscriptionSyncer by inject()
    private val linkBinder: LinkBinder by inject()

    private lateinit var scope: CoroutineScope
    private lateinit var notifier: ProxyNotifier
    private lateinit var network: NetworkHandoverMonitor

    private var tun: ParcelFileDescriptor? = null
    private var socks5: Socks5Server? = null
    private var rtcDns: String = "8.8.8.8"
    private var wakeLock: PowerManager.WakeLock? = null

    // Сколько устройство успело проспать к прошлой проверке: разница elapsedRealtime
    // (идёт во сне) и uptimeMillis (стоит) - и есть накопленный сон.
    @Volatile private var sleptMillis = 0L

    // Нотификация должна сказать про туннель раньше, чем метрики его увидят.
    @Volatile private var tunnelMode = false
    // Остановка решена: всё, что поднимет хвост уже начатого старта, сворачиваем сразу.
    @Volatile private var stopping = false
    // Заявка ядру на текущую сессию: гасим по ней именно свою, а не следующую.
    @Volatile private var session = 0L
    // Гасимся всегда по последнему startId: свежий START делает остановку неактуальной.
    @Volatile private var lastStartId = 0
    // Сессию сворачивает либо STOP, либо onDestroy - кто успел первым.
    private val shutdownDone = AtomicBoolean(false)

    // Сколько авто-переподключений уже сделано для текущего пользовательского старта.
    @Volatile private var connectRetries = 0
    // Повтор назначен на сессию с этим id (0 - не назначен): ошибка ядра приходит
    // пачкой, дублировать заявку не нужно. Привязка к сессии, а не голый флаг:
    // рестарт меняет сессию, и повтор прошлой не должен считаться назначенным.
    private val pendingRetryTarget = AtomicLong(0)
    // Полный рестарт сессии уже идёт (watchdog или возврат сети): повторный вызов - no-op.
    private val restartPending = AtomicBoolean(false)
    // Метки последних полных рестартов для шторм-детектора (STORM_*).
    private val restartTimes = mutableListOf<Long>()
    @Volatile private var anonFallback = false
    @Volatile private var anonAttempt: AnonAttempt? = null

    // Тихий refresh токена ВК один одновременно: два невидимых WebView за одним redirect'ом.
    private val vkRefreshMutex = Mutex()
    // Возраст токена, с которым поднята текущая сессия: по нему observeStatus отличает
    // «умер токен сессии» от «токен уже заменён свежим» (AUTH_EXPIRED без ручного входа).
    @Volatile private var sessionVkTokenAt = 0L

    // Экран зажёгся после глубокого сна - аллокации протухли, пинаем ядро сразу, не
    // дожидаясь его гэп-детектора (тик 30 c). Короткие блокировки экрана пропускаем:
    // рецикл на каждой разблокировке рвал бы живые стримы на ровном месте.
    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val slept = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()
            val gap = slept - sleptMillis
            sleptMillis = slept
            if (gap < DEEP_SLEEP_KICK_MS) return
            // Длительность сна - опора при разборе отвалов: по ней видно, пережила ли
            // аллокация паузу и не мы ли сами её выбросили.
            ProxyStore.log("Пробуждение после сна ${gap / 1000} c - пинок ядру")
            engine.wake()
        }
    }

    /** Ядро закрывает то, что ему отдали, поэтому наружу уходит только копия. */
    private val tunHandle = TunHandle { checkNotNull(tun).dup().detachFd() }
    private val protector = SocketProtector { fd -> protect(fd) }

    override fun onCreate() {
        super.onCreate()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        notifier = ProxyNotifier(this)
        network = NetworkHandoverMonitor(
            applicationContext,
            scope,
            onHandover = { onNetworkHandover() },
            onDnsChanged = { onNetworkDnsChangedOnly() }
        )
        sleptMillis = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()
        // Только динамически: SCREEN_ON манифестом не ловится.
        ContextCompat.registerReceiver(
            this, screenOn, IntentFilter(Intent.ACTION_SCREEN_ON),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        scope.launch { observeStatus() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Отмена могла догнать ещё не обработанный START: гасимся, не поднимая ядро.
        // stopSelf(startId), а не stopSelf(): START, пришедший следом за отменой,
        // делает её неактуальной - иначе он поднял бы сессию в умирающем сервисе.
        if (intent?.action == ProxyActions.STOP) {
            shutdown("команда STOP")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        lastStartId = startId
        // Sticky-рестарт вернул сервис без intent: своей заявки у экземпляра нет, а
        // гасить живую сессию при смерти он обязан - иначе ядро остаётся крутиться,
        // а его копия tun-дескриптора держит VPN поднятым до конца процесса.
        if (intent == null && engine.isRunning) session = engine.currentSession

        // startForeground - первым, иначе ForegroundServiceDidNotStartInTimeException.
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, ProxyNotifier.NOTIF_ID_FG, notifier.build(), type)
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException и родня: сессии не будет.
            // Намерение НЕ снимаем - система запретила фоновый старт, но после
            // открытия приложения авто-подключение должно сработать; иначе разовый
            // отказ Android 12+ выключал VPN насовсем и без единого действия.
            stopTransient("Не удалось запустить foreground-сервис: ${e.message}")
            return START_NOT_STICKY
        }

        // START - всегда свежая сессия (настройки могли поменяться); пустой intent -
        // возврат после sticky-рестарта, там поднимаем, только если ядро не живёт.
        if (intent?.action == ProxyActions.START || (!engine.isRunning && !olcEngine.isBusy)) {
            val previous = session
            val next = engine.newSession()
            session = next
            val fresh = intent?.action == ProxyActions.START
            // Инстанс мог уже свернуть сессию (STOP при забинденном сервисе его не
            // уничтожает): для новой сессии он снова рабочий, флаги снимаем.
            stopping = false
            shutdownDone.set(false)
            notifier.reopen()
            connectRetries = 0
            pendingRetryTarget.set(0)
            scope.launch {
                try {
                    runStartCommand(previous, next, fresh)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Служба не умеет показывать ошибку без ProxyStore: единственное, что
                    // остаётся, - честный fail() вместо крэша процесса без вести в логе.
                    ProxyStore.log(
                        "Необработанное исключение при старте: ${e.stackTraceToString()}",
                        LogLevel.Error
                    )
                    fail("Ошибка запуска: ${e.message}")
                }
            }
        }
        return START_STICKY
    }

    /**
     * Тело старта сессии, выношенное из карутины [onStartCommand] под её обработчик
     * исключений: любой сбой на пути до [startSession] не должен ронять процесс.
     */
    private suspend fun runStartCommand(previous: Long, next: Long, fresh: Boolean) {
        // Sticky-рестарт после отказа: fail() снял намерение, а система вернула
        // сервис. Без этой проверки он поднимал сессию заново - и так по кругу,
        // сжигая персону и кредиты VK на каждом витке.
        if (!fresh && !prefs.proxyDesiredFlow.first()) {
            ProxyStore.log("Сервис возвращён системой, но прокси выключен - не поднимаем")
            shutdown("возврат сервиса без намерения")
            stopSelf(lastStartId)
            return
        }
        // Прошлая сессия могла ещё подниматься: сначала ядро отпускает свою
        // копию fd, только потом закрываем прошлый интерфейс.
        engine.stop(previous)
        olcEngine.stop()
        // Хвост прошлой сессии целиком: раньше снимался только tun, а её SOCKS5
        // оставался на порту - новая падала бы с "Address already in use".
        releaseSessionOf(next)
        startSession(next, fresh)
    }

    /**
     * [fresh] - команда пользователя; [retryReason] - авто-переподключение после
     * транзиентной ошибки установления; иначе - возврат сервиса после смерти процесса.
     */
    private suspend fun startSession(session: Long, fresh: Boolean, retryReason: String? = null) {
        var cfg = prefs.clientConfigFlow.first()
        ProxyStore.setLogsEnabled(cfg.logsEnabled)
        // Лог рестарта не чистим: строка "Процесс запущен" от App - единственный след того,
        // что процесс убивали, и после clearLogs от неё ничего бы не осталось.
        if (fresh) {
            synchronized(this) { anonFallback = false }
            ProxyStore.clearLogs()
        }
        ProxyStore.log(
            when {
                fresh -> "Запуск прокси"
                retryReason != null -> "Авто-переподключение после: $retryReason"
                else -> "Восстановление после перезапуска процесса"
            }
        )

        if (cfg.serverAddress.isBlank()) {
            fail("Не заполнен адрес сервера")
            return
        }
        if (cfg.rtcMethod == RtcMethod.FAST) {
            val error = subscriptionSyncer.ensureFastRoom()
            if (error != null) {
                fail(error)
                return
            }
            cfg = prefs.clientConfigFlow.first()
        }
        if (RtcMethod.isRtc(cfg.rtcMethod)) {
            if (cfg.rtcRoom.isBlank() || cfg.rtcKey.length != 64) {
                fail("Укажите комнату и 64-символьный ключ доступа")
                return
            }
        } else if (!RtcMethod.isGuestTurn(cfg.rtcMethod) && cfg.vkLink.isBlank()) {
            // Маркер CALL_LINK_MISSING: по нему главный экран показывает кнопку
            // «Вставить ссылку» (redirect в настройки сервера).
            fail("Не указана ссылка на звонок VK (CALL_LINK_MISSING)")
            return
        }

        val rtcMethod = cfg.rtcMethod
        val isRtc = RtcMethod.isRtc(rtcMethod)
        val effectiveDns = if (cfg.customDns.isBlank()) network.responsiveDnsServers() else ""
        if (isRtc) {
            rtcDns = cfg.customDns.ifBlank {
                effectiveDns.split(",")
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() }
                    ?: "8.8.8.8"
            }
        } else if (cfg.provider == Provider.VK && !RtcMethod.isGuestTurn(rtcMethod)) {
            // Токен живёт только в prefs: сюда он приходит в последний момент,
            // чтобы конфиг ядра ушёл с ним (или сработал тихий refresh).
            cfg = ensureVkToken(prefs.withVkAuth(cfg)) ?: return
            // Возраст токена этой сессии: observeStatus по нему поймёт, что
            // AUTH_EXPIRED у старого токена, когда тихий refresh уже сохранил новый.
            sessionVkTokenAt = cfg.vkUserTokenAt
        }
        if (anonFallback) cfg = cfg.withAnonFallbackThreads()
        val json = if (isRtc) {
            OlcConfigJson.encode(
                method = rtcMethod,
                room = cfg.rtcRoom,
                key = cfg.rtcKey,
                token = cfg.rtcToken,
                deviceId = "${cfg.clientId.ifBlank { prefs.ownClientId() }}:${prefs.deviceId()}",
                dns = rtcDns
            )
        } else {
            buildConfigJson(cfg, if (cfg.useCarrierDns) effectiveDns else "")
        }
        if (!isRtc) {
            val argv = try {
                engine.configToArgs(json)
            } catch (e: Exception) {
                fail("Конфиг отклонён ядром: ${e.message}")
                return
            }
            ProxyStore.log("Команда: ${CoreCommand.redact(argv, prefs.privacyModeFlow.first())}")
        } else {
            ProxyStore.log("Метод обхода: $rtcMethod")
        }

        if (!isCurrent(session)) return

        anonAttempt = if (cfg.rtcMethod == RtcMethod.VK_TEAMS_TURN) {
            AnonAttempt(session, cfg.effectiveAnonThreads())
        } else {
            null
        }

        acquireWakeLock()
        logEnvironment()
        // Флаг снимается только штатной остановкой: следующий запуск процесса по нему
        // отличит убийство системой от нормального выхода.
        prefs.setCleanExit(false)
        scope.launch { heartbeat(session) }
        scope.launch { watchdog(session) }
        scope.launch { vkTokenKeeper(session) }
        network.register()

        tunnelMode = isRtc || cfg.wireGuardActive
        // Раздача только поверх туннеля: без tun сокеты сервера ушли бы напрямую.
        val hotspot = !isRtc && tunnelMode && prefs.hotspotProxyEnabledFlow.first()
        if (tunnelMode) {
            // На старте интерфейс обязателен: без него сессии просто нет.
            when (val tunResult = openTun(cfg, session, hotspot)) {
                is TunResult.Failed -> {
                    if (fresh || tunResult.terminal) fail(tunResult.message)
                    else retryAfterStartFailure(session, tunResult.message)
                    return
                }
                TunResult.Stale -> return
                TunResult.Ok -> Unit
            }
        }

        val started = try {
            if (isRtc) {
                olcEngine.start(json, checkNotNull(tun).detachFd(), protector)
                ProxyStore.setPhase(ProxyPhase.Connected, 1, 1)
                ProxyStore.setMetrics(1, 1, 0L, 0L, true)
                ProxyStore.log(getString(R.string.tunnel_active))
                true
            } else {
                engine.start(session, json, tun?.let { tunHandle }, protector)
            }
        } catch (e: Exception) {
            val message = "Ядро не запустилось: ${e.message}"
            // RTC-приветствие может не дойти, если сервер ещё держит прошлую сессию
            // в той же комнате. Такой запуск лечится пересозданием сессии.
            if (fresh && !(isRtc && isTransientConnectError(message))) fail(message)
            else retryAfterStartFailure(session, message)
            return
        }
        // Заявку отменили, пока поднимался интерфейс: ядро её не взяло, интерфейс не нужен.
        if (!started) {
            closeTunOf(session)
            return
        }
        if (hotspot) startHotspot(session)
    }

    /**
     * Раздача поднимается последней и только для актуальной сессии: ядро уже взяло
     * заявку, а пока оно поднималось, её могли отменить.
     */
    @Synchronized
    private fun startHotspot(session: Long) {
        if (!isCurrent(session)) return
        // Порт занимает ровно один сервер: потерянный тут экземпляр держал бы 1080 до
        // смерти процесса.
        socks5?.stop()
        socks5 = Socks5Server(protect = { socket -> protect(socket) }).also { it.start() }
    }

    private fun rtcDnsHost(value: String): String = when {
        value.startsWith("[") -> value.substringAfter("[").substringBefore("]")
        value.count { it == ':' } == 1 -> value.substringBefore(':')
        else -> value
    }

    /** Исход попытки поднять tun. Судьбу сессии решает вызывающий, а не сама попытка. */
    private sealed interface TunResult {
        data object Ok : TunResult
        /** Заявку отменили, пока поднимался интерфейс - жаловаться не на что. */
        data object Stale : TunResult
        data class Failed(
            val message: String,
            /** Повтор бессмысленен: нет согласия на VPN или конфиг не читается. */
            val terminal: Boolean
        ) : TunResult
    }

    private fun openTun(cfg: ClientConfig, session: Long, hotspot: Boolean): TunResult {
        val setup = if (RtcMethod.isRtc(cfg.rtcMethod)) {
            TunnelSetup(
                addresses = listOf("10.13.13.2/24"),
                dns = listOf(rtcDnsHost(rtcDns)),
                allowedIPs = listOf("0.0.0.0/0"),
                mtu = 1280
            )
        } else {
            try {
                engine.parseTunnel(cfg.wireGuardConfig, ClientConfig.WG_MTU)
            } catch (e: Exception) {
                return TunResult.Failed("WireGuard: конфиг не разобран - ${e.message}", terminal = true)
            }
        }

        val pfd = try {
            Builder().applyTunnel(applicationContext, cfg, setup, hotspot).establish()
        } catch (e: Exception) {
            return TunResult.Failed("VPN-интерфейс не поднят: ${e.message}", terminal = false)
        }
        // null - пользователь не дал согласия: старт из тайла, виджета или
        // broadcast'а идёт мимо экрана, где его спрашивают.
        if (pfd == null) {
            return TunResult.Failed(getString(R.string.notif_proxy_vpn_permission), terminal = true)
        }

        return if (adoptTun(pfd, session)) TunResult.Ok else TunResult.Stale
    }

    /**
     * Дескриптор принимает только актуальная сессия: `establish` блокирующий, и
     * её могли отменить, пока он поднимал интерфейс - тогда закрываем сразу, иначе
     * VPN остался бы висеть до смерти процесса.
     */
    @Synchronized
    private fun adoptTun(pfd: ParcelFileDescriptor, session: Long): Boolean {
        if (!isCurrent(session)) {
            pfd.close()
            return false
        }
        tun?.close()
        tun = pfd
        return true
    }

    private suspend fun buildConfigJson(cfg: ClientConfig, carrierDns: String): String = cfg.toCoreJson(
        srv = prefs.serverOptsFlow.first(),
        carrierDns = carrierDns.takeIf { cfg.useCarrierDns },
        ownClientId = prefs.ownClientId(),
        deviceId = prefs.deviceId(),
    )

    /**
     * ВК-путь требует токен: анонимный режим ВК заблокирован (ANON_BLOCKED).
     * Токен живёт 24 ч: свежий (<20 ч) подключаем как есть, стареющий
     * (20-24 ч) обновляем тихо в фоне - старт не блокируем, применится на
     * следующей сессии. Мёртвый (>24 ч или отвергнут ядром) сначала даёт одну
     * тихую попытку с коротким бюджетом; не вышло - браузер с автонажатием:
     * сессия «Продолжить как <Имя>» живёт в Chrome, служба автонажатия жмёт
     * кнопку сама, токен возвращается на схеме приложения и подключение
     * продолжается (MainActivity.onVkLogin). Не включено автонажатие или
     * сессии нет - через VK_BROWSER_FALLBACK_MS открываем окно входа.
     */
    private suspend fun ensureVkToken(cfg: ClientConfig): ClientConfig? {
        if (cfg.vkUserToken.isBlank()) return vkBrowserLogin()
        // Ядро уже ответило AUTH_EXPIRED: токен мёртв независимо от возраста,
        // реконнекты с ним бессмысленны. Свежего сохранённого нет (иначе
        // observeStatus метку бы не поставил) - дальше браузер.
        if (prefs.vkAuthExpired() || System.currentTimeMillis() - cfg.vkUserTokenAt > VK_TOKEN_LIVE_MS) {
            if (tryVkSilent(VK_SILENT_BUDGET_MS)) {
                ProxyStore.log("ВК: токен обновлён тихо - подключаемся без входа")
                ProxyStore.setVkLoginNeeded(false)
                return prefs.withVkAuth(cfg)
            }
            return vkBrowserLogin()
        }
        val age = System.currentTimeMillis() - cfg.vkUserTokenAt
        if (age <= VK_TOKEN_REFRESH_AFTER_MS) return cfg
        // Токен ещё жив, но стареет: подключаемся с ним, обновление - в фоне.
        scope.launch { vkSilentRefresh() }
        return cfg
    }

    /**
     * Обновление через браузер: флаг автонажатия поднимается до открытия
     * браузера и живёт до возврата токена, окна входа в приложении не нужно.
     * Автонажатие выключено или не сработало - по таймауту открываем окно
     * входа поверх UI; его получатель тоже гасит автонажатие.
     */
    private fun vkBrowserLogin(): ClientConfig? {
        ProxyStore.setVkAutoClick(true)
        ProxyStore.setVkLoginNeeded(false)
        openVkAuthInBrowser()
        scope.launch {
            delay(VK_BROWSER_FALLBACK_MS)
            if (ProxyStore.vkAutoClick.value) {
                ProxyStore.log("ВК: автонажатие не сработало - открываю окно входа")
                ProxyStore.setVkLoginNeeded(true)
            }
        }
        fail("Для подключения нужен вход в ВК (VK_AUTH_REQUIRED)")
        return null
    }

    /** Открыть OAuth ВК в системном браузере; токен вернётся на схеме приложения. */
    private fun openVkAuthInBrowser() {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(VkOAuth.AUTHORIZE_URL))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { applicationContext.startActivity(intent) }
            .onFailure { ProxyStore.log("ВК: браузер для входа не найден") }
    }

    /**
     * Тихое обновление невидимым WebView: сессия VK ID в куках приложения
     * позволяет нажать «Продолжить как <Имя>» без пользователя. Backoff не даёт
     * долбить VK ID чаще раза в VK_SILENT_RETRY_MS. true - токен сохранён.
     */
    private suspend fun tryVkSilent(budgetMs: Long): Boolean {
        return vkRefreshMutex.withLock {
            val auth = prefs.vkAuth()
            // Пока ждали мьютекс, могла успеть сохраниться свежая попытка или
            // истечь срок: обе проверки - внутри блокировки, иначе гоним лишние
            // прогоны OAuth или подключаемся заведомо мёртвым токеном.
            if (auth != null && auth.obtainedAt > sessionVkTokenAt &&
                System.currentTimeMillis() - auth.obtainedAt <= VK_TOKEN_LIVE_MS
            ) return@withLock true
            if (System.currentTimeMillis() - prefs.vkSilentTryAt() < VK_SILENT_RETRY_MS) {
                return@withLock false
            }
            prefs.setVkSilentTryAt(System.currentTimeMillis())
            val outcome = VkTokenRefresher(applicationContext).refresh(budgetMs)
            if (outcome == null) {
                ProxyStore.log("ВК: тихое обновление не вышло - попробуем позже")
                return@withLock false
            }
            prefs.saveVkAuth(outcome.first, outcome.second)
            true
        }
    }

    /** Фоновая попытка для живой сессии: провал молчит, успех экономит будущий вход. */
    private suspend fun vkSilentRefresh() {
        tryVkSilent(VK_SILENT_BG_BUDGET_MS)
    }

    /**
     * Пока сессия жива, раз в час проверяем возраст токена: стареющий обновляем
     * тихо, чтобы он не дошёл до мёртвого состояния и ни эта сессия, ни
     * следующий старт не потребовали ручного входа.
     */
    private suspend fun vkTokenKeeper(session: Long) {
        while (isCurrent(session)) {
            delay(VK_TOKEN_KEEPER_PERIOD_MS)
            if (!isCurrent(session)) break
            val auth = prefs.vkAuth() ?: continue
            if (System.currentTimeMillis() - auth.obtainedAt <= VK_TOKEN_REFRESH_AFTER_MS) continue
            ProxyStore.log("ВК: токен стареет - тихое обновление в фоне")
            vkSilentRefresh()
        }
    }

    private fun onNetworkHandover() {
        // stopping, а не только isRunning: остановка идёт в фоне, и ядро всё ещё живо -
        // без проверки рестарт поднимал бы сессию, которую сворачивают.
        if (stopping) return
        // Ядро кончилось (пауза между автоповторами) либо сессия в Error: сеть уже
        // вернулась - поднимаем заново немедленно, не дожидаясь медленного тика.
        if (!engine.isRunning || ProxyStore.status.value.phase == ProxyPhase.Error) {
            restartSession("сеть вернулась")
            return
        }
        val slept = (SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() - sleptMillis) / 1000
        ProxyStore.log("Смена сети - переподключение (сон с прошлой проверки $slept c)")
        scope.launch {
            val cfg = prefs.clientConfigFlow.first()
            engine.reconnect(if (cfg.useCarrierDns) network.physicalDnsServers() else "")
        }
    }

    /**
     * Смена DNS на той же физической сети: аллокации целы, перезаливаем только
     * резолверы ядра. При ручном DNS или выключенном флаге делать нечего.
     */
    private fun onNetworkDnsChangedOnly() {
        if (stopping || !engine.isRunning) return
        scope.launch {
            val cfg = prefs.clientConfigFlow.first()
            if (!cfg.useCarrierDns) return@launch
            ProxyStore.log("Смена DNS на той же сети - применяем резолверы")
            engine.setDnsServers(network.physicalDnsServers())
        }
    }

    /** Нотификация ведётся тем же состоянием, что видит UI. */
    private suspend fun observeStatus() {
        var wasConnected = false
        var statsStarted = false
        ProxyStore.status.collect { status ->
            // После решения об остановке молчим: нотификация уже снята.
            if (stopping) return@collect
            notifier.update(status, tunnelMode)
            // VPN поднят - гость получил сеть и может спросить statusd новый срок.
            // Параллельно включается локальный сборщик статистики (трафик/время).
            val connected = status.phase == ProxyPhase.Connected
            if (connected && !wasConnected) {
                subscriptionSyncer.syncNow()
                // Тихое закрепление ссылки активного сервера за ВК-аккаунтом.
                linkBinder.bind()
                if (!statsStarted) {
                    statsStarted = true
                    ProxyStore.log("Stats: запуск сборщика статистики")
                    StatsCollector.start(applicationContext)
                }
            }
            // Соединение без туннеля: сборщик гасим (Starting - авто-повтор, не стоп:
            // перекидываться каждые пару секунд не нужно).
            if (wasConnected && !connected && status.phase != ProxyPhase.Starting) {
                StatsCollector.stop()
                // Разрешаем следующий запуск: после восстановления соединения
                // сборщик должен подняться заново, а не «уже запускался».
                statsStarted = false
            }
            wasConnected = connected
            // Ошибка ядра - сессии больше нет: tun остаётся поднятым (fail-closed,
            // трафик в никуда) до следующей попытки, которая его переподнимет.
            if (status.phase == ProxyPhase.Error) {
                // Ошибка уже свёрнутой заявки: по ней гасить нельзя - сессию могла
                // сменить следующая.
                if (!isCurrent(session)) return@collect
                // Ядро отвергло токен: помечаем «нужен ручной вход» - следующий
                // старт вместо подключения откроет диалог входа. Сам токен не
                // чистим: новый его перезапишет, а до входа он всё равно не нужен.
                if (status.error.contains("AUTH_EXPIRED", true)) {
                    // Ядро отвергло токен этой сессии. Если после её старта тихий
                    // refresh уже сохранил новый токен - метку «протух» не ставим:
                    // автоповтор пересоберёт конфиг со свежим и переподключится
                    // без ручного входа.
                    val saved = prefs.vkAuth()
                    if (saved == null || saved.obtainedAt <= sessionVkTokenAt) {
                        prefs.markVkAuthExpired()
                        ProxyStore.setVkLoginNeeded(true)
                        // Разовый алерт: дедуп в prefs, снимают его вход в ВК и
                        // восстановление связи - как и метку «протух».
                        if (!prefs.vkAuthNotifShown()) {
                            prefs.markVkAuthNotifShown()
                            notifier.showVkAuth()
                        }
                    } else {
                        ProxyStore.log("ВК: у сессии старый токен, есть свежий - переподключаемся тихо")
                    }
                }
                // Сессия могла упасть уже после часами работы (обрыв резолва на смене
                // сети, паника в релее, мёртвый TURN) - это не «битая ссылка», и
                // гасить прокси за такое нельзя: VPN живёт до ручного выключения.
                if (isTerminalError(status.error)) {
                    // Терминальная (битая ссылка, звонок закончился) - намерение снимаем:
                    // без правки настроек повтор упрётся в то же самое.
                    fail(status.error)
                    return@collect
                }
                // Нетерминальная: повтор назначается всегда - сначала быстрые попытки,
                // после их бюджета медленный цикл до возврата сети. Пачке дублирующих
                // ошибок отвечает CAS: повтор уже назначен - ждём его тик молча.
                maybeFallbackAnonThreads(this.session, status.error)
                scheduleConnectRetry(this.session, status.error)
                return@collect
            }
            // Сессия установилась - свежий бюджет автоповторов на случай, если она
            // упадёт спустя часы работы. Шторм-счётчик тоже сбрасываем: каналы
            // поднялись, старые аллокации VK уже не мешают.
            if (status.phase == ProxyPhase.Connected && isCurrent(session)) {
                anonAttempt = null
                if (connectRetries > 0) {
                    ProxyStore.log("Соединение установлено - счётчик автоповторов сброшен")
                    connectRetries = 0
                    pendingRetryTarget.set(0)
                }
                clearRestartStorm()
                // Связь вернулась (в том числе после тихого refresh): алерт и его
                // экземплярный дедуп сбрасываем безусловно - prefs-флаг мог быть снят
                // раньше самим входом в ВК, и тогда старый дедуп пережил бы алерт, а
                // следующая протухшая авторизация уведомление бы уже не показала.
                // Guard внутри cancelVkAuth делает повторный вызов дешёвым.
                notifier.cancelVkAuth()
                if (prefs.vkAuthNotifShown()) prefs.clearVkAuthNotifShown()
            }
        }
    }

    /** Заявка ещё актуальна? Отменённая молчит: её ошибки уже не про текущую сессию. */
    private fun isCurrent(session: Long) = !stopping && session == this.session

    /** Свой интерфейс, а не чужой: следующая сессия могла уже поднять и принять свой. */
    @Synchronized
    private fun closeTunOf(session: Long) {
        if (isCurrent(session)) closeTun()
    }

    @Synchronized
    private fun closeTun() {
        tun?.close()
        tun = null
    }

    /**
     * Без исключения из оптимизации батареи система в Doze игнорирует wake lock и режет
     * приложению сеть, поэтому статус нужен в логе рядом с моментом отвала.
     */
    private fun logEnvironment() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        ProxyStore.log(
            "Окружение: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, " +
                "батарея-исключение=${pm.isIgnoringBatteryOptimizations(packageName)}, " +
                "doze=${pm.isDeviceIdleMode}"
        )
    }

    /**
     * Метка живого процесса. Обрыв этих строк - точный момент, когда процесс заморозили
     * или убили: остальной лог в этот момент уже молчит, и отличить одно от другого
     * иначе нечем.
     */
    /**
     * Watchdog живости туннеля. У здорового WG re-key держит handshake свежим
     * каждые ~2 мин даже при полном бездействии пользователя (keepalive 25 c), так
     * что протухший handshake - признак мёртвого, а не тихого канала (CGNAT заспал
     * NAT-mapping, провайдер снёс аллокацию и т.п.).
     *
     * Двухступенчато: сначала лёгкий [ProxyEngine.wake] (пересоздать аллокации стримов),
     * не ожил за окно - мягкий рецикл аллокаций [ProxyEngine.reconnect] без teardown
     * туннеля, и только если и он не помог (следующий круг) - полный перезапуск
     * сессии [restartSession].
     *
     * Сквозь Doze не смотрим: там процесс заморожен и протухший handshake - это норма,
     * а рестарт на фоне сна рванул бы живой канал.
     */
    private suspend fun watchdog(session: Long) {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        var kickPending = false
        var reconnectTried = false
        var firstHandshakeLogged = false
        while (isCurrent(session)) {
            delay(WATCHDOG_TICK_MS)
            if (!isCurrent(session)) return
            if (pm.isDeviceIdleMode) {
                // Сквозь Doze не смотрим: процесс заморожен, протухший handshake там
                // норма, а рестарт на фоне сна рванул бы живой канал.
                kickPending = false
                continue
            }
            val rtcActive = RtcMethod.isRtc(prefs.clientConfigFlow.first().rtcMethod)
            if (rtcActive && !olcEngine.isBusy && pendingRetryTarget.get() == 0L) {
                restartSession("RTC-соединение разорвано")
                return
            }
            if (rtcActive) continue
            val health = engine.tunnelHealth()
            if (health.up && health.handshakeAgeSec < 0) {
                if (!firstHandshakeLogged) {
                    firstHandshakeLogged = true
                    ProxyStore.log(
                        "Туннель: первый handshake не произошёл (wg rx=${health.rxBytes} tx=${health.txBytes})",
                        LogLevel.Warning
                    )
                }
            } else {
                firstHandshakeLogged = false
            }
            val d = TunnelWatchdog.decide(health.up, health.handshakeAgeSec, kickPending)
            kickPending = d.kickPending
            when (d.action) {
                TunnelWatchdog.Action.Healthy, TunnelWatchdog.Action.Waiting -> reconnectTried = false
                TunnelWatchdog.Action.Kick -> {
                    ProxyStore.log(
                        "Туннель завис (handshake ${health.handshakeAgeSec} с) - пинок ядру",
                        LogLevel.Warning
                    )
                    engine.wake()
                }
                TunnelWatchdog.Action.Restart -> {
                    // Мягкая ступень один раз за эпизод протухания: VK держит кулдаун
                    // аллокаций до 3 минут, и полный рестарт на мёртвой квоте просто
                    // жжёт персону. Без noteRestart/restartPending: это не полный
                    // рестарт, шторм-гейт про него ничего знать не должен.
                    if (!reconnectTried) {
                        reconnectTried = true
                        ProxyStore.log(
                            "Туннель не ожил (handshake ${health.handshakeAgeSec} с) - мягкий рецикл аллокаций",
                            LogLevel.Warning
                        )
                        engine.reconnect("")
                    } else {
                        ProxyStore.log(
                            "Туннель не ожил и после рецикла (handshake ${health.handshakeAgeSec} с) - перезапуск сессии",
                            LogLevel.Warning
                        )
                        restartSession("туннель не ожил (handshake ${health.handshakeAgeSec} с)")
                        return
                    }
                }
            }
        }
    }

    /**
     * Полный перезапуск сессии: [reason] - почему (протухший туннель watchdog'а,
     * возврат сети на мёртвом ядре). Новая заявка - как у пользовательского START,
     * хвост старой сессии (heartbeat, watchdog, tun) сам свернётся по неактуальности.
     *
     * false - рестарт уже идёт: watchdog и возврат сети могли сработать вместе.
     */
    private fun restartSession(reason: String): Boolean {
        if (stopping) return false
        if (!restartPending.compareAndSet(false, true)) return false
        // Назначенный медленный повтор устарел: сессию поднимаем немедленно.
        pendingRetryTarget.set(0)
        val storm = noteRestart()
        ProxyStore.starting()
        val previous = session
        val next = engine.newSession()
        session = next
        scope.launch {
            try {
                if (storm) {
                    // Пауза ДО остановки старого ядра: держим restartPending, чтобы
                    // параллельные заявки (watchdog, handover) не плодили корутины.
                    ProxyStore.log(
                        "Частые переподключения - пауза ${STORM_PAUSE_MS / 1000} с перед повтором"
                    )
                    delay(STORM_PAUSE_MS)
                    if (stopping || !isCurrent(next)) return@launch
                }
                engine.stop(previous)
                olcEngine.stop()
                releaseSessionOf(next)
                startSession(next, fresh = false, retryReason = reason)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProxyStore.log(
                    "Переподключение не удалось: ${e.stackTraceToString()}",
                    LogLevel.Error
                )
                // Намерение оставляем: протухший туннель - не повод выключать прокси
                // до ручного нажатия, иначе рандомный обрыв превращался в ручное включение.
                stopTransient("Переподключение не удалось: ${e.message}")
            } finally {
                restartPending.set(false)
            }
        }
        return true
    }

    /** Метки рестартов в скользящем окне. true - серия слишком частая, нужен гейт. */
    @Synchronized
    private fun noteRestart(): Boolean {
        val now = SystemClock.elapsedRealtime()
        restartTimes.removeAll { now - it > STORM_WINDOW_MS }
        restartTimes.add(now)
        return restartTimes.size >= STORM_THRESHOLD
    }

    @Synchronized
    private fun clearRestartStorm() {
        restartTimes.clear()
    }

    private suspend fun heartbeat(session: Long) {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        while (isCurrent(session)) {
            delay(HEARTBEAT_MS)
            if (!isCurrent(session)) return
            val slept = (SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()) / 1000
            ProxyStore.log(
                "hb up=${SystemClock.elapsedRealtime() / 1000}s сон=${slept}s doze=${pm.isDeviceIdleMode}",
                LogLevel.Plain
            )
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        // Без таймаута: сессия живёт дольше суток, release гарантирован в shutdown.
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Freefy::Session").apply { acquire() }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    /**
     * Пересоздание сессии после ошибки ядра. Первые [CONNECT_RETRIES_MAX] попыток -
     * быстрые (пауза `база * номер попытки`), дальше - медленный цикл с растущей
     * паузой до [CONNECT_RETRY_SLOW_MAX_MS]: сеть может вернуться и через ночь, и
     * прокси обязан подняться сам, пока пользователь его не выключил. Счётчик
     * сбрасывается при установлении соединения. Для мёртвой ссылки на звонок и
     * переполненного звонка вечная фаза - штатный путь; мгновенный ретрей жёг бы
     * персону VK впустую, поэтому пауза медленная.
     *
     * false - повтор уже назначен на эту сессию: дублирующую ошибку ждём молча.
     */
    private fun scheduleConnectRetry(target: Long, error: String): Boolean {
        if (!pendingRetryTarget.compareAndSet(0, target)) {
            // Флаг держит устаревшую сессию: её ошибка успела раньше, чем повтор
            // успел сработать. Текущей сессии повтор нужен не меньше - чистим.
            val holder = pendingRetryTarget.get()
            if (holder == target || !pendingRetryTarget.compareAndSet(holder, target)) return false
        }
        connectRetries += 1
        val attempt = connectRetries
        val delayMs = when {
            isRtcPeerWaitError(error) -> RTC_PEER_WAIT_RETRY_DELAY_MS
            attempt <= CONNECT_RETRIES_MAX && isTransientConnectError(error) ->
                CONNECT_RETRY_DELAY_MS * attempt
            attempt <= CONNECT_RETRIES_MAX -> RUNTIME_RETRY_DELAY_MS * attempt
            else -> {
                // Удвоения с потолком: в WG-режиме каждая попытка - это establish()
                // системного интерфейса, ежеминутный всю ночь - расточительно.
                val shift = (attempt - CONNECT_RETRIES_MAX - 1).coerceAtMost(SLOW_BACKOFF_CAP_SHIFT)
                minOf(CONNECT_RETRY_SLOW_BASE_MS shl shift, CONNECT_RETRY_SLOW_MAX_MS)
            }
        }
        scope.launch {
            try {
                val label = if (attempt <= CONNECT_RETRIES_MAX) "$attempt/$CONNECT_RETRIES_MAX" else "медленный цикл"
                ProxyStore.log(
                    "Сессия оборвалась ($error) - автоповтор $label через ${delayMs / 1000} с",
                    LogLevel.Warning
                )
                // Пока сети нет, лок ничего не покупает: CPU пусть спит, попытку при
                // возврате сети всё равно дёрнет NetworkHandoverMonitor.
                releaseWakeLock()
                delay(delayMs)
                if (stopping) return@launch
                // Свой повтор: чужой (назначенный на новую сессию) сам по себе жив.
                if (!pendingRetryTarget.compareAndSet(target, 0)) return@launch
                if (!isCurrent(target)) return@launch
                ProxyStore.starting()
                val previous = this@ProxyService.session
                val next = engine.newSession()
                this@ProxyService.session = next
                engine.stop(previous)
                olcEngine.stop()
                releaseSessionOf(next)
                startSession(next, fresh = false, retryReason = error)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProxyStore.log("Авто-переподключение не удалось: ${e.stackTraceToString()}", LogLevel.Error)
                // Намерение не снимаем: сбой рестарта - не повод выключать прокси
                // насовсем, иначе разовый сбой сети превращался в ручное включение.
                stopTransient("Соединение не восстановилось: ${e.message}")
            }
        }
        return true
    }

    /**
     * Авто-попытка сорвалась не по вине настроек (системный отказ establish, сбой
     * ядра): остаёмся в Error с живым намерением, следующий тик назначит повтор.
     * fail() тут снимал бы proxyDesired - и разовый отказ системы выключал бы VPN.
     */
    private fun retryAfterStartFailure(target: Long, message: String) {
        if (stopping) return
        ProxyStore.log(message, LogLevel.Error)
        ProxyStore.setPhase(ProxyPhase.Error, 0, 0, message)
        maybeFallbackAnonThreads(target, message)
        scheduleConnectRetry(target, message)
    }

    @Synchronized
    private fun maybeFallbackAnonThreads(target: Long, error: String): Boolean {
        if (!isCurrent(target) || anonFallback) return false
        val attempt = anonAttempt ?: return false
        if (attempt.session != target || attempt.threads <= ClientConfig.ANON_FALLBACK_THREADS) return false
        if (isTerminalError(error)) return false
        anonFallback = true
        ProxyStore.log(
            "Анонимно: ${attempt.threads} потоков не поднялись ($error) - переходим на ${ClientConfig.ANON_FALLBACK_THREADS}",
            LogLevel.Warning
        )
        return true
    }

    /** Связь оборвалась на установлении (потоки не пришли) - лечится пересозданием сессии. */
    private fun isTransientConnectError(error: String): Boolean =
        TRANSIENT_CONNECT_ERROR.containsMatchIn(error)

    /** Сервер держит прошлую сессию в комнате ~3 минуты; частые пробы только продлевают это. */
    private fun isRtcPeerWaitError(error: String): Boolean =
        RTC_PEER_WAIT_ERROR.containsMatchIn(error)

    /**
     * Ошибка, после которой повтор ничего не изменит: битая ссылка на звонок,
     * закончившийся звонок, отсутствующий провайдер. Всё остальное (обрыв сети,
     * паника в релее, мёртвый TURN, резолв на смене сети) имеет смысл попробовать
     * ещё раз.
     */
    private fun isTerminalError(error: String): Boolean = TERMINAL_ERROR.containsMatchIn(error)

    /**
     * Сворачивает сессию и сервис, не снимая намерение пользователя. Основной путь
     * устойчивости теперь ведут [scheduleConnectRetry] и [restartSession], которые
     * сервис не глушат; сюда доходят только углы, где жить дальше нельзя (запрет
     * foreground, мёртвая корутина рестарта).
     *
     * Фаза остаётся в [ProxyPhase.Error] намеренно: это сигнал «нашего» обрыва, по
     * которому открытие приложения поднимает VPN заново (ProxyViewModel.onForeground),
     * и одновременно честное состояние кнопки. [ProxyStore.finish] её не сбрасывает.
     */
    private fun stopTransient(message: String): Boolean {
        if (stopping) return false
        stopping = true
        ProxyStore.log(message, LogLevel.Error)
        shutdown(message)
        ProxyStore.setPhase(ProxyPhase.Error, 0, 0, message)
        stopSelf(lastStartId)
        return false
    }

    /** Всегда false - удобно возвращать из веток, где сессия не состоялась. */
    private fun fail(message: String): Boolean {
        // Уже гасимся - об отменённой сессии сообщать нечего.
        if (stopping) return false
        stopping = true
        // Сессия не состоялась по своей вине (конфиг, отказ системы) - восстанавливать
        // нечего: без вмешательства пользователя следующая попытка упрётся в то же самое.
        prefs.setProxyDesired(false)
        ProxyStore.log(message, LogLevel.Error)
        ProxyStore.fail(message)
        shutdown(message)
        stopSelf(lastStartId)
        return false
    }

    /**
     * Сворачивает сессию. Зовётся из обработки STOP, а не только из [onDestroy]:
     * пока tun поднят, система держит `VpnService` забинденным, и `stopSelf` его
     * не уничтожает - надеясь на `onDestroy`, мы оставляли бы ядро крутиться с
     * открытой копией дескриптора, а тот держал бы VPN, а VPN - сервис.
     *
     * Идемпотентна: STOP и следующий за ним onDestroy не должны гасить дважды.
     */
    @Synchronized
    private fun shutdown(reason: String) {
        if (!shutdownDone.compareAndSet(false, true)) return
        stopping = true
        pendingRetryTarget.set(0)
        val session = this.session
        notifier.close()
        // Причина обязательна: по логу после гибернации надо отличать команду пользователя
        // от ошибки ядра и от отзыва VPN системой.
        ProxyStore.log("Остановка: $reason")
        prefs.setCleanExit(true)
        ProxyStore.finish()
        // RTC-мост держит копию tun-дескриптора: сначала снимаем её, иначе Android
        // не отпустит VPN-маршруты после закрытия нашей копии в releaseAll().
        olcEngine.stopNow()
        releaseAll()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Процессный scope движка: onDestroy и onStartCommand блокировать нельзя, а
        // свой scope сервис вот-вот отменит. Гасим именно свою сессию - ядро уже могло
        // перейти к следующей. Этим же снимается заявка, не дошедшая до ядра.
        engine.stopAsync(session)
        olcEngine.stopNow()
    }

    /**
     * Ресурсы сессии [session] - слушающий порт раздачи и tun. Чужие не трогает:
     * следующая сессия могла уже поднять свои, и она же их и освободит.
     */
    @Synchronized
    private fun releaseSessionOf(session: Long) {
        if (isCurrent(session)) releaseAll()
    }

    /**
     * Безусловно - сервис уходит и обязан отпустить всё.
     *
     * Свою копию fd отпускаем сразу, не дожидаясь ядра: `Mobile.stop` ждёт сессию (в
     * туннеле - секунды), а зависни он совсем - интерфейс остался бы поднятым до
     * смерти процесса. Ядро продолжает писать в свою копию, она валидна.
     */
    @Synchronized
    private fun releaseAll() {
        network.unregister()
        socks5?.stop()
        socks5 = null
        closeTun()
    }

    /**
     * VPN перехватило другое приложение (или пользователь отключил его в системных
     * настройках). Дефолт зовёт `stopSelf` мимо [shutdown] - ядро осталось бы крутиться
     * с открытой копией tun-дескриптора. Намерение снимаем: восстанавливать сессию,
     * которую только что отобрали, значит драться с системой.
     */
    override fun onRevoke() {
        prefs.setProxyDesired(false)
        ProxyStore.log("VPN отключён системой", LogLevel.Warning)
        shutdown("VPN отозван системой")
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        super.onDestroy()
        shutdown("сервис уничтожен")
        // Регистрация могла не состояться, если onCreate упал раньше.
        runCatching { unregisterReceiver(screenOn) }
        scope.cancel()
        // Финальная запись статистики (независимо от причины смерти сервиса).
        StatsCollector.stop()
    }

    private data class AnonAttempt(val session: Long, val threads: Int)

    private companion object {
        // Тот же порог, что у гэп-детектора ядра: сон короче аллокации переживают.
        const val DEEP_SLEEP_KICK_MS = 60_000L
        const val HEARTBEAT_MS = 60_000L
        /** Тик watchdog'а живости туннеля. Пороги протухания - в [TunnelWatchdog]. */
        const val WATCHDOG_TICK_MS = 15_000L
        // Шторм рестартов: обрывы сети не дают TURN-аллокациям освободиться, и VK
        // режет квоту (486). Окно/порог/пауза - мягкий гейт только для серийной
        // перезапуска; одиночная смена сети восстанавливается мгновенно.
        const val STORM_WINDOW_MS = 10 * 60_000L
        const val STORM_THRESHOLD = 3
        const val STORM_PAUSE_MS = 90_000L
        // `connect timeout`/`no stream connected` - потоки TURN не пришли в дедлайн
        // ядра; `all TURN candidates failed`/`TURN allocate`/`resolve peer addr` -
        // сетевой обрыв, типично сразу после смены сети. Такие ошибки лечатся
        // быстрым повтором, в отличие от терминальных (см. TERMINAL_ERROR).
        private val TRANSIENT_CONNECT_ERROR = Regex(
            "(?i)connect timeout|no stream connected|all TURN candidates failed" +
                "|TURN allocate|resolve peer addr" +
                "|wait for peer epoch|read welcome"
        )
        // Решения, которым повтор не помогает: бан анонима ВК, непроходимая капча
        // (персоны уже пережжены ядром), отсутствующий провайдер. Умершая ссылка
        // на звонок (INVALID_JOIN_LINK) и переполненный звонок (CALL_FULL) тут НЕ
        // живут: после обрыва звонок ВК сам закрывается и ссылка «умирает», но
        // слоты освобождаются, а после импорта новой ссылки следующий тик
        // поднимает VPN сам - гасить сервис за это нельзя.
        private val RTC_PEER_WAIT_ERROR = Regex("(?i)wait for peer epoch|read welcome")
        private val TERMINAL_ERROR = Regex(
            "(?i)ANON_BLOCKED|FATAL_CAPTCHA_FAILED_NO_STREAMS" +
                "|no links configured|unknown provider|provider init"
        )
        /** Быстрые автоповторы на один пользовательский старт; после них - медленный цикл. */
        const val CONNECT_RETRIES_MAX = 3
        /** Базовая пауза до автоповтора транзиентной ошибки: `delay * номер попытки`. */
        const val CONNECT_RETRY_DELAY_MS = 6_000L
        /** Прошлая RTC-сессия живёт в комнате ~3 минуты; частая проба мешает ей закрыться. */
        const val RTC_PEER_WAIT_RETRY_DELAY_MS = 210_000L
        /** Пауза для остальных ошибок: их причина обычно дольше живёт, чем сеть. */
        const val RUNTIME_RETRY_DELAY_MS = 20_000L
        /** База паузы медленного цикла автоповторов (после бюджета быстрых). */
        const val CONNECT_RETRY_SLOW_BASE_MS = 60_000L
        /** Потолок паузы медленного цикла. */
        const val CONNECT_RETRY_SLOW_MAX_MS = 600_000L
        /** Удвоений паузы медленного цикла до потолка: 60с, 120с, 240с, 480с, дальше 600с. */
        const val SLOW_BACKOFF_CAP_SHIFT = 4
        // Токен ВК живёт сутки; после 20 ч обновляем его тихо в фоне (vkTokenKeeper),
        // мёртвый сначала даёт одну короткую тихую попытку у старта. Тихие попытки
        // идут не чаще раза в 15 минут (backoff против дёрганья VK ID).
        const val VK_TOKEN_REFRESH_AFTER_MS = 20 * 60 * 60 * 1000L
        const val VK_TOKEN_LIVE_MS = 24 * 60 * 60 * 1000L
        const val VK_SILENT_RETRY_MS = 15 * 60_000L
        /** Бюджет тихой попытки у старта: мёртвый токен не должен держать подключение. */
        const val VK_SILENT_BUDGET_MS = 20_000L
        /** Бюджет фоновой тихой попытки: старт ничего не блокирует, можно не спешить. */
        const val VK_SILENT_BG_BUDGET_MS = 45_000L
        /** Период проверки возраста токена у живой сессии. */
        const val VK_TOKEN_KEEPER_PERIOD_MS = 60 * 60_000L
        /** Сколько ждём автонажатие, прежде чем показать окно входа в приложении. */
        const val VK_BROWSER_FALLBACK_MS = 20_000L
    }
}
