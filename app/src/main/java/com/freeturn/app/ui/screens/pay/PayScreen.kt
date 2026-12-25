@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.freeturn.app.ui.screens.pay

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.freeturn.app.ui.util.hapticClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeturn.app.R
import com.freeturn.app.data.HapticUtil
import com.freeturn.app.domain.share.PayPlans
import com.freeturn.app.ui.components.OutlinedText
import com.freeturn.app.ui.components.SectionLabel
import com.freeturn.app.ui.components.SettingsBackButton
import com.freeturn.app.ui.components.SettingsContentMaxWidth
import com.freeturn.app.ui.components.SettingsGroup
import com.freeturn.app.ui.components.SnowfallOverlay
import com.freeturn.app.ui.components.payCandyBackground
import com.freeturn.app.ui.components.payRowSnowCap
import com.freeturn.app.ui.components.paySegmentDecor
import com.freeturn.app.ui.components.settingsItemShape
import com.freeturn.app.ui.theme.Spacing
import com.freeturn.app.viewmodel.pay.PayErrorReason
import com.freeturn.app.viewmodel.pay.PayMode
import com.freeturn.app.viewmodel.pay.PayPhase
import com.freeturn.app.viewmodel.pay.PayServerUi
import com.freeturn.app.viewmodel.pay.PayViewModel
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Экран оплаты: продление на выбранный сервер или покупка новой подписки. */
@Composable
fun PayScreen(
    onBack: () -> Unit,
    onImported: () -> Unit,
    viewModel: PayViewModel
) {
    val phase by viewModel.phase.collectAsStateWithLifecycle()
    val servers by viewModel.serversUi.collectAsStateWithLifecycle()
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    // Сезонный декор: общий тумблер из настроек, false = экран без украшений.
    val decor by viewModel.decor.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Заказ, для которого платёжка уже открывалась автоматически:
    // иначе повторный вход на экран (поворот) снова дёргал бы браузер.
    var autoOpenedOrder by rememberSaveable { mutableStateOf("") }
    var serverSheet by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Оплата") },
                navigationIcon = { SettingsBackButton(onBack) }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        val current = phase
        // Первый показ AwaitingPayment - сами открываем страницу оплаты.
        LaunchedEffect(current) {
            val awaiting = current as? PayPhase.AwaitingPayment ?: return@LaunchedEffect
            if (autoOpenedOrder != awaiting.orderId) {
                autoOpenedOrder = awaiting.orderId
                browserError(context, awaiting.payUrl)?.let { message ->
                    snackbarHostState.showSnackbar(message)
                }
            }
        }

        Box(Modifier.fillMaxSize().padding(padding)) {
            // Падающий снег под контентом, поверх фона Scaffold.
            SnowfallOverlay(enabled = decor, modifier = Modifier.fillMaxSize())
            when (val currentPhase = current) {
                PayPhase.Loading -> CenterProgress(modifier = Modifier.align(Alignment.Center))

                PayPhase.Creating -> CenterProgress(
                    text = "Создаём заказ…",
                    modifier = Modifier.align(Alignment.Center)
                )

                PayPhase.Disabled -> CenterState(
                    modifier = Modifier.align(Alignment.Center),
                    iconRes = R.drawable.info_24px,
                    iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = "Оплата сейчас недоступна",
                    subtitle = "Попробуйте позже или обратитесь в поддержку."
                ) {
                    TextButton(onClick = viewModel::backToPlans) { Text("К тарифам") }
                }

                is PayPhase.Error -> CenterState(
                    modifier = Modifier.align(Alignment.Center),
                    iconRes = R.drawable.error_24px,
                    iconTint = MaterialTheme.colorScheme.error,
                    text = errorMessage(currentPhase.reason),
                    subtitle = errorSubtitle(currentPhase.reason)
                ) {
                    Button(onClick = viewModel::load) { Text("Повторить") }
                    // Выход в тарифы даже когда «Повторить» бессмыслен (недоступный
                    // выбранный сервер) - там доступны смена сервера и сегмент NEW.
                    TextButton(onClick = viewModel::backToPlans) { Text("К тарифам") }
                }

                is PayPhase.Ready -> ReadyContent(
                    phase = currentPhase,
                    decor = decor,
                    payable = servers.filter { it.payable },
                    newServerName = viewModel.newServerName.collectAsStateWithLifecycle().value,
                    onNewServerName = viewModel::setNewServerName,
                    onSwitchMode = viewModel::selectMode,
                    onPickServer = { serverSheet = true },
                    onBuy = viewModel::buy,
                    modifier = Modifier.align(Alignment.TopCenter)
                )

                is PayPhase.AwaitingPayment -> AwaitingPayment(
                    phase = currentPhase,
                    hint = if (mode == PayMode.NEW) {
                        "Можете закрыть экран и вернуться позже — здесь появится ссылка для подключения."
                    } else {
                        "Можете закрыть экран и вернуться позже — новая дата появится здесь автоматически."
                    },
                    onOpenPay = {
                        browserError(context, currentPhase.payUrl)?.let { message ->
                            scope.launch { snackbarHostState.showSnackbar(message) }
                        }
                    },
                    onCancel = viewModel::backToPlans,
                    modifier = Modifier.align(Alignment.TopCenter)
                )

                is PayPhase.Paid -> if (currentPhase.type == "new") {
                    PaidNew(
                        phase = currentPhase,
                        onImported = onImported,
                        onCopy = { link ->
                            clipboard.setText(AnnotatedString(link))
                            scope.launch { snackbarHostState.showSnackbar("Скопировано") }
                        },
                        modifier = Modifier.align(Alignment.Center)
                    ) {
                        Button(onClick = onBack) { Text("Готово") }
                    }
                } else {
                    CenterState(
                        modifier = Modifier.align(Alignment.Center),
                        iconRes = R.drawable.check_circle_24px,
                        iconTint = MaterialTheme.colorScheme.primary,
                        text = "Оплачено!",
                        subtitle = currentPhase.expiresEpoch
                            ?.let { "Подписка продлена до ${dateFormat.format(Instant.ofEpochSecond(it))}." }
                            ?: "Подписка продлена."
                    ) {
                        Button(onClick = onBack) { Text("Готово") }
                    }
                }

                PayPhase.ApplyFailed -> CenterState(
                    modifier = Modifier.align(Alignment.Center),
                    iconRes = R.drawable.error_24px,
                    iconTint = MaterialTheme.colorScheme.error,
                    text = "Оплата прошла, но не применилась автоматически.",
                    subtitle = "Напишите в поддержку — разберёмся, деньги не пропали."
                ) {
                    Button(onClick = onBack) { Text("Готово") }
                }

                PayPhase.NotPaid -> CenterState(
                    modifier = Modifier.align(Alignment.Center),
                    iconRes = R.drawable.info_24px,
                    iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = "Оплата не завершена",
                    subtitle = "Если вы уже оплатили — дата подписки на главном экране обновится автоматически."
                ) {
                    Button(onClick = viewModel::backToPlans) { Text("К тарифам") }
                }
            }
        }
    }

    val readyPhase = phase as? PayPhase.Ready
    if (serverSheet && readyPhase != null && readyPhase.hasServers) {
        ServerPickerSheet(
            decor = decor,
            servers = servers.filter { it.payable },
            selectedId = readyPhase.selectedServer?.id,
            onSelect = { id ->
                serverSheet = false
                viewModel.selectServer(id)
            },
            onDismiss = { serverSheet = false }
        )
    }
}

// synchronized с HomeScreen (SubscriptionDateFormat, dd.MM.yyyy + system zone):
// включаем HomeScreen не трогаем ради минимального diff.
private val dateFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.systemDefault())

/** Разряды по ru-локали (1 200): без него числа выглядят как 1200₽ слитно. */
private val moneyFormat: NumberFormat = NumberFormat.getInstance(Locale.forLanguageTag("ru"))

/** Сумма с разрядами; RUB сворачиваем в ₽, остальное - кодом валюты. */
private fun money(amount: Long, currency: String): String =
    if (currency == "RUB") moneyFormat.format(amount) + " ₽"
    else moneyFormat.format(amount) + " " + currency

private fun errorMessage(reason: PayErrorReason): String = when (reason) {
    PayErrorReason.SERVER_UNREACHABLE -> "Сервер недоступен"
    PayErrorReason.UNKNOWN_CID -> "Не найден сервер с оплатой для продления"
    PayErrorReason.RATE_LIMITED -> "Слишком часто. Подождите немного и попробуйте ещё раз."
    PayErrorReason.SERVER_NOT_CONFIGURED -> "Сервер не настроен для новых подписок"
    PayErrorReason.NO_VK_POOL -> "Свободных звонков нет — напишите в поддержку с текстом ошибки"
    PayErrorReason.GENERIC -> "Не удалось создать заказ"
}

/** Подзаголовок ошибки про сеть уместен не для всех причин. */
private fun errorSubtitle(reason: PayErrorReason): String? = when (reason) {
    PayErrorReason.SERVER_UNREACHABLE -> "Проверьте подключение и попробуйте ещё раз."
    PayErrorReason.GENERIC -> null
    else -> null
}

/** Окончание подписки для строки/листа: "до dd.MM.yyyy" или "бессрочно". */
private fun expiryText(expiresEpoch: Long): String =
    if (expiresEpoch > 0L) "до ${dateFormat.format(Instant.ofEpochSecond(expiresEpoch))}" else "бессрочно"

private val SheetPadding = 16.dp

/** Открыть платёжку в браузере; null - ок, иначе текст ошибки для snackbar. */
private fun browserError(context: Context, payUrl: String): String? {
    if (payUrl.isBlank()) return "Не удалось открыть страницу оплаты"
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(payUrl)))
        null
    } catch (_: ActivityNotFoundException) {
        "Браузер не найден — установите его и попробуйте снова"
    } catch (_: Exception) {
        "Не удалось открыть страницу оплаты"
    }
}

/** Прогресс по центру (загрузка тарифов / создание заказа). */
@Composable
private fun CenterProgress(text: String? = null, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier.padding(horizontal = Spacing.xl)
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(28.dp),
            strokeWidth = 3.dp
        )
        if (text != null) {
            Spacer(Modifier.height(Spacing.lg))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Крупное итоговое состояние по центру: иконка, заголовок, пояснение, кнопки. */
@Composable
private fun CenterState(
    iconRes: Int,
    iconTint: Color,
    text: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable ColumnScope.() -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .widthIn(max = SettingsContentMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = Spacing.xl)
            .then(modifier)
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.height(Spacing.xl))
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        if (subtitle != null) {
            Spacer(Modifier.height(Spacing.sm))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(Spacing.xl))
        actions()
    }
}

/** Готовые тарифы: сегмент-переключатель режима, строка сервера, список планов. */
@Composable
private fun ReadyContent(
    phase: PayPhase.Ready,
    decor: Boolean,
    payable: List<PayServerUi>,
    newServerName: String,
    onNewServerName: (String) -> Unit,
    onSwitchMode: (PayMode) -> Unit,
    onPickServer: () -> Unit,
    onBuy: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(top = Spacing.lg)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
            modifier = Modifier
                .widthIn(max = SettingsContentMaxWidth)
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
        ) {
            // Есть оплачиваемые серверы - переключатель, нет - только новая подписка.
            if (phase.hasServers) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val extendShape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                    SegmentedButton(
                        selected = phase.mode == PayMode.EXTEND,
                        onClick = {
                            HapticUtil.perform(context, HapticUtil.Pattern.TOGGLE_ON)
                            onSwitchMode(PayMode.EXTEND)
                        },
                        shape = extendShape,
                        // Снеговик слева и сугроб сверху - только в сезонном режиме.
                        modifier = Modifier.paySegmentDecor(decor, 0, 2, extendShape)
                    ) { Text("Продление") }
                    val newShape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                    SegmentedButton(
                        selected = phase.mode == PayMode.NEW,
                        // Сервер не продаёт новые подписки - сегмент не нажимается,
                        // остаётся только продление.
                        enabled = phase.supportsNew,
                        onClick = {
                            HapticUtil.perform(context, HapticUtil.Pattern.TOGGLE_ON)
                            onSwitchMode(PayMode.NEW)
                        },
                        shape = newShape,
                        // Дед Мороз справа и сугроб сверху.
                        modifier = Modifier.paySegmentDecor(decor, 1, 2, newShape)
                    ) { Text("Новая подписка") }
                }
            } else {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val singleShape = SegmentedButtonDefaults.itemShape(index = 0, count = 1)
                    SegmentedButton(
                        selected = true,
                        onClick = { },
                        shape = singleShape,
                        modifier = Modifier.paySegmentDecor(decor, 0, 1, singleShape)
                    ) { Text("Оплата: новая подписка") }
                }
            }

            // Название будущей записи в списке серверов: спрашиваем до оплаты,
            // после неё купленный сервер сразу появится с этим именем.
            if (phase.mode == PayMode.NEW) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                    SectionLabel("Название сервера")
                    OutlinedTextField(
                        value = newServerName,
                        onValueChange = onNewServerName,
                        singleLine = true,
                        placeholder = { Text("Придумайте название сервера") },
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (phase.mode == PayMode.EXTEND) {
                val selected = phase.selectedServer
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                    SectionLabel("Сервер")
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        // Сугроб сверху и леденец справа, клип по форме Surface.
                        modifier = Modifier.payRowSnowCap(decor, MaterialTheme.shapes.large)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .hapticClickable(HapticUtil.Pattern.CLICK, onClick = onPickServer)
                                .padding(horizontal = Spacing.lg, vertical = Spacing.lg)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = selected?.name ?: "—",
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                if (selected != null) {
                                    Text(
                                        text = expiryText(selected.expiresEpoch),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Icon(
                                painterResource(R.drawable.chevron_right_24px),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                SectionLabel(
                    if (phase.mode == PayMode.NEW) "Выберите срок новой подписки"
                    else "Выберите срок продления"
                )
                SettingsGroup {
                    phase.plans.forEachIndexed { index, plan ->
                        PlanRow(
                            plan = plan,
                            currency = phase.currency,
                            index = index,
                            decor = decor,
                            shape = settingsItemShape(index, phase.plans.size),
                            onClick = { onBuy(plan.months) }
                        )
                    }
                }
            }
        }
    }
}

/** Лист выбора сервера для продления: имя, endpoint, срок, галочка у выбранного. */
@Composable
private fun ServerPickerSheet(
    decor: Boolean,
    servers: List<PayServerUi>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(top = Spacing.sm, bottom = Spacing.sm)
        ) {
            Text(
                "Выберите сервер",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = SheetPadding)
            )
            Column(modifier = Modifier.padding(horizontal = SheetPadding)) {
                SettingsGroup {
                    servers.forEachIndexed { index, server ->
                        val rowShape = settingsItemShape(index, servers.size)
                        Surface(
                            shape = rowShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            // Сугроб и леденец на каждой строке листа.
                            modifier = Modifier.payRowSnowCap(decor, rowShape)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.lg),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .hapticClickable(HapticUtil.Pattern.CLICK) {
                                        onSelect(server.id)
                                    }
                                    .padding(horizontal = Spacing.lg, vertical = Spacing.lg)
                            ) {
                                Box(modifier = Modifier.size(24.dp)) {
                                    if (server.id == selectedId) {
                                        Icon(
                                            painterResource(R.drawable.check_circle_24px),
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = server.name,
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    Text(
                                        text = "${server.peerText} · ${expiryText(server.expiresEpoch)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanRow(
    plan: PayPlans.Plan,
    currency: String,
    index: Int,
    decor: Boolean,
    shape: Shape,
    onClick: () -> Unit
) {
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .hapticClickable(HapticUtil.Pattern.CLICK, onClick = onClick)
                // Кликается вся кнопка; леденец рисуем под клипом по форме элемента.
                .clip(shape)
                .payCandyBackground(decor, index, shape)
                .padding(horizontal = Spacing.lg, vertical = Spacing.lg + Spacing.xs)
        ) {
            if (decor) {
                OutlinedText(
                    text = "${plan.months} мес.",
                    style = MaterialTheme.typography.bodyLarge
                )
            } else {
                Text(
                    text = "${plan.months} мес.",
                    style = MaterialTheme.typography.bodyLarge
                )
            }
            Spacer(Modifier.weight(1f))
            if (decor) {
                OutlinedText(
                    text = money(plan.amount, currency),
                    style = MaterialTheme.typography.titleMedium
                )
            } else {
                Text(
                    text = money(plan.amount, currency),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Ожидание оплаты: сумма, reopen-кнопка, отмена; итог придёт через polling VM. */
@Composable
private fun AwaitingPayment(
    phase: PayPhase.AwaitingPayment,
    hint: String,
    onOpenPay: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        modifier = modifier
            .widthIn(max = SettingsContentMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = Spacing.xl, vertical = Spacing.xl + Spacing.lg)
    ) {
        SectionLabel("Тариф на ${phase.months} мес. — ${money(phase.amount, phase.currency)}")
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Ожидание оплаты…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = hint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Button(onClick = onOpenPay, modifier = Modifier.fillMaxWidth()) {
            Text("Перейти к оплате")
        }
        TextButton(onClick = onCancel) { Text("Отмена") }
    }
}

/** Итог новой подписки: сервер уже добавлен автоматически, остаётся vk-ссылка. */
@Composable
private fun PaidNew(
    phase: PayPhase.Paid,
    onImported: () -> Unit,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable ColumnScope.() -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        modifier = modifier
            .widthIn(max = SettingsContentMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = Spacing.xl)
    ) {
        Icon(
            painterResource(R.drawable.check_circle_24px),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp)
        )
        Text(
            text = "Готово!",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Text(
            text = "Сервер добавлен в список подключений. " +
                "Откройте его настройки и впишите свою ссылку на звонок VK.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        val link = phase.link
        if (link != null) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                SelectionContainer(modifier = Modifier.padding(Spacing.lg)) {
                    Text(
                        text = link,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            Button(onClick = onImported, modifier = Modifier.fillMaxWidth()) {
                Text("На главную")
            }
            TextButton(onClick = { onCopy(link) }) { Text("Скопировать") }
        }
        Spacer(Modifier.height(Spacing.sm))
        actions()
    }
}
