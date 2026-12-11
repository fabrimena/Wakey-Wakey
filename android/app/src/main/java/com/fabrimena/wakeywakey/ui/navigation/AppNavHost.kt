package com.fabrimena.wakeywakey.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.fabrimena.wakeywakey.ui.home.HomeScreen
import com.fabrimena.wakeywakey.ui.pair.AddPcScreen
import com.fabrimena.wakeywakey.ui.session.SessionScreen

private object Routes {
    const val HOME = "home"
    const val ADD = "add"
    const val SESSION = "session/{pcId}"

    fun session(pcId: String) = "session/$pcId"
}

@Composable
fun AppNavHost() {
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        enterTransition = { fadeIn(tween(150)) },
        exitTransition = { fadeOut(tween(120)) },
    ) {
        composable(Routes.HOME) {
            HomeScreen(
                onAddPc = { navController.navigate(Routes.ADD) { launchSingleTop = true } },
                onConnect = { pcId -> navController.navigate(Routes.session(pcId)) { launchSingleTop = true } },
            )
        }
        composable(Routes.ADD) {
            AddPcScreen(onDone = { navController.popBackStack(Routes.HOME, inclusive = false) })
        }
        composable(
            route = Routes.SESSION,
            arguments = listOf(navArgument("pcId") { type = NavType.StringType }),
        ) {
            SessionScreen(onExit = { navController.popBackStack(Routes.HOME, inclusive = false) })
        }
    }
}
