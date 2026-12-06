package com.freeturn.app.ui.screens.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeturn.app.R
import com.freeturn.app.data.HapticUtil
import com.freeturn.app.domain.stats.StatsPeriod
import com.freeturn.app.ui.components.SettingsBackButton
import com.freeturn.app.ui.components.SettingsContentMaxWidth
import com.freeturn.app.ui.theme.Spacing
import com.freeturn.app.ui.util.hapticClickable
import com.freeturn.app.viewmodel.stats.StatsViewModel

/** Экран статистики: график трафика (вход/выход) + время работы, данные локальные. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    onBack: () -> Unit,
    viewModel: StatsViewModel
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.stats_title)) },
                navigationIcon = { SettingsBackButton(onBack) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.fillMaxWidth()
            ) {
                StatsPeriod.entries.forEach { period ->
                    val selected = state.period == period
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .hapticClickable(HapticUtil.Pattern.CLICK) { viewModel.setPeriod(period) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = period.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(Modifier.height(Spacing.md))
            val view = state.view
            when {
                state.loading || view == null -> {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.stats_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .widthIn(max = SettingsContentMaxWidth)
                            .fillMaxWidth()
                            .weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Spacing.lg)
                    ) {
                        StatsTotals(
                            total = view.rxTotal + view.txTotal,
                            uptimeSec = view.secondsTotal
                        )
                        Text(
                            stringResource(
                                if (view.period == StatsPeriod.DAY) R.string.stats_chart_hint_hour
                                else R.string.stats_chart_hint_day
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TrafficChart(
                            period = view.period,
                            points = view.points,
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        Spacer(Modifier.height(Spacing.sm))
                        TextButton(onClick = {
                            scope.launch { exportCsv(context) }
                        }) {
                            Text(stringResource(R.string.stats_export))
                        }
                        TextButton(onClick = { confirmClear = true }) {
                            Text(stringResource(R.string.stats_clear))
                        }
                        Spacer(Modifier.height(Spacing.sm))
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.stats_clear_title)) },
            text = { Text(stringResource(R.string.stats_clear_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clear()
                }) { Text(stringResource(R.string.stats_clear_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.accent_color_cancel))
                }
            }
        )
    }
}

/** Тоталы периода: вход / выход / время работы VPN. */
@Composable
private fun StatsTotals(
    total: Long,
    uptimeSec: Long
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            humanBytes(total),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            stringResource(R.string.stats_total),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.stats_uptime) + " " + humanDuration(uptimeSec),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Экспорт CSV: файл в кэш + системное «Поделиться» (Telegram/почта и т.д.). */
/** ��ᯮ�� CSV: 䠩� � ��� + ��⥬��� <����������> (Telegram/���� � �.�.). */
private suspend fun exportCsv(context: android.content.Context) {
    // Чтение и запись файлов - только вне Main-потока.
    val csv = withContext(Dispatchers.IO) {
        com.freeturn.app.domain.stats.StatsStore.csv(
            java.time.ZoneId.systemDefault(),
            com.freeturn.app.domain.stats.StatsPeriod.YEAR
        )
    }
    val dir = java.io.File(context.cacheDir, "export").apply { mkdirs() }
    val file = java.io.File(dir, "freefi_stats.csv")
    withContext(Dispatchers.IO) { file.writeText(csv) }
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(
            android.content.Intent.EXTRA_STREAM,
            androidx.core.content.FileProvider.getUriForFile(
                context,
                context.packageName + ".fileprovider",
                file
            )
        )
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        android.content.Intent.createChooser(send, "Экспорт статистики"),
        null
    )
}

/** Столбчатый график: суммарный трафик точки, подписи рисуются на канве. */
@Composable
private fun TrafficChart(
    period: StatsPeriod,
    points: List<com.freeturn.app.domain.stats.StatsPoint>,
    modifier: Modifier = Modifier
) {
    val barColor = MaterialTheme.colorScheme.primary
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier = modifier) {
        if (points.isEmpty()) return@Canvas
        val maxVal = points.maxOf { it.rx + it.tx }.coerceAtLeast(1L)
        val w = size.width
        val labelSpace = 24.dp.toPx()
        val chartH = size.height - labelSpace
        val group = w / points.size
        val barW = (group * 0.62f).coerceAtMost(46f)
        drawLine(axisColor, Offset(0f, chartH), Offset(w, chartH), strokeWidth = 2f)
        points.forEachIndexed { i, p ->
            val cx = group * i + group / 2
            val total = (p.rx + p.tx).toDouble() / maxVal * (chartH - 8)
            if (total > 0f) {
                drawRect(
                    barColor,
                    Offset(cx - barW / 2, chartH - total.toFloat()),
                    Size(barW, total.toFloat())
                )
            }
        }

        // Подписи оси - на нативной канве: один уровень, без переносов,
        // строго под своим столбцом (для дня - по границам отсеков 00..24).
        val labelPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            color = labelColor.toArgb()
            textSize = 10.sp.toPx()
        }
        val labelY = chartH + labelSpace * 0.78f
        val ticks = when (period) {
            // Отсеки 00, 04 ... 24: позиции на границах, края на «своём» краю.
            StatsPeriod.DAY -> {
                val names = listOf("00", "04", "08", "12", "16", "20", "24")
                (0..6).map { k ->
                    val align = when (k) {
                        0 -> android.graphics.Paint.Align.LEFT
                        6 -> android.graphics.Paint.Align.RIGHT
                        else -> android.graphics.Paint.Align.CENTER
                    }
                    Triple(w * k / 6f, names[k], align)
                }
            }
            StatsPeriod.MONTH ->
                // Не каждое число, а ровные отсеки: 1, 5, 10, 15, 20, 25, 30.
                points.withIndex()
                    .filter { it.value.label in setOf("1", "5", "10", "15", "20", "25", "30") }
                    .map { Triple(group * (it.index + 0.5f), it.value.label, android.graphics.Paint.Align.CENTER) }            else ->
                // Неделя (дни недели) и год (в январь... декабрь): подпись каждому.
                points.mapIndexed { i, p ->
                    Triple(group * (i + 0.5f), p.label, android.graphics.Paint.Align.CENTER)
                }
        }
        drawIntoCanvas { canvas ->
            val nc = canvas.nativeCanvas
            ticks.forEach { (x, text, align) ->
                labelPaint.textAlign = align
                nc.drawText(text, x, labelY, labelPaint)
            }
        }
    }
}

/** Байты человеко: 3.2 ГБ / 512 МБ / 750 КБ. */
internal fun humanBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0)
    val k = 1024.0
    return when {
        b >= 1L shl 30 -> String.format(java.util.Locale.ROOT, "%.1f ГБ", b / (k * k * k))
        b >= 1L shl 20 -> String.format(java.util.Locale.ROOT, "%.0f МБ", b / (k * k))
        b >= 1024L -> String.format(java.util.Locale.ROOT, "%.0f КБ", b / k)
        b > 0 -> "$b Б"
        else -> "0 Б"
    }
}

/** Секунды человеко: «2 сут 4 ч», «3 ч 5 мин», «меньше минуты». */
internal fun humanDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val days = s / 86400
    val hours = (s % 86400) / 3600
    val minutes = (s % 3600) / 60
    return when {
        days > 0 -> "$days сут $hours ч"
        hours > 0 -> "$hours ч $minutes мин"
        minutes > 0 -> "$minutes мин"
        s > 0 -> "меньше минуты"
        else -> "0 мин"
    }
}
