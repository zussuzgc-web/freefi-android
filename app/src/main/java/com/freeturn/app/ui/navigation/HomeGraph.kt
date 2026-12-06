package com.freeturn.app.ui.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import com.freeturn.app.ui.screens.home.HomeScreen
import com.freeturn.app.ui.screens.stats.StatsScreen
import com.freeturn.app.viewmodel.proxy.ProxyViewModel
import com.freeturn.app.viewmodel.settings.SettingsViewModel
import com.freeturn.app.viewmodel.stats.StatsViewModel

/** Вкладка "Главная". Логи - отдельная вкладка нижнего меню (см. [logsGraph]). */
internal fun NavGraphBuilder.homeGraph(
    navController: NavHostController,
    settingsViewModel: SettingsViewModel,
    proxyViewModel: ProxyViewModel
) {
    navigation<HomeGraph>(startDestination = Home) {
        composable<Home> { entry ->
            HomeScreen(
                settingsViewModel = settingsViewModel,
                proxyViewModel = proxyViewModel,
                // Хаб живёт в графе настроек. Прямой navigate отсюда пушил бы settings-экраны
                // в стек вкладки "Главная" - save/restore вкладок портится. Поэтому сперва
                // честно переключаем вкладку, затем пушим хаб в её стек.
                onOpenServerSettings = { id ->
                    if (entry.isResumed()) {
                        navController.navigateToTab(SettingsGraph)
                        // singleTop: восстановленный стек настроек мог уже держать этот хаб
                        // сверху - без него destination задваивается.
                        navController.navigate(ServerDetail(id)) { launchSingleTop = true }
                    }
                },
                // CTA пустого состояния - вкладка добавления сервера (tab-переход, не push:
                // иначе бар перестаёт возвращать на главную).
                onAddServer = { if (entry.isResumed()) navController.navigateToTab(AddGraph) },
                // Кнопка «Вставить ссылку» при умершей ссылке на звонок ВК: окно
                // настройки подключения активного сервера, там поле ссылки.
                onFixLink = {
                    if (entry.isResumed()) {
                        navController.navigateToTab(SettingsGraph)
                        val id = settingsViewModel.serversSnapshot.value.activeId
                        if (id != null) {
                            navController.navigate(ClientSetup(id)) { launchSingleTop = true }
                        }
                    }
                },
                // Плашка срока подписки - вкладка "Оплата" (tab-переход, screen сам корень).
                onOpenPay = { if (entry.isResumed()) navController.navigateToTab(PayGraph) },
                // Кнопка «Статистика» - экран поверх вкладки (push).
                onOpenStats = { if (entry.isResumed()) navController.navigate(Statistics) }
            )
        }

        composable<Statistics> {
            val statsViewModel: StatsViewModel = org.koin.androidx.compose.koinViewModel()
            StatsScreen(
                onBack = { navController.popBackStack() },
                viewModel = statsViewModel
            )
        }
    }
}
