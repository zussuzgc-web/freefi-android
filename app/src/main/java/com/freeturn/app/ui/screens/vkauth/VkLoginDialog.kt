@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.freeturn.app.ui.screens.vkauth

import android.annotation.SuppressLint
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.freeturn.app.R
import com.freeturn.app.domain.vkauth.VkOAuth
import com.freeturn.app.ui.theme.Spacing

/**
 * Ручной вход в ВК ради токена звонков. WebView грузит OAuth ВК: VK ID может
 * показать «Продолжить как <Имя>» (сессия живёт в куках), иначе пользователь
 * входит сам. Токен достаётся из redirect'а на blank.html; пустая страница
 * там же гасится, диалог закрывает получатель токена.
 */
@Composable
fun VkLoginScreen(
    onToken: (token: String, userId: String?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            stringResource(R.string.vk_login_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            stringResource(R.string.vk_login_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    TextButton(onClick = {
                        // Запасной путь, если WebView снова капризничает:
                        // браузер возвращает токен на схеме приложения сам.
                        context.startActivity(
                            android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(VkOAuth.AUTHORIZE_URL)
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }) {
                        Text(stringResource(R.string.vk_login_open_browser))
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.captcha_close))
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            VkAuthWebView(onToken = onToken)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun VkAuthWebView(onToken: (token: String, userId: String?) -> Unit) {
    val context = LocalContext.current
    var progress by remember { mutableFloatStateOf(0f) }
    var loading by remember { mutableStateOf(true) }
    var showError by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                // Токен может прийти и через shouldOverrideUrlLoading, и через
                // doUpdateVisitedHistory - отдаём первый, второй пропускаем.
                var delivered = false
                fun deliver(view: WebView, url: String) {
                    android.util.Log.d("VkAuth", "navigate: ${url.take(160)}")
                    if (delivered) return
                    val token = VkOAuth.parseToken(url)
                    if (token == null) return
                    android.util.Log.d("VkAuth", "token captured, len=${token.length}")
                    delivered = true
                    // blank.html пустой: останов сразу, иначе WebView остался бы
                    // на пустой странице.
                    view.stopLoading()
                    onToken(token, VkOAuth.parseUserId(url))
                }
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = settings.userAgentString.replace("; wv)", ")")
                    // Диалоговое окно на этом устройстве оставляет WebView
                    // прозрачным: страница рисует контент, но не фон - белый
                    // экран приложения просвечивает «пустой» страницей.
                    setBackgroundColor(android.graphics.Color.WHITE)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: android.webkit.WebResourceRequest
                        ): Boolean {
                            deliver(view, request.url.toString())
                            val url = request.url
                            when (url.scheme) {
                                // intent:// - «Войти через приложение»: ведём себя
                                // как браузер, запускаем чужое приложение (VK ID
                                // всеми методами уходит в приложение ВК); страница
                                // остаётся в диалоге. Без целевого приложения -
                                // fallback-адрес из intent'а.
                                "intent" -> {
                                    return try {
                                        val intent = android.content.Intent.parseUri(
                                            url.toString(),
                                            android.content.Intent.URI_INTENT_SCHEME
                                        )
                                        intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                                        intent.component = null
                                        intent.selector = null
                                        context.startActivity(intent)
                                        true
                                    } catch (e: Exception) {
                                        val fallback = Regex("S\\.browser_fallback_url=([^;]+)")
                                            .find(url.toString())?.groupValues?.get(1)
                                        if (fallback != null) {
                                            view.loadUrl(android.net.Uri.decode(fallback))
                                            true
                                        } else true
                                    }
                                }
                                // Прямые схемы приложений ВК WebView не умеет:
                                // блокируем, чтобы страница не пустела.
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
                            url?.let { deliver(view, it) }
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: android.webkit.WebResourceRequest,
                            error: android.webkit.WebResourceError
                        ) {
                            android.util.Log.d("VkAuth", "error: ${request.url} ${error.description}")
                            // Ошибка главного фрейма оставляет пустую страницу:
                            // показываем карточку с повтором.
                            if (request.isForMainFrame && !delivered) {
                                loading = false
                                showError = true
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView,
                            request: android.webkit.WebResourceRequest,
                            error: android.webkit.WebResourceResponse
                        ) {
                            if (request.isForMainFrame && !delivered) {
                                loading = false
                                showError = true
                            }
                        }

                        override fun onPageStarted(
                            view: WebView,
                            url: String?,
                            favicon: android.graphics.Bitmap?
                        ) {
                            super.onPageStarted(view, url, favicon)
                            loading = true
                            showError = false
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            super.onPageFinished(view, url)
                            loading = false
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) {
                            progress = newProgress / 100f
                        }
                    }
                    loadUrl(VkOAuth.AUTHORIZE_URL)
                }
            },
            onRelease = { view -> view.destroy() },
            update = { view -> webView = view }
        )
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .size(20.dp),
                strokeWidth = 2.dp
            )
        }
        if (showError) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
            ) {
                Column(modifier = Modifier.padding(Spacing.md)) {
                    Text(stringResource(R.string.vk_web_error))
                    TextButton(
                        onClick = {
                            showError = false
                            loading = true
                            webView?.reload()
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(stringResource(R.string.vk_web_retry))
                    }
                }
            }
        }
        if (progress < 1f) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter)
            )
        }
    }
}
