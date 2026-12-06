@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.freeturn.app.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeturn.app.R
import com.freeturn.app.data.CoreCommand
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.data.config.ObfProfile
import com.freeturn.app.data.config.toCoreJson
import com.freeturn.app.domain.proxy.ProxyEngine
import com.freeturn.app.data.server.Server
import com.freeturn.app.service.VkTokenRefresher
import com.freeturn.app.domain.server.ServerCommand
import com.freeturn.app.domain.server.ServerStartOptions
import com.freeturn.app.data.HapticUtil
import com.freeturn.app.ui.components.SettingsBackButton
import com.freeturn.app.ui.components.SettingsContentMaxWidth
import com.freeturn.app.ui.components.SettingsGroup
import com.freeturn.app.ui.components.SettingsGroupItem
import com.freeturn.app.ui.components.SettingsSwitchRow
import com.freeturn.app.ui.util.redact
import com.freeturn.app.viewmodel.server.ServerHubState
import com.freeturn.app.viewmodel.server.ServerViewModel
import com.freeturn.app.viewmodel.settings.SettingsViewModel
import com.freeturn.app.ui.theme.Spacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** Тег релиза приходит и как "1.0.3", и как "v1.0.3" - нормализуем без "vv". */
private fun versionLabel(version: String): String = "v${version.removePrefix("v")}"

@Composable
fun NerdScreen(
    serverId: String,
    settingsViewModel: SettingsViewModel,
    serverViewModel: ServerViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val snapshot by settingsViewModel.serversSnapshot.collectAsStateWithLifecycle()
    val privacyMode by settingsViewModel.privacyMode.collectAsStateWithLifecycle()
    val coreStatus by serverViewModel.hubState.collectAsStateWithLifecycle()
    val sshLog by serverViewModel.sshLog.collectAsStateWithLifecycle()
    val logsLoading by serverViewModel.logsLoading.collectAsStateWithLifecycle()
    val server = snapshot.list.firstOrNull { it.id == serverId }
    val isActive = snapshot.activeId == serverId

    if (snapshot.loaded && server == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    // hubState принадлежит активному серверу - для неактивного живого статуса нет.
    val online = if (isActive) coreStatus as? ServerHubState.Online else null

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.nerd_section_title)) },
                navigationIcon = { SettingsBackButton(onBack) },
                scrollBehavior = scrollBehavior
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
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
                if (server != null) {
                    NerdContent(
                        server = server,
                        online = online,
                        privacyMode = privacyMode,
                        sshLog = sshLog,
                        logsLoading = logsLoading,
                        onDebugModeChange = { v ->
                            settingsViewModel.updateServerClient(serverId) { it.copy(debugMode = v) }
                        },
                        onLogsEnabledChange = { v ->
                            settingsViewModel.updateServerClient(serverId) { it.copy(logsEnabled = v) }
                        },
                        onFetchJournal = {
                            HapticUtil.perform(context, HapticUtil.Pattern.CLICK)
                            serverViewModel.fetchServerLogs()
                        },
                        onClearLog = {
                            HapticUtil.perform(context, HapticUtil.Pattern.CLICK)
                            serverViewModel.clearSshLog()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun NerdContent(
    server: Server,
    online: ServerHubState.Online?,
    privacyMode: Boolean,
    sshLog: List<String>,
    logsLoading: Boolean,
    onDebugModeChange: (Boolean) -> Unit,
    onLogsEnabledChange: (Boolean) -> Unit,
    onFetchJournal: () -> Unit,
    onClearLog: () -> Unit
) {
    val client = server.client

    // Per-server отладочные флаги. updateServerClient разводит active/inactive и
    // применяет logsEnabled живьём - отдельные VM-сеттеры не нужны.
    SettingsGroup {
        SettingsGroupItem(0, 2) {
            SettingsSwitchRow(
                title = stringResource(R.string.debug_mode),
                subtitle = stringResource(R.string.debug_mode_desc),
                checked = client.debugMode,
                onCheckedChange = onDebugModeChange
            )
        }
        SettingsGroupItem(1, 2) {
            SettingsSwitchRow(
                title = stringResource(R.string.logs_enabled),
                subtitle = stringResource(R.string.logs_enabled_desc),
                checked = client.logsEnabled,
                onCheckedChange = onLogsEnabledChange
            )
        }
    }

    if (online != null) CoreStateCard(online, privacyMode)

    LaunchParamsCard(server, privacyMode)

    // Единый SSH-лог: копит весь вывод команд (включая ошибки сопряжения и server.log,
    // который тянется кнопкой ниже). Показываем при живом SSH (нужна кнопка журнала)
    // либо если в логе уже что-то есть.
    if (online != null || sshLog.isNotEmpty()) {
        SshLogCard(
            lines = sshLog,
            canFetchJournal = online != null,
            logsLoading = logsLoading,
            onFetchJournal = onFetchJournal,
            onClear = onClearLog
        )
    }
}

@Composable
private fun CoreStateCard(online: ServerHubState.Online, privacyMode: Boolean) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Text(stringResource(R.string.nerd_core_state), style = MaterialTheme.typography.titleMedium)
            val stateRes = when {
                !online.installed -> R.string.nerd_state_not_installed
                !online.running -> R.string.nerd_state_stopped
                else -> R.string.nerd_state_running
            }
            NerdStateRow(stringResource(R.string.nerd_state_label), stringResource(stateRes))
            // Режим живого сервера: рассинхрон с клиентом сервер молча отклоняет.
            online.mode?.takeIf { it.isNotBlank() }?.let {
                NerdStateRow(stringResource(R.string.tcp_forward_mode), it.uppercase())
            }
            online.version?.takeIf { it.isNotBlank() }?.let {
                NerdStateRow(stringResource(R.string.nerd_version_label), versionLabel(it), mono = true)
            }
            NerdStateRow(stringResource(R.string.server_has_ssh), online.sshIp.redact(privacyMode), mono = true)
        }
    }
}

@Composable
private fun NerdStateRow(label: String, value: String, mono: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.lg)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            value,
            style = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun LaunchParamsCard(server: Server, privacyMode: Boolean) {
    val engine: ProxyEngine = koinInject()
    val prefs: AppPreferences = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var silentResult by remember { mutableStateOf<String?>(null) }
    // Токен живёт только в prefs: показывается маскированным (см. CoreCommand).
    val vkAuth by prefs.vkAuthFlow.collectAsStateWithLifecycle(initialValue = null)
    val serverCmd = remember(server, privacyMode) { serverCommandLine(server, privacyMode) }
    val clientCmd = remember(server, privacyMode, vkAuth) {
        clientCommandLine(engine, server, privacyMode, vkAuth?.token.orEmpty())
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            Text(stringResource(R.string.nerd_launch_params), style = MaterialTheme.typography.titleMedium)
            Text(
                if (vkAuth?.token.isNullOrBlank()) stringResource(R.string.vk_auth_required)
                else stringResource(R.string.vk_auth_ok),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = {
                // Окно входа поверх текущего экрана: ручной посев сессии VK ID
                // в куках WebView приложения для тихого refresh'а.
                com.freeturn.app.domain.proxy.ProxyStore.setVkLoginNeeded(true)
            }) {
                Text(stringResource(R.string.vk_login_again))
            }
            val autoclickOn = remember {
                android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )?.contains(context.packageName) == true
            }
            Text(
                if (autoclickOn) stringResource(R.string.vk_autoclick_on)
                else stringResource(R.string.vk_autoclick_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!autoclickOn) {
                TextButton(onClick = {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) {
                    Text(stringResource(R.string.vk_autoclick_enable))
                }
            }
            val runningText = stringResource(R.string.vk_silent_running)
            val okText = stringResource(R.string.vk_silent_ok)
            val failText = stringResource(R.string.vk_silent_fail)
            val overlayText = stringResource(R.string.vk_silent_need_overlay)
            val testClickText = stringResource(R.string.vk_autoclick_test)
            TextButton(onClick = {
                // Тест пути обновления через браузер: флаг автонажатия + браузер,
                // как это делает ProxyService при перезапуске VPN с старым токеном.
                com.freeturn.app.domain.proxy.ProxyStore.setVkAutoClick(true)
                context.startActivity(
                    android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(com.freeturn.app.domain.vkauth.VkOAuth.AUTHORIZE_URL)
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                scope.launch {
                    delay(20_000)
                    if (com.freeturn.app.domain.proxy.ProxyStore.vkAutoClick.value) {
                        silentResult = testClickText
                        com.freeturn.app.domain.proxy.ProxyStore.setVkLoginNeeded(true)
                    }
                }
            }) {
                Text(stringResource(R.string.vk_autoclick_test))
            }
            TextButton(onClick = {
                scope.launch {
                    // Без «Поверх других окон» SPA VK ID в невидимом WebView
                    // не оживает: сначала разрешение, потом попытка.
                    if (android.os.Build.VERSION.SDK_INT >= 26 &&
                        !android.provider.Settings.canDrawOverlays(context)
                    ) {
                        silentResult = overlayText
                        runCatching {
                            context.startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    android.net.Uri.parse("package:${context.packageName}")
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        return@launch
                    }
                    silentResult = runningText
                    val outcome = VkTokenRefresher(context).refresh()
                    if (outcome != null) {
                        prefs.saveVkAuth(outcome.first, outcome.second)
                        silentResult = okText
                    } else {
                        silentResult = failText
                    }
                }
            }) {
                Text(stringResource(R.string.vk_silent_test))
            }
            silentResult?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            LaunchParamBlock(stringResource(R.string.nerd_launch_server), serverCmd)
            LaunchParamBlock(stringResource(R.string.nerd_launch_client), clientCmd)
        }
    }
}

@Composable
private fun LaunchParamBlock(label: String, commandLine: String) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LogPane(commandLine)
    }
}

/** Строку argv собирает само ядро - показанная команда совпадает с запускаемой. */
private fun clientCommandLine(
    engine: ProxyEngine,
    server: Server,
    privacy: Boolean,
    vkUserToken: String
): String =
    runCatching {
        engine.configToArgs(
            server.client.copy(vkUserToken = vkUserToken).toCoreJson(server.opts)
        )
    }
        .fold(
            onSuccess = { CoreCommand.redact(it, privacy) },
            onFailure = { "-" }
        )

private fun serverCommandLine(server: Server, privacy: Boolean): String {
    val opts = ServerStartOptions(
        listen = server.proxyListen,
        connect = server.proxyConnect,
        proxyMode = server.opts.proxyMode,
        kcp = server.opts.kcp,
        obfProfile = if (server.opts.obfEnabled) server.opts.obfProfile else ObfProfile.NONE,
        obfKey = if (server.opts.obfEnabled) server.opts.obfKey else "",
        obfTimingMs = server.opts.obfTimingMs
    )
    // Серверные флаги в форме --flag=value: маскируем хвост после '=' у секретов.
    val shown = ServerCommand.Start(opts).toArgv().joinToString(" ") { tok ->
        val eq = tok.indexOf('=')
        if (eq > 0 && tok.substring(0, eq) == "--obf-key")
            tok.substring(0, eq + 1) + tok.substring(eq + 1).redact(privacy)
        else tok
    }
    return "freefy-control.sh $shown"
}

@Composable
private fun LogPane(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, autoScroll: Boolean = false) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth()
    ) {
        val scroll = rememberScrollState()
        if (autoScroll) {
            LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = color,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 400.dp)
                .verticalScroll(scroll)
                .padding(Spacing.md)
        )
    }
}
