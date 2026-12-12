package com.freeturn.app.ui.screens.clientsetup

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.freeturn.app.R
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.data.HapticUtil
import com.freeturn.app.domain.vkauth.VkCallCreator
import com.freeturn.app.ui.screens.vkauth.VkLoginActivity
import com.freeturn.app.ui.components.InlineErrorCard
import com.freeturn.app.ui.components.LabeledTextField
import com.freeturn.app.ui.components.SectionLabel
import com.freeturn.app.ui.components.SettingsCard
import com.freeturn.app.ui.components.SettingsFieldSlot
import com.freeturn.app.ui.components.SettingsRowDivider
import com.freeturn.app.ui.components.SupportChoiceDialog
import com.freeturn.app.ui.components.TELEGRAM_SUPPORT_URL
import com.freeturn.app.ui.theme.Spacing
import com.freeturn.app.ui.util.redact
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** Адреса подключения: сервер, ссылка звонка (только VK), локальный listen. */
@Composable
internal fun ConnectionCard(
    serverAddress: String,
    onServerAddress: (String) -> Unit,
    showVkLink: Boolean,
    vkLink: String,
    onVkLink: (String) -> Unit,
    localPort: String,
    onLocalPort: (String) -> Unit,
    privacyMode: Boolean,
    onOpenSupport: () -> Unit = {}
) {
    val uriHandler = LocalUriHandler.current
    SectionLabel(stringResource(R.string.connection_title))
    SettingsCard {
        SettingsFieldSlot {
            LabeledTextField(
                value = serverAddress.redact(privacyMode),
                onValueChange = { if (!privacyMode) onServerAddress(it) },
                labelRes = R.string.server_address_label,
                placeholderRes = R.string.server_address_placeholder,
                supportingRes = R.string.server_address_support,
                readOnly = privacyMode,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
        }
        if (showVkLink) {
            SettingsRowDivider()
            SettingsFieldSlot {
                LabeledTextField(
                    value = vkLink.redact(privacyMode),
                    onValueChange = { if (!privacyMode) onVkLink(it) },
                    labelRes = R.string.call_link_label,
                    placeholderRes = R.string.call_link_placeholder,
                    // Поле красное, пока ссылка не вставлена: без неё подключение
                    // всё равно не заработает.
                    isError = vkLink.isBlank(),
                    errorRes = R.string.call_link_missing,
                    readOnly = privacyMode,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
            }
            if (vkLink.isBlank() && !privacyMode) {
                val prefs: AppPreferences = koinInject()
                val vkCallCreator: VkCallCreator = koinInject()
                val scope = rememberCoroutineScope()
                val context = LocalContext.current
                var vkCreating by remember { mutableStateOf(false) }
                var vkNeedsAuth by remember { mutableStateOf(false) }
                var vkCreateError by remember { mutableStateOf(false) }
                var vkLoginPending by remember { mutableStateOf(false) }

                suspend fun tryCreate() {
                    vkCreating = true
                    vkNeedsAuth = false
                    vkCreateError = false
                    val auth = prefs.vkAuth()
                    if (auth == null) {
                        vkNeedsAuth = true
                    } else {
                        vkCallCreator.create(auth.token).fold(
                            onSuccess = { link ->
                                HapticUtil.perform(context, HapticUtil.Pattern.SUCCESS)
                                onVkLink(link)
                            },
                            onFailure = { vkCreateError = true }
                        )
                    }
                    vkCreating = false
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME && vkLoginPending) {
                            vkLoginPending = false
                            scope.launch {
                                if (prefs.vkAuth() != null) tryCreate()
                            }
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                TextButton(
                    onClick = {
                        if (vkCreating) return@TextButton
                        scope.launch { tryCreate() }
                    },
                    enabled = !vkCreating,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (vkCreating) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(Spacing.xs))
                    }
                    Text(stringResource(R.string.vk_call_create_button))
                }

                if (vkNeedsAuth) {
                    Button(
                        onClick = {
                            vkLoginPending = true
                            context.startActivity(VkLoginActivity.intent(context, autostart = false))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.vk_call_need_login_button))
                    }
                }

                if (vkCreateError) {
                    InlineErrorCard(stringResource(R.string.vk_call_create_error))
                    TextButton(onClick = { uriHandler.openUri(VkCallCreator.CALLS_OPEN_URL) }) {
                        Text(stringResource(R.string.vk_call_open))
                    }
                }
            }
            if (vkLink.isBlank()) {
                var showSupportDialog by remember { mutableStateOf(false) }
                if (showSupportDialog) {
                    SupportChoiceDialog(
                        onDismiss = { showSupportDialog = false },
                        onTelegram = {
                            showSupportDialog = false
                            uriHandler.openUri(TELEGRAM_SUPPORT_URL)
                        },
                        onInApp = {
                            showSupportDialog = false
                            onOpenSupport()
                        }
                    )
                }
                // Заливка на всю карточку: единственный заметный выход из ошибки
                // ссылки на звонок. Цвет — из темы, как у остальных кнопок.
                Button(
                    onClick = { showSupportDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        painterResource(R.drawable.chat_24px),
                        contentDescription = null
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.support_contact_button))
                }
            }
        }
        SettingsRowDivider()
        SettingsFieldSlot {
            LabeledTextField(
                value = localPort.redact(privacyMode),
                onValueChange = { if (!privacyMode) onLocalPort(it) },
                labelRes = R.string.local_listen_address,
                placeholderRes = R.string.local_listen_placeholder,
                supportingRes = R.string.local_listen_support,
                readOnly = privacyMode,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
        }
    }
}
