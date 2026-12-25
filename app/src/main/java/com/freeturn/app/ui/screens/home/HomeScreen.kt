@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.freeturn.app.ui.screens.home

import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.freeturn.app.R
import com.freeturn.app.data.config.RtcMethod
import com.freeturn.app.data.config.SplitTunnelMode
import com.freeturn.app.ui.components.SettingsContentMaxWidth
import com.freeturn.app.ui.components.SnowfallOverlay
import com.freeturn.app.ui.components.newYearSnowCap
import com.freeturn.app.data.HapticUtil
import com.freeturn.app.domain.UpdateState
import com.freeturn.app.domain.ping.PingState
import com.freeturn.app.domain.share.MySubscription
import com.freeturn.app.ui.screens.splittunnel.SplitTunnelModal
import com.freeturn.app.ui.util.hapticClickable
import com.freeturn.app.ui.components.WallpaperBackdrop
import com.freeturn.app.domain.wallpaper.WallpaperStore
import com.freeturn.app.domain.proxy.ProxyPhase
import com.freeturn.app.viewmodel.proxy.ProxyViewModel
import com.freeturn.app.viewmodel.settings.SettingsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.freeturn.app.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Главный экран (собирает состояния, держит системные ланчеры и чистые компоненты). */
@Composable
fun HomeScreen(
    settingsViewModel: SettingsViewModel,
    proxyViewModel: ProxyViewModel,
    onOpenServerSettings: (String) -> Unit,
    onAddServer: () -> Unit,
    onFixLink: () -> Unit = {},
    onOpenPay: () -> Unit = {},
    onOpenStats: () -> Unit = {}
) {
    val context = LocalContext.current
    val status by proxyViewModel.status.collectAsStateWithLifecycle()
    val uptimeText = rememberProxyUptime(status.connectedSince)
    val clientConfig by settingsViewModel.clientConfig.collectAsStateWithLifecycle()
    val updateState by settingsViewModel.updateState.collectAsStateWithLifecycle()
    val suppressUpdatePrompt by settingsViewModel.suppressUpdatePrompt.collectAsStateWithLifecycle()
    val updateDismissal by settingsViewModel.updateDismissal.collectAsStateWithLifecycle()
    val appNotice by settingsViewModel.appNotice.collectAsStateWithLifecycle()
    val privacyMode by settingsViewModel.privacyMode.collectAsStateWithLifecycle()
    val effectiveDecor by settingsViewModel.effectiveDecor.collectAsStateWithLifecycle()
    val serversSnapshot by settingsViewModel.serversSnapshot.collectAsStateWithLifecycle()
    val subscription by settingsViewModel.subscription.collectAsStateWithLifecycle()
    val serverPings by settingsViewModel.serverPings.collectAsStateWithLifecycle()
    // Пользовательский фон (фото/GIF) для главного экрана; файл в private-catalog.
    val wallpaperScrim by settingsViewModel.homeWallpaperScrim.collectAsStateWithLifecycle()
    val wallpaperLight by settingsViewModel.homeWallpaperLight.collectAsStateWithLifecycle()
    val wallpaperBlur by settingsViewModel.homeWallpaperBlur.collectAsStateWithLifecycle()

    // Автообновление срока подписки и проверка обновления приложения: сразу при
    // возврате на экран (каждый вход в приложение) и периодически, пока экран виден.
    // Раньше обновление шло только при старте - плашка об обновлении не появлялась
    // при повторных заходах без полного перезапуска.
    val lifecycleOwner = LocalLifecycleOwner.current
    // Версия, для которой диалог обновления отклонён; сбрасывается при каждом входе.
    val dismissedUpdateVersion = rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Каждый вход: сбрасываем "отложено" и заново проверяем обновление,
            // чтобы плашка появлялась при любом заходе в приложение.
            dismissedUpdateVersion.value = null
            settingsViewModel.recheckUpdateSilently()
            settingsViewModel.refreshNotice()
            while (true) {
                settingsViewModel.refreshSubscription()
                delay(HomeSubscriptionRefreshMillis)
            }
        }
    }

    // Отложенная пользователем плашка обновления: та же версия не показывается 6 часов
    // с момента отложения. Новая версия показывает плашку сразу.
    val updatePromptSnoozed = (updateState as? UpdateState.Available)?.let { available ->
        updateDismissal?.let { dismissed ->
            dismissed.version == available.version &&
                System.currentTimeMillis() - dismissed.atMillis < UpdatePromptSnoozeMillis
        } ?: false
    } ?: false

    RequestStartupPermissions(settingsViewModel)

    val showSplitSheet = rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Нижний лист серверов (всегда виден).
    val sheetScaffoldState = rememberBottomSheetScaffoldState(
        bottomSheetState = rememberBottomSheetState(
            initialValue = SheetValue.PartiallyExpanded,
            enabledValues = setOf(SheetValue.PartiallyExpanded, SheetValue.Expanded)
        )
    )
    // Запрос VPN-разрешения для WireGuard.
    val wireGuardPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (VpnService.prepare(context) == null) {
            proxyViewModel.start()
        }
    }

    fun startProxyWithTunnel() {
        if (RtcMethod.isRtc(clientConfig.rtcMethod) || clientConfig.wireGuardActive) {
            val vpnIntent: Intent? = VpnService.prepare(context)
            if (vpnIntent != null) {
                wireGuardPermissionLauncher.launch(vpnIntent)
                return
            }
        }
        proxyViewModel.start()
    }

    val sheetColor = MaterialTheme.colorScheme.surfaceContainerLow

    // Без серверов: Scaffold с приглашением добавить. Не загружен: пустое тело.
    when {
        !serversSnapshot.loaded ->
            Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding))
            }

        serversSnapshot.list.isEmpty() ->
            Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
                HomeEmptyState(
                    onAddServer = {
                        HapticUtil.perform(context, HapticUtil.Pattern.CLICK)
                        onAddServer()
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                )
            }

        else -> BottomSheetScaffold(
            scaffoldState = sheetScaffoldState,
            sheetPeekHeight = 112.dp,
            sheetContainerColor = sheetColor,
            sheetContent = {
                ServersSheetContent(
                    snapshot = serversSnapshot,
                    privacyMode = privacyMode,
                    callLink = clientConfig.vkLink,
                    // Правка ссылки только пока прокси стоит (новая комната = реконнект).
                    callLinkLocked = status.busy,
                    onApplyServer = { id ->
                        settingsViewModel.applyServer(id)
                        scope.launch { sheetScaffoldState.bottomSheetState.partialExpand() }
                    },
                    onOpenServerSettings = { id ->
                        // Сворачиваем лист перед уходом в настройки.
                        scope.launch { sheetScaffoldState.bottomSheetState.partialExpand() }
                        onOpenServerSettings(id)
                    },
                    onSaveCallLink = { settingsViewModel.setActiveVkLink(it) },
                    pings = serverPings,
                    onCheckAllPings = settingsViewModel::checkAllPings
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                // Фон: слоты выключен/включён VPN или случайный из папки + вуали/размытие.
                val wallpaperRandom by settingsViewModel.wallpaperRandom.collectAsStateWithLifecycle()
                val vpnActive = status.phase == ProxyPhase.Connected
                // Тихие переподключения ядра фазу не меняют - ловим их счётчиком.
                val reconnectSeq by proxyViewModel.reconnectSeq.collectAsStateWithLifecycle()
                // Каждый перевод тумблера VPN и каждое переподключение - свежее
                // случайное фото/GIF (если режим включён).
                LaunchedEffect(vpnActive, wallpaperRandom, reconnectSeq) {
                    if (wallpaperRandom) settingsViewModel.randomizeWallpaper(context)
                }
                // Новый random_* пишется асинхронно: пересобираем активный файл,
                // когда запись подтвердилась, а не на каждой recomposition.
                val wallpaperVersion by settingsViewModel.wallpaperVersion.collectAsStateWithLifecycle()
                val wallFile = remember(wallpaperVersion, vpnActive, wallpaperRandom) {
                    WallpaperStore.activeFile(context, vpnActive, preferRandom = wallpaperRandom)
                }
                // Режим вписывания (растянуть/обрезать/целиком) - из настроек фона.
                val wallpaperFit by settingsViewModel.wallpaperFit.collectAsStateWithLifecycle()
                val wallpaperVideoSound by settingsViewModel.wallpaperVideoSound.collectAsStateWithLifecycle()
                if (wallFile != null) {
                    WallpaperBackdrop(
                        file = wallFile,
                        fit = wallpaperFit,
                        videoSound = wallpaperVideoSound,
                        scrimDark = wallpaperScrim,
                        scrimLight = wallpaperLight,
                        blur = wallpaperBlur,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                // Новогодний снег поверх фона (штатного и пользовательского),
                // но под контентом: управляется тумблером «Сезонный декор».
                SnowfallOverlay(enabled = effectiveDecor, modifier = Modifier.fillMaxSize())
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = SettingsContentMaxWidth)
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    appNotice?.let { notice ->
                        NoticeBanner(
                            text = notice.text,
                            onDismiss = { settingsViewModel.dismissNotice() }
                        )
                        Spacer(Modifier.padding(bottom = Spacing.sm))
                    }
                    ConnectionHero(
                        status = status,
                        uptimeText = uptimeText,
                        decorEnabled = effectiveDecor,
                        rtcActive = RtcMethod.isRtc(clientConfig.rtcMethod),
                        onToggle = {
                            // Любая непокоящаяся фаза (включая капчу и старт) - остановка.
                            if (status.busy) {
                                HapticUtil.perform(context, HapticUtil.Pattern.TOGGLE_OFF)
                                proxyViewModel.stop()
                            } else {
                                HapticUtil.perform(context, HapticUtil.Pattern.TOGGLE_ON)
                                startProxyWithTunnel()
                            }
                            settingsViewModel.refreshSubscription()
                        },
                        onFixLink = onFixLink
                    )
                    // «Осталось N дней» - ровно по центру между пилюлей потоков и статистикой.
                    SubscriptionHint(
                        subscription = subscription,
                        onOpenPay = onOpenPay,
                        modifier = Modifier.padding(top = Spacing.sm)
                    )
                    // Кнопка статистики (график трафика + время, локальные данные).
                    StatsButton(
                        onOpenStats,
                        festive = effectiveDecor,
                        modifier = Modifier.padding(top = Spacing.lg)
                    )
                    val activeId = serversSnapshot.activeId
                    if (activeId != null) {
                        PingStatusButton(
                            state = serverPings[activeId],
                            onClick = { settingsViewModel.checkServerPing(activeId) },
                            festive = effectiveDecor,
                            modifier = Modifier.padding(top = Spacing.sm)
                        )
                    }
                }

                HomeModeSwitcher(
                    method = clientConfig.rtcMethod,
                    enabled = status.phase != ProxyPhase.Starting && status.phase != ProxyPhase.Connecting,
                    festive = effectiveDecor,
                    onSelect = settingsViewModel::applyBypassMode,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = Spacing.xs, start = Spacing.lg, end = Spacing.lg)
                )

                // Индикатор split-tunneling (только для WG).
                if (clientConfig.wireGuardActive) {
                    SplitTunnelButton(
                        splitActive = clientConfig.splitTunnelMode != SplitTunnelMode.ALL,
                        festive = effectiveDecor,
                        onClick = {
                            HapticUtil.perform(context, HapticUtil.Pattern.CLICK)
                            showSplitSheet.value = true
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = Spacing.md)
                    )
                }
            }
        }
    }

    if (showSplitSheet.value) {
        SplitTunnelModal(
            mode = clientConfig.splitTunnelMode,
            apps = clientConfig.splitTunnelApps,
            locked = status.busy,
            onModeChange = settingsViewModel::setSplitTunnelMode,
            onAppsChange = settingsViewModel::setSplitTunnelApps,
            onDismiss = { showSplitSheet.value = false },
            containerColor = sheetColor
        )
    }

    UpdateDialogs(
        updateState = updateState,
        suppressAvailablePrompt = suppressUpdatePrompt || updatePromptSnoozed,
        dismissedVersion = dismissedUpdateVersion.value,
        onDismissVersion = { dismissedUpdateVersion.value = it },
        onSnooze = settingsViewModel::snoozeUpdatePrompt,
        onDownload = settingsViewModel::downloadUpdate,
        onInstall = settingsViewModel::installUpdate,
        onReset = settingsViewModel::resetUpdateState
    )
}

private const val SubscriptionWarnDays = 7L

/** Период живого опроса срока подписки на главном экране. */
private const val HomeSubscriptionRefreshMillis = 60_000L

/** Отложенную плашку обновления не показываем повторно 6 часов. */
private const val UpdatePromptSnoozeMillis = 6L * 60 * 60 * 1000

private val SubscriptionDateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    .withZone(ZoneId.systemDefault())

private fun daysWord(n: Long): String = when {
    n % 10L == 1L && n % 100L != 11L -> "день"
    n % 10L in 2L..4L && n % 100L !in 12L..14L -> "дня"
    else -> "дней"
}

/** Кнопка открытия экрана статистики (трафик + время работы, хранится локально). */
@Composable
private fun StatsButton(
    onOpenStats: () -> Unit,
    festive: Boolean,
    modifier: Modifier = Modifier
) {
    // Полупрозрачная капсула с обводкой - в паре с «Проверить пинг».
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)),
        onClick = onOpenStats,
        modifier = modifier.newYearSnowCap(festive, CircleShape, charmIndex = 0)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)
        ) {
            Icon(
                painterResource(R.drawable.chart_24px),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(Spacing.sm))
            Text(stringResource(R.string.stats_home))
        }
    }
}

/** Напоминание о подписке (дата + остаток дней); клик открывает экран продления. */
@Composable
private fun SubscriptionHint(
    subscription: MySubscription?,
    onOpenPay: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (subscription == null || !subscription.found) return
    val nowSec = Instant.now().epochSecond
    val unlimited = subscription.expiresEpoch == null && !subscription.expired
    if (unlimited) return
    val expired = subscription.expired || (subscription.expiresEpoch ?: 0L) <= nowSec
    val daysLeft = subscription.expiresEpoch?.let { ((it - nowSec + 86399L) / 86400L).coerceAtLeast(0L) }
    val warn = !expired && (daysLeft ?: 0L) <= SubscriptionWarnDays
    val color = when {
        expired -> MaterialTheme.colorScheme.error
        warn -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val text = buildString {
        if (expired) {
            append("Срок подписки истёк")
        } else {
            val until = subscription.expiresEpoch ?: return@buildString
            // Только остаток до конца подписки, ровно одна строка: даты уходят в
            // «Оплату» вместе с вариантами продления.
            append("Осталось ")
            append(daysLeft)
            append(' ')
            daysLeft?.let { append(daysWord(it)) }
        }
    }
    if (text.isBlank()) return
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = color,
        // Кликабельна только при ограниченном сроке - ранние return выше отсеяли
        // отсутствующий и бессрочный случаи, поэтому дублей навигации здесь нет.
        modifier = modifier.hapticClickable { onOpenPay() }
    )
}

/** Быстрая проверка пинга активного сервера с главного экрана. */
@Composable
private fun PingStatusButton(
    state: PingState?,
    onClick: () -> Unit,
    festive: Boolean,
    modifier: Modifier = Modifier
) {
    // Полупрозрачная капсула с обводкой - как у пилюли потоков, но насквозь видна.
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)),
        onClick = onClick,
        modifier = modifier.newYearSnowCap(festive, CircleShape, charmIndex = 1)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)
        ) {
        when (state) {
            PingState.Checking -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp).width(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(stringResource(R.string.ping_checking))
            }
            is PingState.Ok -> {
                Icon(
                    painterResource(R.drawable.wifi_24px),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(Spacing.xs))
                Text(stringResource(R.string.ping_ms, state.ms))
            }
            PingState.Fail -> {
                Icon(
                    painterResource(R.drawable.wifi_24px),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.width(Spacing.xs))
                Text(stringResource(R.string.ping_fail), color = MaterialTheme.colorScheme.error)
            }
            null -> {
                Icon(
                    painterResource(R.drawable.wifi_24px),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(Spacing.xs))
                Text(stringResource(R.string.ping_check))
            }
        }
    }
}
}

/** Объявление сервера (текст правится на сервере, без пересборки приложения). */
@Composable
private fun NoticeBanner(text: String, onDismiss: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            .widthIn(max = SettingsContentMaxWidth)
    ) {
        Row(
            modifier = Modifier.padding(
                start = Spacing.md,
                top = Spacing.sm,
                bottom = Spacing.sm,
                end = Spacing.xs
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.notice_dismiss))
            }
        }
    }
}
