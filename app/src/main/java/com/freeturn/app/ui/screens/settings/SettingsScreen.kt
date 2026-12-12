@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.freeturn.app.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeturn.app.R
import com.freeturn.app.ui.components.SettingsBackButton
import com.freeturn.app.ui.components.SettingsCard
import com.freeturn.app.ui.components.SettingsContentMaxWidth
import com.freeturn.app.ui.components.SettingsEntryRow
import com.freeturn.app.ui.components.SettingsGroup
import com.freeturn.app.ui.components.SettingsGroupItem
import com.freeturn.app.ui.components.SettingsSwitchRow
import com.freeturn.app.ui.components.SupportChoiceDialog
import com.freeturn.app.ui.components.TELEGRAM_SUPPORT_URL
import com.freeturn.app.ui.screens.vkauth.VkLoginActivity
import com.freeturn.app.viewmodel.settings.SettingsViewModel
import com.freeturn.app.ui.theme.Spacing

/** Корневой экран настроек (нижнее меню): серверы, приложение, продвинутые, о проекте. */
@Composable
fun SettingsScreen(
    onOpenServers: () -> Unit,
    onOpenMyLinks: () -> Unit,
    onOpenApp: () -> Unit,
    onOpenAdvanced: () -> Unit,
    onOpenAbout: () -> Unit,
    showAdminChat: Boolean = false,
    supportUnread: Boolean = false,
    adminUnread: Boolean = false,
    onOpenSupport: () -> Unit = {},
    onOpenAdminChat: () -> Unit = {}
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    var showSupportChoice by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                scrollBehavior = scrollBehavior
            )
        },
        // Корневой экран - внутри NavigationSuite, нижний бар сам держит инсет.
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
                SettingsGroup {
                    // «Чат поддержки» - опция админа: не логин или нет серверов с SSH -> нет пункта.
                    val count = if (showAdminChat) 8 else 7
                    SettingsGroupItem(0, count) {
                        SettingsEntryRow(
                            iconRes = R.drawable.database_24px,
                            title = stringResource(R.string.settings_servers),
                            subtitle = stringResource(R.string.settings_servers_desc),
                            onClick = onOpenServers
                        )
                    }
                    SettingsGroupItem(1, count) {
                        SettingsEntryRow(
                            iconRes = R.drawable.link_24px,
                            title = stringResource(R.string.settings_mylinks),
                            subtitle = stringResource(R.string.settings_mylinks_desc),
                            onClick = onOpenMyLinks
                        )
                    }
                    SettingsGroupItem(2, count) {
                        SettingsEntryRow(
                            iconRes = R.drawable.mobile_24px,
                            title = stringResource(R.string.settings_app),
                            subtitle = stringResource(R.string.settings_app_desc),
                            onClick = onOpenApp
                        )
                    }
                    SettingsGroupItem(3, count) {
                        SettingsEntryRow(
                            iconRes = R.drawable.tune_24px,
                            title = stringResource(R.string.settings_advanced),
                            subtitle = stringResource(R.string.settings_advanced_desc),
                            onClick = onOpenAdvanced
                        )
                    }
                    SettingsGroupItem(4, count) {
                        SettingsEntryRow(
                            iconRes = R.drawable.person_24px,
                            title = stringResource(R.string.settings_vk_login),
                            subtitle = stringResource(R.string.settings_vk_login_desc),
                            onClick = {
                                context.startActivity(VkLoginActivity.intent(context, autostart = false))
                            }
                        )
                    }
                    SettingsGroupItem(5, count) {
                        SettingsEntryRow(
                            iconRes = R.drawable.chat_24px,
                            title = stringResource(R.string.settings_support),
                            subtitle = stringResource(R.string.settings_support_desc),
                            showBadge = supportUnread,
                            onClick = { showSupportChoice = true }
                        )
                    }
                    if (showAdminChat) {
                        SettingsGroupItem(6, count) {
                            SettingsEntryRow(
                                iconRes = R.drawable.chat_24px,
                                title = stringResource(R.string.settings_admin_chat),
                                subtitle = stringResource(R.string.settings_admin_chat_desc),
                                showBadge = adminUnread,
                                onClick = onOpenAdminChat
                            )
                        }
                    }
                    SettingsGroupItem(count - 1, count) {
                        SettingsEntryRow(
                            iconRes = R.drawable.info_24px,
                            title = stringResource(R.string.settings_about),
                            subtitle = stringResource(R.string.settings_about_desc),
                            onClick = onOpenAbout
                        )
                    }
                }
            }
        }
    }

    if (showSupportChoice) {
        SupportChoiceDialog(
            onDismiss = { showSupportChoice = false },
            onTelegram = {
                showSupportChoice = false
                uriHandler.openUri(TELEGRAM_SUPPORT_URL)
            },
            onInApp = {
                showSupportChoice = false
                onOpenSupport()
            },
            title = stringResource(R.string.support_title),
            description = stringResource(R.string.support_choice_text)
        )
    }
}

/** "Продвинутые": переключатель "Режим отладки" ([SettingsViewModel.nerdMode]). */
@Composable
fun AdvancedScreen(
    settingsViewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val nerdMode by settingsViewModel.nerdMode.collectAsStateWithLifecycle()
    val hotspotProxyEnabled by settingsViewModel.hotspotProxyEnabled.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings_advanced)) },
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
                SettingsCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.nerd_mode),
                        subtitle = stringResource(R.string.nerd_mode_desc),
                        iconRes = R.drawable.terminal_24px,
                        checked = nerdMode,
                        onCheckedChange = { settingsViewModel.setNerdMode(it) }
                    )
                }

                SettingsCard {
                    SettingsSwitchRow(
                        title = stringResource(R.string.hotspot_proxy),
                        subtitle = stringResource(R.string.hotspot_proxy_desc),
                        iconRes = R.drawable.wifi_tethering_24px,
                        checked = hotspotProxyEnabled,
                        onCheckedChange = { settingsViewModel.setHotspotProxyEnabled(it) }
                    )
                }
            }
        }
    }
}
