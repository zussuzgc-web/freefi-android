package com.freeturn.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.freeturn.app.ui.theme.LocalReducedMotion
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Сезонный флаг новогоднего декора, в пару к AUTUMN_VIBE у героя: после праздников
 * гасим снег и шапки одной константой, тумблер в настройках при этом остаётся.
 */
internal const val NEW_YEAR_VIBE = true

private val SnowColor = Color(0xFFFFFFFF)
private val SparkleColor = Color(0xFF9EDBFF)

private const val FLAKE_COUNT = 54
private val TAU = (2.0 * PI).toFloat()

private class Flake(
    val x: Float,
    val y: Float,
    val speed: Float,
    val sizeDp: Float,
    val sway: Float,
    val swaySpeed: Float,
    val phase: Float,
    val alpha: Float,
)

/**
 * Снег на фоне главного экрана: три «глубины» хлопьев (дальние мельче, медленнее
 * и бледнее), плавный боковой занос синусом и мягкое свечение вокруг хлопа, чтобы
 * снег читался и на светлых обоях. Время тикает состоянием, которое читается
 * в фазе отрисовки Canvas - рекомпозиции экрана каждый кадр нет. При reduced
 * motion анимация не запускается, остаётся статичный кадр снега.
 */
@Composable
fun SnowfallOverlay(enabled: Boolean, modifier: Modifier = Modifier) {
    if (!NEW_YEAR_VIBE || !enabled) return
    val reducedMotion = LocalReducedMotion.current
    val flakes = remember { buildFlakes() }
    val time = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                // Клампим шаг: после возврата из фона не прыгаем на часы пропуска.
                if (last != 0L) time.floatValue += ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                last = now
            }
        }
    }

    Canvas(modifier) {
        val t = time.floatValue
        flakes.forEach { f ->
            // Поле шире экрана на занос, вертикальный цикл с запасом - хлопья
            // уходят за нижний край и приходят сверху незаметно.
            val y = ((f.y + f.speed * t) % 1.1f) - 0.05f
            val x = f.x + f.sway * sin(t * f.swaySpeed * TAU + f.phase)
            // Мелкие хлопья мерцают: лёгкий намёк на блики, не ёлочная гирлянда.
            val a = if (f.sizeDp < 2f) f.alpha * (0.75f + 0.25f * sin(t * 1.7f + f.phase)) else f.alpha
            val center = Offset(x * size.width, y * size.height)
            val radius = f.sizeDp.dp.toPx() / 2f
            drawCircle(SnowColor, radius * 2.2f, center, alpha = (a * 0.25f).coerceIn(0f, 1f))
            drawCircle(SnowColor, radius, center, alpha = a.coerceIn(0f, 1f))
        }
    }
}

private fun buildFlakes(): List<Flake> {
    val rnd = Random(20261224)
    return List(FLAKE_COUNT) {
        // depth 0 = далёкий план, 1 = у стекла: крупнее, быстрее, ярче.
        val depth = rnd.nextFloat()
        Flake(
            x = -0.02f + rnd.nextFloat() * 1.04f,
            y = rnd.nextFloat(),
            speed = 0.05f + depth * 0.09f + rnd.nextFloat() * 0.02f,
            sizeDp = 1.1f + depth * depth * 3.4f,
            sway = 0.008f + depth * 0.03f,
            swaySpeed = 0.12f + rnd.nextFloat() * 0.35f,
            phase = rnd.nextFloat() * TAU,
            alpha = 0.3f + depth * 0.6f,
        )
    }
}

/**
 * Снег на верхней кромке кнопки: тонкий сугроб с волнами и подтёками по всей
 * кромке (горизонтальный), плюс игрушка (подарок/снеговик/шапка Деда) сбоку,
 * которая может выглядывать за кромку. Всё детерминировано размером кнопки.
 */
fun Modifier.newYearSnowCap(
    enabled: Boolean,
    shape: Shape,
    charmIndex: Int = 0
): Modifier {
    if (!NEW_YEAR_VIBE || !enabled) return this
    return drawWithContent {
        drawContent()
        if (size.width < 32.dp.toPx() || size.height < 20.dp.toPx()) return@drawWithContent

        val outline = shape.createOutline(size, drawContext.layoutDirection, this)
        val clip = Path().apply { addOutline(outline) }
        // Seed от размера: сугроб не перегенерируется на каждой перерисовке.
        val rnd = Random(size.width.toInt() * 48271 + size.height.toInt())
        val capH = (size.height * 0.20f).coerceIn(3.dp.toPx(), 8.dp.toPx())

        withTransform({ clipPath(clip) }) {
            drawSnowMound(capH, rnd)
        }
        // Игрушка сбоку: чередует сторону от кнопки к кнопке.
        drawCapCharm(size.width, size.height, capH, charmIndex, charmIndex % 2 == 0, rnd)
    }
}

/** Тонкий снежный слой по верхней кромке: волны и подтёки, горизонтальный. */
private fun DrawScope.drawSnowMound(capH: Float, rnd: Random) {
    val w = size.width
    val snow = Path().apply {
        moveTo(-1f, -1f)
        lineTo(w + 1f, -1f)
        var x = w + 1f
        var y = capH * 0.5f
        lineTo(x, y)
        var i = 0
        while (x > 1f) {
            val step = (w * (0.12f + rnd.nextFloat() * 0.18f)).coerceAtLeast(8.dp.toPx())
            val nx = (x - step).coerceAtLeast(1f)
            // Каждая третья волна - удлинённая капля: читается как подтёк снега.
            val deep = i % 3 == 2
            val dip = capH * (if (deep) 1.1f + rnd.nextFloat() * 0.45f else 0.7f + rnd.nextFloat() * 0.5f)
            val endY = capH * (0.4f + rnd.nextFloat() * 0.3f)
            cubicTo(
                x - step * 0.3f, y + dip,
                nx + step * 0.3f, endY + dip * 0.7f,
                nx, endY
            )
            x = nx
            y = endY
            i++
        }
        lineTo(1f, -1f)
        close()
    }
    // Мягкая тень под сугробом: отделяет снег от кнопки на светлых темах.
    translate(0f, 1.dp.toPx()) {
        drawPath(snow, Color.Black, alpha = 0.15f)
    }
    drawPath(snow, SnowColor, alpha = 0.96f)
    repeat(2) {
        val sx = rnd.nextFloat() * w
        val sy = rnd.nextFloat() * capH * 0.7f
        drawCircle(SparkleColor, 1.1.dp.toPx(), Offset(sx, sy), alpha = 0.8f)
    }
}

private val CandyRed = Color(0xFFE04B41)
private val HatRed = Color(0xFFD8453F)
private val NoseOrange = Color(0xFFFF9838)
private val CoalColor = Color(0xFF2E3338)
private val StickBrown = Color(0xFF8A5A33)

/** Обводка игрушек: на светлой теме белые фигуры без неё пропадают. */
private val CharmOutline = Color(0x59000000)

/**
 * Игрушка на снежной шапке кнопки: снеговик, леденец или шапка Деда. Тип задаёт
 * вызывающий код ([charmIndex] % 3), поэтому все три вида гарантированно видны
 * на экране. Размер - от высоты кнопки: на капсулах крупнее, на чипах компактнее.
 * Рисуется после клипа, поэтому верх выглядывает над кромкой - как вещи,
 * воткнутые в снег.
 */
private fun DrawScope.drawCapCharm(
    w: Float,
    h: Float,
    capH: Float,
    charmIndex: Int,
    leftSide: Boolean,
    rnd: Random
) {
    val kind = charmIndex.mod(3)
    val s = (h / 40.dp.toPx()).coerceIn(0.7f, 1.05f)
    val cx = w * (if (leftSide) 0.18f else 0.82f)
    val baseY = capH * 0.85f
    when (kind) {
        0 -> drawCandyCane(cx, baseY + 1.dp.toPx(), 10.dp * s)
        1 -> drawMiniSnowman(cx, baseY, s)
        else -> drawSantaHat(cx, baseY, scale = 0.7f * s, tiltDeg = -8f)
    }
}

/**
 * Леденец-тросточка: вертикальная палка с крючком наверху, целиком над снегом.
 * Полосы - чередующиеся сегменты вдоль кривой с круглыми срезами.
 */
private fun DrawScope.drawCandyCane(x: Float, snowY: Float, tall: Dp) {
    val top = snowY - tall.toPx()
    val p0 = Offset(x, snowY)
    val p1 = Offset(x - 2.dp.toPx(), top + 4.dp.toPx())
    val p2 = Offset(x + 8.dp.toPx(), top - 2.dp.toPx())
    val p3 = Offset(x + 9.dp.toPx(), top + 5.dp.toPx())
    val steps = 10
    val pts = List(steps + 1) { i ->
        val t = i.toFloat() / steps
        val mt = 1f - t
        Offset(
            mt * mt * mt * p0.x + 3 * mt * mt * t * p1.x + 3 * mt * t * t * p2.x + t * t * t * p3.x,
            mt * mt * mt * p0.y + 3 * mt * mt * t * p1.y + 3 * mt * t * t * p2.y + t * t * t * p3.y
        )
    }
    for (i in 0 until steps) {
        drawLine(CharmOutline, pts[i], pts[i + 1], 4.8.dp.toPx(), cap = StrokeCap.Round)
    }
    for (i in 0 until steps) {
        val color = if ((i / 2) % 2 == 0) SnowColor else CandyRed
        drawLine(color, pts[i], pts[i + 1], 3.6.dp.toPx(), cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawMiniSnowman(cx: Float, baseY: Float, s: Float) {
    val b = 4.6.dp.toPx() * s
    val m = 3.4.dp.toPx() * s
    val h = 2.4.dp.toPx() * s
    val bc = Offset(cx, baseY - b)
    val mc = Offset(cx + 0.4.dp.toPx() * s, bc.y - b - m + 0.6.dp.toPx() * s)
    val hc = Offset(cx - 0.2.dp.toPx() * s, mc.y - m - h + 0.4.dp.toPx() * s)

    drawLine(StickBrown, Offset(mc.x - m, mc.y), Offset(mc.x - m - 3.5.dp.toPx() * s, mc.y - 2.5.dp.toPx() * s), 0.9.dp.toPx() * s)
    drawLine(StickBrown, Offset(mc.x + m, mc.y), Offset(mc.x + m + 3.5.dp.toPx() * s, mc.y - 2.8.dp.toPx() * s), 0.9.dp.toPx() * s)

    drawCircle(SnowColor, b, bc, alpha = 0.98f)
    drawCircle(SnowColor, m, mc, alpha = 0.98f)
    drawCircle(SnowColor, h, hc, alpha = 0.98f)
    listOf(bc to b, mc to m, hc to h).forEach { (c, r) ->
        drawCircle(CharmOutline, r, c, style = Stroke(0.6.dp.toPx()))
    }
    // Лицо: глаза-угольки, морковка и пара пуговиц.
    drawCircle(CoalColor, 0.55.dp.toPx() * s, Offset(hc.x - 1.2.dp.toPx() * s, hc.y - 0.4.dp.toPx() * s))
    drawCircle(CoalColor, 0.55.dp.toPx() * s, Offset(hc.x + 1.2.dp.toPx() * s, hc.y - 0.4.dp.toPx() * s))
    drawCircle(NoseOrange, 0.9.dp.toPx() * s, Offset(hc.x + h + 0.3.dp.toPx() * s, hc.y + 0.3.dp.toPx() * s))
    drawCircle(CoalColor, 0.6.dp.toPx() * s, Offset(mc.x, mc.y - 1.4.dp.toPx() * s))
    drawCircle(CoalColor, 0.6.dp.toPx() * s, Offset(mc.x, mc.y + 1.2.dp.toPx() * s))
    drawSantaHat(hc.x, hc.y - h * 0.5f, scale = 0.34f * s, tiltDeg = -12f)
}

/**
 * Шапка: красный колпак с белой опушкой и помпоном. [scale] общий, [tiltDeg]
 * наклоняет весь силуэт - той же парой рисуются мини-шапки на снеговике.
 */
private fun DrawScope.drawSantaHat(cx: Float, cy: Float, scale: Float, tiltDeg: Float) {
    withTransform({ rotate(tiltDeg, pivot = Offset(cx, cy)) }) {
        withTransform({ scale(scale, scale, pivot = Offset(cx, cy)) }) {
            val brimY = cy
            val cone = Path().apply {
                moveTo(cx - 6.dp.toPx(), brimY)
                cubicTo(cx - 5.dp.toPx(), brimY - 9.dp.toPx(), cx + 1.dp.toPx(), brimY - 15.dp.toPx(), cx + 9.dp.toPx(), brimY - 13.dp.toPx())
                lineTo(cx + 8.dp.toPx(), brimY - 1.dp.toPx())
                close()
            }
            drawPath(cone, HatRed)
            drawPath(cone, CharmOutline, style = Stroke(0.5.dp.toPx()))
            drawOval(CharmOutline, topLeft = Offset(cx - 7.5.dp.toPx(), brimY - 2.5.dp.toPx()), size = Size(17.dp.toPx(), 5.5.dp.toPx()))
            drawOval(SnowColor, topLeft = Offset(cx - 7.dp.toPx(), brimY - 2.dp.toPx()), size = Size(16.dp.toPx(), 4.5.dp.toPx()))
            drawCircle(CharmOutline, 2.8.dp.toPx(), Offset(cx + 9.5.dp.toPx(), brimY - 13.5.dp.toPx()))
            drawCircle(SnowColor, 2.4.dp.toPx(), Offset(cx + 9.5.dp.toPx(), brimY - 13.5.dp.toPx()))
        }
    }
}

