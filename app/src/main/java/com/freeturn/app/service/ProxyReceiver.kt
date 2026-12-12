package com.freeturn.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.freeturn.app.data.AppPreferences
import com.freeturn.app.domain.proxy.ProxyServiceLauncher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/** Тайл, виджет, ярлык и кнопка в шторке - через тот же launcher, что и экран. */
class ProxyReceiver : BroadcastReceiver(), KoinComponent {

    private val launcher: ProxyServiceLauncher by inject()
    private val prefs: AppPreferences by inject()

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ProxyActions.START -> launcher.start()
            ProxyActions.STOP -> launcher.stop()
            ProxyActions.DISMISS_VK_AUTH -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        prefs.clearVkAuthNotifShown()
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}
