package com.freeturn.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

// Леденец: тёмные базы, чтобы белый текст читался; полосы - полупрозрачный сахар.
private val CandyGreen = Color(0xFF1E7A40)
private val CandyRed = Color(0xFFB53227)
private val SugarWhite = Color(0x59FFFFFF)
private val Snow = Color(0xFFFFFFFF)
private val OutlineDark = Color(0x8A000000)
private val CharmLine = Color(0x59000000)
private val CoalColor = Color(0xFF2E3338)
private val NoseOrange = Color(0xFFFF9838)
private val FaceColor = Color(0xFFF6D7B8)
private val StickBrown = Color(0xFF8A5A33)
private val HatRed = Color(0xFFD8453F)

/**
 * Полосатый фон-леденец кнопки-тарифа: базовый зелёный/красный по index,
 * белые диагональные полосы, тёмная грань между цветами и жирная тёмная
 * обводка самой кнопки. Клип по форме обязателен - полосы выходят за границы.
 */
fun Modifier.payCandyBackground(
    enabled: Boolean,
    index: Int,
    shape: Shape,
    stripe: Dp = 14.dp
): Modifier {
    if (!enabled) return this
    val base = if (index % 2 == 0) CandyGreen else CandyRed
    return drawBehind {
        val outline = shape.createOutline(size, drawContext.layoutDirection, this)
        val clip = Path().apply { addOutline(outline) }
        withTransform({ clipPath(clip) }) {
            // Однотонная база + белые диагональные полосы с тёмными гранями.
            drawRect(base, topLeft = Offset.Zero, size = size)
            withTransform({ rotate(-45f, pivot = Offset(size.width / 2f, size.height / 2f)) }) {
                val d = hypot(size.width, size.height)
                val x0 = size.width / 2f - d / 2f
                val y0 = size.height / 2f - d / 2f
                val step = stripe.toPx()
                var y = y0
                var i = 0
                while (y < y0 + d) {
                    if (i % 2 == 1) {
                        drawRect(SugarWhite, topLeft = Offset(x0, y), size = Size(d, step))
                        // Тёмная грань между цветами: сверху и снизу белой полосы.
                        drawLine(OutlineDark, Offset(x0, y), Offset(x0 + d, y), 1.2.dp.toPx())
                        drawLine(OutlineDark, Offset(x0, y + step), Offset(x0 + d, y + step), 1.2.dp.toPx())
                    }
                    y += step
                    i++
                }
            }
        }
    }
}

/** Белый текст с тонкой тёмной обводкой: нижний слой Stroke, верхний обычный. */
@Composable
fun OutlinedText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle
) {
    val density = LocalDensity.current.density
    val outlined = remember(style, density) {
        style.copy(
            color = OutlineDark,
            drawStyle = Stroke(width = 3f * density, join = StrokeJoin.Miter)
        )
    }
    Box(modifier) {
        Text(text = text, style = outlined)
        Text(text = text, style = style.copy(color = Color.White))
    }
}

/**
 * Декор сегмент-кнопки: снежная шапка по верхней кромке (клип по форме сегмента)
 * и персонаж: снеговик слева у «Продления», Дед Мороз справа у «Новой подписки».
 * count == 1 - только шапка, персонажи не нужны.
 */
fun Modifier.paySegmentDecor(enabled: Boolean, index: Int, count: Int, shape: Shape): Modifier {
    if (!enabled) return this
    return drawWithContent {
        drawContent()
        if (size.width < 56.dp.toPx() || size.height < 24.dp.toPx()) return@drawWithContent
        val outline = shape.createOutline(size, drawContext.layoutDirection, this)
        val clip = Path().apply { addOutline(outline) }
        val capH = (size.height * 0.18f).coerceIn(4.dp.toPx(), 9.dp.toPx())
        withTransform({ clipPath(clip) }) {
            drawSnowMound(capH)
        }
        when {
            count == 2 && index == 0 -> drawSegmentSnowman(size.height)
            count == 2 && index == 1 -> drawSegmentSanta(size)
        }
    }
}

/**
 * Снежная шапка на верхней кромке строки (сервер, строки листа выбора).
 * Клип по форме Surface.
 */
fun Modifier.payRowSnowCap(enabled: Boolean, shape: Shape): Modifier {
    if (!enabled) return this
    return drawWithContent {
        drawContent()
        if (size.width < 48.dp.toPx() || size.height < 24.dp.toPx()) return@drawWithContent
        val outline = shape.createOutline(size, drawContext.layoutDirection, this)
        val clip = Path().apply { addOutline(outline) }
        val capH = (size.height * 0.14f).coerceIn(4.dp.toPx(), 7.dp.toPx())
        withTransform({ clipPath(clip) }) {
            drawSnowMound(capH)
        }
    }
}

/** Белый сугроб по верхней кромке: волны через синус, форма детерминирована. */
private fun DrawScope.drawSnowMound(capH: Float) {
    val w = size.width
    val snow = Path().apply {
        moveTo(-1f, -1f)
        lineTo(w + 1f, -1f)
        var x = w + 1f
        var i = 0
        while (x > 1f) {
            val step = (w * 0.12f).coerceAtLeast(10.dp.toPx())
            val nx = (x - step).coerceAtLeast(1f)
            val dip = capH * (0.8f + 0.8f * abs(sin(i * 1.9f)))
            cubicTo(x - step * 0.3f, dip, nx + step * 0.3f, dip, nx, capH * 0.5f)
            x = nx
            i++
        }
        lineTo(1f, -1f)
        close()
    }
    translate(0f, 1.dp.toPx()) { drawPath(snow, Color.Black, alpha = 0.12f) }
    drawPath(snow, Snow)
}

/** Снеговик у левого сегмента: три круга с обводкой, руки, морковка, мини-шапка. */
private fun DrawScope.drawSegmentSnowman(buttonH: Float) {
    val cy = buttonH / 2f
    val cx = 20.dp.toPx()
    val b = 6.5.dp.toPx()
    val m = 5.dp.toPx()
    val h = 3.2.dp.toPx()
    val bc = Offset(cx, cy + 8.5.dp.toPx())
    val mc = Offset(cx + 0.5.dp.toPx(), bc.y - b - m + 1.dp.toPx())
    val hc = Offset(cx - 0.4.dp.toPx(), mc.y - m - h + 0.8.dp.toPx())

    drawLine(StickBrown, Offset(mc.x - m, mc.y), Offset(mc.x - m - 3.5.dp.toPx(), mc.y - 2.5.dp.toPx()), 0.9.dp.toPx(), cap = StrokeCap.Round)
    drawLine(StickBrown, Offset(mc.x + m, mc.y), Offset(mc.x + m + 3.5.dp.toPx(), mc.y - 2.8.dp.toPx()), 0.9.dp.toPx(), cap = StrokeCap.Round)

    drawCircle(Snow, b, bc)
    drawCircle(CharmLine, b, bc, style = Stroke(0.7.dp.toPx()))
    drawCircle(Snow, m, mc)
    drawCircle(CharmLine, m, mc, style = Stroke(0.7.dp.toPx()))
    drawCircle(Snow, h, hc)
    drawCircle(CharmLine, h, hc, style = Stroke(0.7.dp.toPx()))

    // Лицо и пуговицы
    drawCircle(CoalColor, 0.5.dp.toPx(), Offset(hc.x - 1.dp.toPx(), hc.y - 0.3.dp.toPx()))
    drawCircle(CoalColor, 0.5.dp.toPx(), Offset(hc.x + 1.dp.toPx(), hc.y - 0.3.dp.toPx()))
    drawCircle(NoseOrange, 0.8.dp.toPx(), Offset(hc.x + h + 0.2.dp.toPx(), hc.y + 0.2.dp.toPx()))
    drawCircle(CoalColor, 0.55.dp.toPx(), Offset(mc.x, mc.y - 1.2.dp.toPx()))
    drawCircle(CoalColor, 0.55.dp.toPx(), Offset(mc.x, mc.y + 1.dp.toPx()))

    // Красная мини-шапка с опушкой и помпоном
    val cone = Path().apply {
        moveTo(hc.x - h * 0.9f, hc.y - h * 0.5f)
        lineTo(hc.x + h * 0.9f, hc.y - h * 0.5f)
        lineTo(hc.x + h * 0.3f, hc.y - h - 3.2.dp.toPx())
        close()
    }
    drawPath(cone, HatRed)
    drawPath(cone, CharmLine, style = Stroke(0.5.dp.toPx()))
    drawLine(Snow, Offset(hc.x - h * 0.9f, hc.y - h * 0.5f), Offset(hc.x + h * 0.9f, hc.y - h * 0.5f), 1.4.dp.toPx(), cap = StrokeCap.Round)
    drawCircle(Snow, 0.9.dp.toPx(), Offset(hc.x + h * 0.3f, hc.y - h - 3.2.dp.toPx()))
}

/** Дед Мороз у правого сегмента: колпак с опушкой и помпоном, лицо, борода. */
private fun DrawScope.drawSegmentSanta(size: Size) {
    val cx = size.width - 20.dp.toPx()
    val cy = size.height / 2f
    val face = Offset(cx, cy + 4.dp.toPx())

    // Лицо, поверх нижней половины - борода с волнами по низу.
    drawCircle(FaceColor, 4.6.dp.toPx(), face)
    drawCircle(CharmLine, 4.6.dp.toPx(), face, style = Stroke(0.6.dp.toPx()))
    drawCircle(Snow, 5.8.dp.toPx(), Offset(cx, face.y + 2.6.dp.toPx()))
    drawCircle(CharmLine, 5.8.dp.toPx(), Offset(cx, face.y + 2.6.dp.toPx()), style = Stroke(0.6.dp.toPx()))
    drawCircle(Snow, 3.6.dp.toPx(), Offset(cx - 3.8.dp.toPx(), face.y + 4.6.dp.toPx()))
    drawCircle(Snow, 3.6.dp.toPx(), Offset(cx + 3.8.dp.toPx(), face.y + 4.6.dp.toPx()))
    drawCircle(Snow, 2.6.dp.toPx(), Offset(cx - 1.6.dp.toPx(), face.y + 6.2.dp.toPx()))
    drawCircle(Snow, 2.6.dp.toPx(), Offset(cx + 1.6.dp.toPx(), face.y + 6.2.dp.toPx()))

    drawCircle(CoalColor, 0.55.dp.toPx(), Offset(cx - 1.9.dp.toPx(), face.y - 1.4.dp.toPx()))
    drawCircle(CoalColor, 0.55.dp.toPx(), Offset(cx + 1.9.dp.toPx(), face.y - 1.4.dp.toPx()))
    drawCircle(NoseOrange, 1.dp.toPx(), Offset(cx, face.y + 0.6.dp.toPx()))

    // Колпак: опушка, красный конус, помпон
    val brimY = face.y - 3.dp.toPx()
    val cone = Path().apply {
        moveTo(cx - 4.8.dp.toPx(), brimY)
        cubicTo(cx - 4.dp.toPx(), brimY - 6.dp.toPx(), cx - 0.5.dp.toPx(), brimY - 9.5.dp.toPx(), cx + 5.5.dp.toPx(), brimY - 9.dp.toPx())
        lineTo(cx + 4.6.dp.toPx(), brimY)
        close()
    }
    drawPath(cone, HatRed)
    drawPath(cone, CharmLine, style = Stroke(0.5.dp.toPx()))
    drawOval(Snow, topLeft = Offset(cx - 5.4.dp.toPx(), brimY - 2.dp.toPx()), size = Size(10.8.dp.toPx(), 4.dp.toPx()))
    drawCircle(CharmLine, 1.9.dp.toPx(), Offset(cx + 5.5.dp.toPx(), brimY - 9.2.dp.toPx()))
    drawCircle(Snow, 1.6.dp.toPx(), Offset(cx + 5.5.dp.toPx(), brimY - 9.2.dp.toPx()))
}
