package com.freeturn.app.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.freeturn.app.domain.vkauth.VkOAuth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Тихое обновление токена ВК: невидимый WebView грузит OAuth ВК, сессия VK ID
 * в куках приложения позволяет нажать «Продолжить как <Имя>» без пользователя.
 * Провал - экран входа, нет сессии в куках или таймаут; ретраи, бюджет и
 * backoff - в вызывающем (см. ProxyService, prefs).
 *
 * Прикрепление к окну обязательно: неприкреплённый WebView SPA VK ID не
 * проживает - JS-клик проходит, но страница не двигается дальше. Поэтому при
 * разрешении «Поверх других окон» WebView отрисовывается в невидимом 1x1
 * оверлее (полный размер внутри, клиппинг наружу); без разрешения - как
 * получится, вызывающий всё равно имеет fallback.
 */
class VkTokenRefresher(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Новый access_token с vk_id из того же redirect'а; null - не дождались
     * (экран входа, нет кнопки, таймаут). budget - весь тайминг попытки: у
     * заблокированного старта он короткий, у фоновых попыток - полный.
     */
    suspend fun refresh(budgetMs: Long = DEFAULT_BUDGET_MS): Pair<String, String?>? =
        withContext(Dispatchers.Main) { runOnce(budgetMs) }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun runOnce(budgetMs: Long): Pair<String, String?>? {
        val result = CompletableDeferred<Pair<String, String?>?>()
        // Таймер и поллинг - на Handler, а не на View.postDelayed: WebView ни к
        // чему не прикреплён, его отложенные колбэки не тикают и попытка висла
        // без ответа до полного бюджета вызывающего.
        val handler = Handler(Looper.getMainLooper())
        val timeout = Runnable { result.complete(null) }
        val web = buildWebView(result, handler)
        var overlayRoot: View? = null
        if (Build.VERSION.SDK_INT >= 26 && Settings.canDrawOverlays(appContext)) {
            overlayRoot = attachOverlay(web)
        } else {
            Log.d(TAG, "overlay: нет - попытка в голом WebView")
        }
        var lastClickAt = 0L
        val poll = object : Runnable {
            override fun run() {
                if (result.isCompleted) return
                val allowClick = System.currentTimeMillis() - lastClickAt >= CLICK_REPEAT_MS
                web.evaluateJavascript(VkOAuth.continueJs(allowClick)) { answer ->
                    val state = answer?.trim('"') ?: ""
                    Log.d(TAG, "poll: $state")
                    when {
                        state == "login" ->
                            // Вместо «Продолжить» открылся экран входа: сессии
                            // в куках нет, тихо не выйдет - сдаёмся сразу.
                            result.complete(null)
                        state.startsWith("clicked:") || state.startsWith("seen:") -> {
                            if (state.startsWith("clicked:")) {
                                lastClickAt = System.currentTimeMillis()
                            }
                        }
                    }
                }
                if (!result.isCompleted) handler.postDelayed(this, POLL_MS)
            }
        }
        handler.postDelayed(timeout, budgetMs)
        handler.postDelayed(poll, POLL_MS)
        Log.d(TAG, "silent refresh: start")
        try {
            val outcome = result.await()
            Log.d(TAG, if (outcome == null) "silent refresh: провал" else "silent refresh: токен получен")
            return outcome
        } finally {
            handler.removeCallbacksAndMessages(null)
            overlayRoot?.let { root ->
                val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                runCatching { wm.removeView(root) }
            }
            web.destroy()
        }
    }

    /**
     * Оверлей на весь экран: SPA VK ID требует нормального окна - в 1x1 окне
     * страница не оживает даже при полной раскладке. Альфа почти нулевая,
     * чтобы попытка оставалась незаметной.
     */
    private fun attachOverlay(web: WebView): View {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val root = FrameLayout(appContext)
        root.alpha = OVERLAY_ALPHA
        root.addView(
            web,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(root, params)
        Log.d(TAG, "overlay: прикреплён")
        return root
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(
        result: CompletableDeferred<Pair<String, String?>?>,
        handler: Handler
    ): WebView {
        var reloads = 0
        return WebView(appContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = settings.userAgentString.replace("; wv)", ")")
            setBackgroundColor(android.graphics.Color.WHITE)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    Log.d(TAG, "navigate: ${request.url}")
                    checkToken(view, request.url.toString(), result)
                    val scheme = request.url.scheme ?: ""
                    // intent:// (вход через приложение/QR) WebView не умеет:
                    // блокируем, чтобы страница не пустела.
                    if (scheme == "intent" || scheme == "vkru" || scheme == "vk") return true
                    return false
                }

                override fun doUpdateVisitedHistory(
                    view: WebView,
                    url: String?,
                    isReload: Boolean
                ) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    Log.d(TAG, "history: $url")
                    url?.let { checkToken(view, it, result) }
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    Log.d(TAG, "error: ${request.url} ${error.description}")
                    // Ошибка навигации оставляет пустую страницу: возвращаемся
                    // на OAuth, ограничивая число перезагрузок.
                    if (request.isForMainFrame && reloads < MAX_RELOADS && !result.isCompleted) {
                        reloads++
                        handler.postDelayed({ view.loadUrl(VkOAuth.AUTHORIZE_URL) }, 400)
                    }
                }
            }
            loadUrl(VkOAuth.AUTHORIZE_URL)
        }
    }

    private fun checkToken(view: WebView, url: String, result: CompletableDeferred<Pair<String, String?>?>) {
        if (result.isCompleted) return
        val token = VkOAuth.parseToken(url) ?: return
        // blank.html пустой: загрузку гасим сразу, дальше она ничего не даст.
        view.stopLoading()
        result.complete(token to VkOAuth.parseUserId(url))
    }

    private companion object {
        const val TAG = "VkAuth"

        /** Бюджет по умолчанию: VK ID успевает отрисовать «Продолжить» и redirect. */
        const val DEFAULT_BUDGET_MS = 45_000L

        /** SPA: кнопка может появиться в любой момент, опрашиваем по кругу. */
        const val POLL_MS = 800L

        /** Повторный клик по той же кнопке не чаще этого интервала. */
        const val CLICK_REPEAT_MS = 5_000L

        /** Альфа оверлея: почти нулевая, но не 0 - нулевая отключает отрисовку. */
        const val OVERLAY_ALPHA = 0.02f

        const val MAX_RELOADS = 3
    }
}
