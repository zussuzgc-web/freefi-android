package com.freeturn.app.ui.screens.vkauth

import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.lifecycleScope
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.domain.proxy.ProxyServiceLauncher
import com.freeturn.app.domain.proxy.ProxyStore
import com.freeturn.app.service.ProxyNotifier
import com.freeturn.app.service.VkOverlayLogin
import com.freeturn.app.ui.theme.FreefyTheme
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * Вход в ВК ради токена звонков. Основной путь - интерактивный оверлей
 * [VkOverlayLogin]: WebView внутри окон приложения (диалог, активность) на
 * части устройств перестаёт рисовать страницу, а отдельное окно рендерит
 * надёжно. Без разрешения «Поверх других окон» остаётся обычный экран с
 * WebView - на устройствах без проблемы рендера он работает.
 */
class VkLoginActivity : ComponentActivity() {
    private val prefs: AppPreferences by inject()
    private val launcher: ProxyServiceLauncher by inject()
    private var overlay: VkOverlayLogin? = null

    private val autostart: Boolean
        get() = intent?.getBooleanExtra(EXTRA_AUTOSTART, true) ?: true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Системный back - тот же штатный выход: флаг «нужен вход» снимаем, чтобы
        // окно не открывалось по кругу при каждом возврате в приложение.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                ProxyStore.setVkLoginNeeded(false)
                finish()
            }
        })
        if (Build.VERSION.SDK_INT >= 26 && Settings.canDrawOverlays(this)) {
            overlay = VkOverlayLogin(
                this,
                onToken = { token, userId ->
                    lifecycleScope.launch {
                        prefs.saveVkAuth(token, userId)
                        ProxyStore.setVkLoginNeeded(false)
                        ProxyNotifier.dismissVkAuth(this@VkLoginActivity)
                        if (autostart) launcher.start()
                        finish()
                    }
                },
                onDismiss = {
                    ProxyStore.setVkLoginNeeded(false)
                    finish()
                }
            ).also { it.show() }
            return
        }
        setContent {
            FreefyTheme(dynamicColor = false) {
                val scope = rememberCoroutineScope()
                VkLoginScreen(
                    onToken = { token, userId ->
                        scope.launch {
                            prefs.saveVkAuth(token, userId)
                            ProxyStore.setVkLoginNeeded(false)
                            ProxyNotifier.dismissVkAuth(this@VkLoginActivity)
                            if (autostart) launcher.start()
                            finish()
                        }
                    },
                    onDismiss = {
                        ProxyStore.setVkLoginNeeded(false)
                        finish()
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Окно прятали ради приложения ВК: вернулись - возвращаем, но только
        // если вход всё ещё нужен (токен мог прийти мимо, через браузер).
        val current = overlay ?: return
        if (current.isHidden() && ProxyStore.vkLoginNeeded.value) current.show()
    }

    companion object {
        const val EXTRA_AUTOSTART = "autostart"

        fun intent(context: android.content.Context, autostart: Boolean = true) =
            android.content.Intent(context, VkLoginActivity::class.java)
                .putExtra(EXTRA_AUTOSTART, autostart)
    }
}
