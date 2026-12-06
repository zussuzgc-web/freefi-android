package com.freeturn.app.ui.navigation

import androidx.compose.ui.res.stringResource
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import com.freeturn.app.R
import com.freeturn.app.ui.screens.logs.LogsScreen
import com.freeturn.app.viewmodel.proxy.ProxyViewModel
import com.freeturn.app.viewmodel.support.SupportChatViewModel

/** Вкладка "Логи": отдельный граф нижнего меню, виден при nerdMode + включённых логах. */
internal fun NavGraphBuilder.logsGraph(
    navController: NavHostController,
    proxyViewModel: ProxyViewModel,
    supportChatViewModel: SupportChatViewModel
) {
    navigation<LogsGraph>(startDestination = Logs) {
        composable<Logs> {
            val caption = stringResource(R.string.logs_support_caption)
            LogsScreen(
                proxyViewModel = proxyViewModel,
                onSendLogsToSupport = { file ->
                    supportChatViewModel.sendAttachment(
                        file = file,
                        name = "freefy-log.txt",
                        mime = "text/plain",
                        caption = caption
                    )
                    navController.navigate(SupportChat)
                }
            )
        }
    }
}
