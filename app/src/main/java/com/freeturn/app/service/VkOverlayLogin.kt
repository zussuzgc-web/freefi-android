package com.freeturn.app.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.freeturn.app.domain.vkauth.VkOAuth

/**
 * Интерактивное окно входа в ВК поверх всего экрана: тот же оверлей, что у
 * тихого refresh'а, но с пальцем, клавиатурой и кнопкой «Закрыть». Нужен,
 * потому что WebView внутри окон приложения (диалог, активность) на части
 * устройств перестаёт рисовать страницу (серый экран), а отдельное окно
 * рендерит надёжно - проверено живой страницей VK ID.
 *
 * Все методы VK ID работают: intent:// («Войти через приложение») запускает
 * приложение ВК, как это делает браузер; телефон/почта - прямо в окне.
 * Оверлей всегда поверх всех окон: чтобы приложение ВК было доступно пальцу,
 * на время перехода окно прячется ([hide]) и возвращается, когда вызывающий
 * снова на экране ([show]).
 */
class VkOverlayLogin(
    context: Context,
    private val onToken: (token: String, userId: String?) -> Unit,
    private val onDismiss: () -> Unit
) {

    private val appContext = context.applicationContext
    private var web: WebView? = null
    private var root: View? = null
    private var errorCard: View? = null
    private var progress: View? = null
    private var delivered = false
    private var hidden = false
    private var finishing = false

    /** Окно спрятано ради чужого приложения: вызывающий вернёт его через [show]. */
    fun isHidden(): Boolean = hidden

    /** Окно прикрепляется на главном потоке; без разрешения - обычный провал. */
    fun show() {
        Handler(Looper.getMainLooper()).post {
            if (delivered) return@post
            hidden = false
            if (root != null) return@post
            attach()
        }
    }

    /** Спрятать окно, не убивая страницу: переходим в чужое приложение. */
    fun hide() {
        Handler(Looper.getMainLooper()).post {
            val current = root ?: return@post
            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            runCatching { wm.removeView(current) }
            root = null
            hidden = true
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun attach() {
        if (Build.VERSION.SDK_INT < 26 || !Settings.canDrawOverlays(appContext)) {
            Log.d(TAG, "overlay login: нет разрешения")
            onDismiss()
            return
        }
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val bar = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val progressView = ProgressBar(appContext).apply { visibility = View.GONE }
        progress = progressView
        bar.addView(
            progressView,
            LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                gravity = Gravity.CENTER_VERTICAL
                rightMargin = dp(10)
            }
        )
        val close = Button(appContext).apply { text = CLOSE_LABEL }
        close.setOnClickListener { finish(null, null) }
        bar.addView(
            close,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val card = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(16).toFloat()
            }
            elevation = dp(4).toFloat()
            setPadding(dp(20), dp(16), dp(20), dp(16))
            addView(
                TextView(appContext).apply {
                    text = LOAD_ERROR_TEXT
                    textSize = 15f
                    setTextColor(TEXT_COLOR)
                }
            )
            addView(
                Button(appContext).apply {
                    text = RETRY_LABEL
                    setOnClickListener {
                        errorCard?.visibility = View.GONE
                        web?.reload()
                    }
                }
            )
        }
        errorCard = card
        // WebView один на всё окно: пересоздание после hide() убило бы состояние
        // страницы ровно в момент, когда VK ID ждёт подтверждения из приложения.
        val web = this.web ?: WebView(appContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = settings.userAgentString.replace("; wv)", ")")
            setBackgroundColor(Color.WHITE)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val url = request.url
                    Log.d(TAG, "login navigate: $url")
                    deliver(url.toString())
                    when (url.scheme) {
                        // «Войти через приложение»: как браузер - запускаем
                        // приложение ВК; без него - fallback-адрес из intent'а.
                        "intent" -> {
                            return try {
                                val intent = Intent.parseUri(
                                    url.toString(),
                                    Intent.URI_INTENT_SCHEME
                                )
                                intent.addCategory(Intent.CATEGORY_BROWSABLE)
                                intent.component = null
                                intent.selector = null
                                // Окно живёт в контексте приложения: без
                                // FLAG_ACTIVITY_NEW_TASK startActivity упадёт.
                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                appContext.startActivity(intent)
                                // Оверлей поверх всех окон: прячемся, чтобы
                                // приложение ВК стало доступно пальцу. Окно
                                // вернётся, когда вызывающий снова на экране.
                                hide()
                                true
                            } catch (e: Exception) {
                                val fallback = Regex("S\\.browser_fallback_url=([^;]+)")
                                    .find(url.toString())?.groupValues?.get(1)
                                if (fallback != null) {
                                    view.loadUrl(Uri.decode(fallback))
                                    true
                                } else true
                            }
                        }
                        "vkru", "vk" -> return true
                        else -> return false
                    }
                }

                override fun doUpdateVisitedHistory(
                    view: WebView,
                    url: String?,
                    isReload: Boolean
                ) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    url?.let { deliver(it) }
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    this@VkOverlayLogin.progress?.visibility = View.VISIBLE
                    this@VkOverlayLogin.errorCard?.visibility = View.GONE
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    this@VkOverlayLogin.progress?.visibility = View.GONE
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    Log.d(TAG, "login error: ${request.url} ${error.description}")
                    if (request.isForMainFrame && !delivered) {
                        this@VkOverlayLogin.progress?.visibility = View.GONE
                        this@VkOverlayLogin.errorCard?.visibility = View.VISIBLE
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceResponse
                ) {
                    if (request.isForMainFrame && !delivered) {
                        this@VkOverlayLogin.progress?.visibility = View.GONE
                        this@VkOverlayLogin.errorCard?.visibility = View.VISIBLE
                    }
                }
            }
            loadUrl(VkOAuth.AUTHORIZE_URL)
        }.also { this.web = it }
        val container = FrameLayout(appContext)
        container.addView(
            web,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        container.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
                leftMargin = dp(32)
                rightMargin = dp(32)
            }
        )
        val root = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            addView(
                bar,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                container,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
        }
        this.root = root
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            0,
            PixelFormat.OPAQUE
        )
        wm.addView(root, params)
        Log.d(TAG, "overlay login: открыт")
    }

    private fun deliver(url: String) {
        if (delivered) return
        val token = VkOAuth.parseToken(url) ?: return
        delivered = true
        finish(token, VkOAuth.parseUserId(url))
    }

    private fun finish(token: String?, userId: String?) {
        if (finishing) return
        finishing = true
        root?.let {
            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            runCatching { wm.removeView(it) }
        }
        web?.destroy()
        root = null
        web = null
        hidden = false
        if (token != null) onToken(token, userId) else onDismiss()
    }

    private fun dp(value: Int): Int =
        (value * appContext.resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "VkAuth"
        const val CLOSE_LABEL = "Закрыть"
        const val LOAD_ERROR_TEXT = "Не удалось загрузить страницу ВК"
        const val RETRY_LABEL = "Повторить"
        const val TEXT_COLOR = 0xFF202124.toInt()
    }
}
