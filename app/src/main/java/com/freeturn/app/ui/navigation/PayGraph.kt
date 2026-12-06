package com.freeturn.app.ui.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import com.freeturn.app.ui.screens.pay.PayScreen
import com.freeturn.app.viewmodel.pay.PayViewModel

/** Вкладка "Оплата": тарифы -> браузерная оплата -> автообновление срока подписки. */
internal fun NavGraphBuilder.payGraph(navController: NavHostController) {
    navigation<PayGraph>(startDestination = Pay) {
        composable<Pay> {
            val payViewModel: PayViewModel = org.koin.androidx.compose.koinViewModel()
            PayScreen(
                // Back груфы корня: если стек вкладки пуст (Pay - стартовый destination),
                // возвращаем на главную. Иначе стандартный pop.
                onBack = {
                    if (!navController.popBackStack()) {
                        navController.navigateToTab(HomeGraph)
                    }
                },
                // После автоподключения купленного сервера - сразу на главную.
                onImported = { navController.navigateToTab(HomeGraph) },
                viewModel = payViewModel
            )
        }
    }
}
