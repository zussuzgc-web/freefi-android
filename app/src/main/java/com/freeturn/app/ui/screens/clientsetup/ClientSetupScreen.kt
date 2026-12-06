@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.freeturn.app.ui.screens.clientsetup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeturn.app.R
import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.config.RtcMethod
import com.freeturn.app.data.HapticUtil
import com.freeturn.app.ui.components.SettingsContentMaxWidth
import com.freeturn.app.ui.theme.Spacing
import com.freeturn.app.viewmodel.server.ServerViewModel
import com.freeturn.app.viewmodel.settings.SettingsViewModel
import kotlinx.coroutines.delay

@Composable
fun ClientSetupScreen(
    settingsViewModel: SettingsViewModel,
    serverViewModel: ServerViewModel,
    // null = активный сервер; не-null = конкретный сервер по id (Settings-флоу).
    serverId: String? = null,
    onBack: (() -> Unit)? = null,
    // VK-ссылка не заполнена -> вход в чат поддержки (Настройки -> Поддержка).
    onOpenSupport: () -> Unit = {}
) {
    val snapshot by settingsViewModel.serversSnapshot.collectAsStateWithLifecycle()
    val activeClient by settingsViewModel.clientConfig.collectAsStateWithLifecycle()
    val sshConfig by serverViewModel.sshConfig.collectAsStateWithLifecycle()
    val activeProxyListen by settingsViewModel.proxyListen.collectAsStateWithLifecycle()
    val privacyMode by settingsViewModel.privacyMode.collectAsStateWithLifecycle()

    // Источник данных: конкретный сервер по id либо активный.
    val server = serverId?.let { id -> snapshot.list.firstOrNull { it.id == id } }
    val saved = server?.client ?: activeClient
    val effSshIp = server?.ssh?.ip ?: sshConfig.ip
    val effProxyListen = server?.proxyListen ?: activeProxyListen

    // Единая точка записи client-конфига: сервер by-id либо активный.
    fun clientEdit(transform: (ClientConfig) -> ClientConfig) {
        if (serverId != null) {
            settingsViewModel.updateServerClient(serverId, transform)
        } else {
            settingsViewModel.saveClientConfig(transform(settingsViewModel.clientConfig.value), snapshot.activeId)
        }
    }

    val context = LocalContext.current

    // remember (не rememberSaveable), чтобы не восстанавливать stale-поля из bundle.
    val fieldsKey = serverId ?: snapshot.activeId
    var serverAddress by remember(fieldsKey) { mutableStateOf(saved.serverAddress) }
    var vkLink       by remember(fieldsKey) { mutableStateOf(saved.vkLink) }
    var rtcMethod    by remember(fieldsKey) { mutableStateOf(saved.rtcMethod) }
    var rtcRoom      by remember(fieldsKey) { mutableStateOf(saved.rtcRoom) }
    var rtcKey       by remember(fieldsKey) { mutableStateOf(saved.rtcKey) }
    var rtcToken     by remember(fieldsKey) { mutableStateOf(saved.rtcToken) }
    var localPort    by remember(fieldsKey) { mutableStateOf(saved.localPort) }
    var magicTurn    by remember(fieldsKey) { mutableStateOf(saved.magicTurn) }
    var customDns    by remember(fieldsKey) { mutableStateOf(saved.customDns) }

    // Поля живут своей жизнью с момента первой правки. До этого догоняем DataStore:
    // clientConfig стартует с дефолта и реальный конфиг приезжает уже после композиции.
    var fieldsDirty by remember(fieldsKey) { mutableStateOf(false) }
    LaunchedEffect(fieldsKey, saved) {
        if (fieldsDirty) return@LaunchedEffect
        serverAddress = saved.serverAddress
        vkLink = saved.vkLink
        rtcMethod = saved.rtcMethod
        rtcRoom = saved.rtcRoom
        rtcKey = saved.rtcKey
        rtcToken = saved.rtcToken
        localPort = saved.localPort
        magicTurn = saved.magicTurn
        customDns = saved.customDns
    }

    // Автозаполнение адреса сервера из SSH-конфига если поле пустое
    LaunchedEffect(effSshIp, effProxyListen) {
        if (serverAddress.isBlank() && effSshIp.isNotBlank()) {
            val port = effProxyListen.substringAfterLast(":", "56000")
            serverAddress = "$effSshIp:$port"
            fieldsDirty = true
        }
    }

    // Авто-сохранение с дебаунсом 600 мс.
    LaunchedEffect(
        fieldsKey, serverAddress, vkLink, rtcMethod, rtcRoom, rtcKey, rtcToken,
        localPort, magicTurn, customDns
    ) {
        if (!fieldsDirty) return@LaunchedEffect
        delay(600)
        clientEdit { current ->
            current.copy(
                serverAddress = serverAddress.trim(),
                vkLink        = vkLink.trim(),
                rtcMethod     = rtcMethod,
                rtcRoom       = rtcRoom.trim(),
                rtcKey        = rtcKey.trim(),
                rtcToken      = rtcToken.trim(),
                localPort     = localPort.trim(),
                magicTurn     = magicTurn.trim(),
                customDns     = customDns.trim()
            )
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.provider_connection_settings)) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                painterResource(R.drawable.arrow_back_24px),
                                contentDescription = stringResource(R.string.back)
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior
            )
        },
        contentWindowInsets = if (onBack != null) WindowInsets(0, 0, 0, 0) else WindowInsets.navigationBars
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = SettingsContentMaxWidth)
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.lg)
            ) {
                RtcMethodCard(
                    method = rtcMethod,
                    onMethod = { rtcMethod = it; fieldsDirty = true },
                    room = rtcRoom,
                    onRoom = { rtcRoom = it; fieldsDirty = true },
                    key = rtcKey,
                    onKey = { rtcKey = it; fieldsDirty = true },
                    token = rtcToken,
                    onToken = { rtcToken = it; fieldsDirty = true },
                    privacyMode = privacyMode
                )

                ConnectionCard(
                    serverAddress = serverAddress,
                    onServerAddress = { serverAddress = it; fieldsDirty = true },
                    showVkLink = rtcMethod == RtcMethod.VK,
                    vkLink = vkLink,
                    onVkLink = { vkLink = it; fieldsDirty = true },
                    localPort = localPort,
                    onLocalPort = { localPort = it; fieldsDirty = true },
                    privacyMode = privacyMode,
                    onOpenSupport = onOpenSupport
                )

                DnsCard(
                    dnsMode = saved.dnsMode,
                    onDnsMode = { mode ->
                        HapticUtil.perform(context, HapticUtil.Pattern.TOGGLE_ON)
                        clientEdit { it.copy(dnsMode = mode) }
                    },
                    customDns = customDns,
                    onCustomDns = { customDns = it; fieldsDirty = true },
                    useCarrierDns = saved.useCarrierDns,
                    onUseCarrierDns = { v -> clientEdit { it.copy(useCarrierDns = v) } }
                )

                AdvancedSection(
                    useUdp = saved.useUdp,
                    onUseUdp = { v ->
                        HapticUtil.perform(context, HapticUtil.Pattern.TOGGLE_ON)
                        clientEdit { it.copy(useUdp = v) }
                    },
                    manualCaptcha = saved.manualCaptcha,
                    onManualCaptcha = { v -> clientEdit { it.copy(manualCaptcha = v) } },
                    magicSwitch = saved.magicSwitch,
                    onMagicSwitch = { v -> clientEdit { it.copy(magicSwitch = v) } },
                    magicTurn = magicTurn,
                    onMagicTurn = { magicTurn = it; fieldsDirty = true },
                    privacyMode = privacyMode
                )

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
