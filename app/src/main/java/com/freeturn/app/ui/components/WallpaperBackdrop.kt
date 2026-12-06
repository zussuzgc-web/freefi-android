package com.freeturn.app.ui.components

import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.view.TextureView
import android.widget.ImageView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.freeturn.app.domain.wallpaper.WallpaperFit
import com.freeturn.app.domain.wallpaper.WallpaperStore
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Чем является файл фона: графика, GIF или видео (по магическим байтам). */
private enum class MediaKind { IMAGE, GIF, VIDEO }

/** Признаки видео: MP4/MOV/3GP - «ftyp» на офсете 4, WebM/MKV - EBML-заголовок. */
private fun sniffKind(file: File): MediaKind {
    if (!file.isFile || file.length() == 0L) return MediaKind.IMAGE
    return runCatching {
        val h = ByteArray(12)
        RandomAccessFile(file, "r").use { raf -> raf.readFully(h) }
        val ftyp = h[4] == 'f'.code.toByte() && h[5] == 't'.code.toByte() &&
            h[6] == 'y'.code.toByte() && h[7] == 'p'.code.toByte()
        val ebml = h[0].toInt() == 0x1A && h[1].toInt() == 0x45 &&
            h[2].toInt() == 0xDF && h[3].toInt() == 0xA3
        val gif = h[0] == 'G'.code.toByte() && h[1] == 'I'.code.toByte() && h[2] == 'F'.code.toByte()
        when {
            ftyp || ebml -> MediaKind.VIDEO
            gif -> MediaKind.GIF
            else -> MediaKind.IMAGE
        }
    }.getOrDefault(MediaKind.IMAGE)
}

/**
 * Фон главного экрана: фото/GIF или видео (без звука, по кругу), фиксированное
 * или случайное из папки ([WallpaperStore]). GIF и видео ставятся на паузу,
 * когда приложение уходит в фон. Опции: размытие (API 31+), тёмная и светлая
 * вуали, режим вписывания [fit].
 */
@Composable
fun WallpaperBackdrop(
    file: File?,
    fit: WallpaperFit,
    scrimDark: Boolean,
    scrimLight: Boolean,
    blur: Boolean,
    videoSound: Boolean,
    modifier: Modifier = Modifier
) {
    if (file == null) return
    val kind = remember(file) { sniffKind(file) }

    val baseModifier = if (blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        modifier.fillMaxSize().blur(10.dp)
    } else {
        modifier.fillMaxSize()
    }

    when (kind) {
        MediaKind.VIDEO -> VideoBackdrop(
            file = file,
            fit = fit,
            sound = videoSound,
            modifier = baseModifier
        )
        else -> ImageGifBackdrop(file = file, fit = fit, modifier = baseModifier)
    }

    if (scrimDark) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(Color(0f, 0f, 0f, 0.35f))
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color(0f, 0f, 0f, 0.55f))
                )
            )
        }
    }
    if (scrimLight) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(Color(1f, 1f, 1f, 0.25f))
        }
    }
}

/** Фото/GIF через ImageView. */
@Composable
private fun ImageGifBackdrop(
    file: File,
    fit: WallpaperFit,
    modifier: Modifier
) {
    val drawable by produceState<Drawable?>(initialValue = null, file) {
        value = decodeDrawable(file)
    }
    if (drawable == null) return
    val scaleType = when (fit) {
        WallpaperFit.STRETCH -> ImageView.ScaleType.FIT_XY
        WallpaperFit.CONTAIN -> ImageView.ScaleType.FIT_CENTER
        WallpaperFit.CROP -> ImageView.ScaleType.CENTER_CROP
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            ImageView(ctx).apply {
                this.scaleType = scaleType
                setImageDrawable(drawable)
                (drawable as? Animatable)?.start()
            }
        },
        update = { view ->
            if (view.scaleType != scaleType) view.scaleType = scaleType
            val current = drawable
            if (view.drawable !== current) {
                (view.drawable as? Animatable)?.stop()
                view.setImageDrawable(current)
            }
            (current as? Animatable)?.start()
        }
    )

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, drawable) {
        val anim = drawable as? Animatable
        anim?.start()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> anim?.stop()
                Lifecycle.Event.ON_RESUME -> anim?.start()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            anim?.stop()
        }
    }
}

/**
 * Видео через TextureView + MediaPlayer: без звука, по кругу, пауза в фоне.
 * TextureView не имеет ScaleType - вписывание делается матрицей [applyVideoFit].
 */
@Composable
private fun VideoBackdrop(
    file: File,
    fit: WallpaperFit,
    sound: Boolean,
    modifier: Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Состояние TextureView-поверхности и заново созданного плеера.
    var surfaceTexture by remember { mutableStateOf<SurfaceTexture?>(null) }
    var textureView by remember { mutableStateOf<TextureView?>(null) }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        surfaceTexture = st
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        surfaceTexture = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }.also { textureView = it }
        }
    )

    // Плеер живёт, пока живы файл и поверхность; смена звука/fit пересоздаёт эффект.
    DisposableEffect(file, surfaceTexture, fit, sound) {
        val st = surfaceTexture ?: return@DisposableEffect onDispose { }
        var mp: MediaPlayer? = null
        runCatching {
            mp = MediaPlayer.create(context, Uri.fromFile(file))?.apply {
                isLooping = true
                // Звук по настройке; по умолчанию фон беззвучный.
                setVolume(if (sound) 1f else 0f, if (sound) 1f else 0f)
                setSurface(android.view.Surface(st))
                start()
            }
        }
        mp?.let { p ->
            textureView?.let { tv ->
                // Размеры кадра известны после prepare - применяем вписывание сразу.
                applyVideoFit(tv, p.videoWidth, p.videoHeight, fit)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> runCatching { mp?.pause() }
                Lifecycle.Event.ON_RESUME -> runCatching { mp?.start() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mp?.runCatching { stop(); release() }
        }
    }
}

/** Матрица TextureView под режим вписывания; размеры вью и видео известны из плеера. */
private fun applyVideoFit(tv: TextureView, vw: Int, vh: Int, fit: WallpaperFit) {
    val sw = tv.width.toFloat()
    val sh = tv.height.toFloat()
    if (sw <= 0f || sh <= 0f || vw <= 0 || vh <= 0) return
    val m = when (fit) {
        WallpaperFit.STRETCH -> Matrix() // Дефолт: растяжение на весь вью.
        WallpaperFit.CROP -> {
            val scale = maxOf(sw / vw, sh / vh)
            Matrix().apply {
                setScale(scale, scale)
                postTranslate((sw - vw * scale) / 2f, (sh - vh * scale) / 2f)
            }
        }
        WallpaperFit.CONTAIN -> {
            val scale = minOf(sw / vw, sh / vh)
            Matrix().apply {
                setScale(scale, scale)
                postTranslate((sw - vw * scale) / 2f, (sh - vh * scale) / 2f)
            }
        }
    }
    tv.setTransform(m)
}

private suspend fun decodeDrawable(file: File): Drawable? = withContext(Dispatchers.IO) {
    // ImageDecoder требует API 28+; старые устройства просто получают штатный фон.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return@withContext null
    if (!file.isFile || file.length() == 0L) return@withContext null
    try {
        val source = ImageDecoder.createSource(file)
        ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
            // Даунсэмпл с сохранением пропорций: огромные фото не съедают память.
            val longest = maxOf(info.size.width, info.size.height)
            var sample = 1
            while (longest / (sample * 2) >= 1440) sample *= 2
            if (sample > 1) decoder.setTargetSampleSize(sample)
        }
    } catch (_: Throwable) {
        null
    }
}
