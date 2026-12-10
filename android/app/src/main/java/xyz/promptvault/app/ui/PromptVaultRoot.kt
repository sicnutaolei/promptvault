package xyz.promptvault.app.ui

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable
import xyz.promptvault.app.di.AppContainer
import xyz.promptvault.app.ui.detail.DetailScreen
import xyz.promptvault.app.ui.edit.EditScreen
import xyz.promptvault.app.ui.home.HomeScreen
import xyz.promptvault.app.ui.settings.SettingsScreen

@Serializable
object HomeRoute

@Serializable
data class DetailRoute(val id: Long)

@Serializable
data class EditRoute(val id: Long = 0L)

@Serializable
object SettingsRoute

@Composable
fun PromptVaultRoot(container: AppContainer) {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = HomeRoute) {
        composable<HomeRoute> {
            HomeScreen(
                onCreate = { navController.navigate(EditRoute()) },
                onOpenPrompt = { id -> navController.navigate(DetailRoute(id)) },
                onOpenSettings = { navController.navigate(SettingsRoute) },
            )
        }
        composable<DetailRoute> { entry ->
            val route = entry.toRoute<DetailRoute>()
            DetailScreen(
                promptId = route.id,
                onBack = { navController.popBackStack() },
                onEdit = { navController.navigate(EditRoute(route.id)) },
            )
        }
        composable<EditRoute> { entry ->
            val route = entry.toRoute<EditRoute>()
            EditScreen(
                promptId = route.id,
                onDone = { navController.popBackStack() },
            )
        }
        composable<SettingsRoute> {
            SettingsScreen(onBack = { navController.popBackStack() })
        }
    }
}
