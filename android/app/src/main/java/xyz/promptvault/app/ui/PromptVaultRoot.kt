package xyz.promptvault.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import xyz.promptvault.app.di.AppContainer
import xyz.promptvault.app.diag.CrashReporter
import xyz.promptvault.app.ui.detail.DetailScreen
import xyz.promptvault.app.ui.detail.DetailViewModel
import xyz.promptvault.app.ui.editor.EditorScreen
import xyz.promptvault.app.ui.editor.EditorViewModel
import xyz.promptvault.app.ui.home.HomeScreen
import xyz.promptvault.app.ui.home.HomeViewModel
import xyz.promptvault.app.ui.servers.ServersScreen
import xyz.promptvault.app.ui.servers.ServersViewModel
import xyz.promptvault.app.ui.settings.SettingsScreen
import xyz.promptvault.app.ui.settings.SettingsViewModel

private object Routes {
    const val HOME = "home"
    const val DETAIL = "detail/{id}"
    const val SERVERS = "servers"
    const val SETTINGS = "settings"
    const val EDITOR_NEW = "editor"
    const val EDITOR_EDIT = "editor/{id}"

    /** 上一页在编辑器保存/删除后置位，返回时据此重新向服务器取数。 */
    const val REFRESH_KEY = "refresh"

    fun detail(id: Long) = "detail/$id"
    fun editor(id: Long) = "editor/$id"
}

/**
 * 单 Activity + Compose 导航。
 * 首页永远存在，未连接服务器时首页显示空态引导，而不是替换掉整个导航栈。
 */
@Composable
fun PromptVaultRoot(container: AppContainer) {
    val navController = rememberNavController()
    val context = LocalContext.current

    LaunchedEffect(Unit) { CrashReporter.mark(context, "route:${Routes.HOME}") }

    NavHost(navController = navController, startDestination = Routes.HOME) {
        composable(Routes.HOME) { entry ->
            LaunchedEffect(Unit) { CrashReporter.mark(context, "compose:home ready") }
            val vm: HomeViewModel = viewModel(
                factory = containerViewModelFactory(container) { HomeViewModel(it.promptRepository) },
            )
            val state by vm.state.collectAsStateWithLifecycle()
            val refresh by entry.savedStateHandle
                .getStateFlow(Routes.REFRESH_KEY, false)
                .collectAsStateWithLifecycle()
            LaunchedEffect(refresh) {
                if (refresh) {
                    entry.savedStateHandle[Routes.REFRESH_KEY] = false
                    vm.refresh()
                }
            }
            HomeScreen(
                state = state,
                onQueryChange = vm::onQueryChange,
                onTagSelect = vm::onTagSelect,
                onRefresh = vm::refresh,
                onLoadMore = vm::loadMore,
                onOpenPrompt = { id -> navController.navigate(Routes.detail(id)) },
                onCreate = { navController.navigate(Routes.EDITOR_NEW) },
                onOpenServers = { navController.navigate(Routes.SERVERS) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
            )
        }

        composable(
            route = Routes.DETAIL,
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { entry ->
            val promptId = entry.arguments?.getLong("id") ?: 0L
            val vm: DetailViewModel = viewModel(
                key = "detail-$promptId",
                factory = containerViewModelFactory(container) { DetailViewModel(it.promptRepository, promptId) },
            )
            val state by vm.state.collectAsStateWithLifecycle()
            val refresh by entry.savedStateHandle
                .getStateFlow(Routes.REFRESH_KEY, false)
                .collectAsStateWithLifecycle()
            LaunchedEffect(refresh) {
                if (refresh) {
                    entry.savedStateHandle[Routes.REFRESH_KEY] = false
                    vm.load()
                }
            }
            DetailScreen(
                state = state,
                onBack = { navController.popBackStack() },
                onRetry = vm::load,
                onEdit = { navController.navigate(Routes.editor(promptId)) },
            )
        }

        composable(Routes.EDITOR_NEW) {
            val vm: EditorViewModel = viewModel(
                factory = containerViewModelFactory(container) { EditorViewModel(it.promptRepository, null) },
            )
            val state by vm.state.collectAsStateWithLifecycle()
            EditorScreen(
                state = state,
                isEdit = false,
                onBack = { navController.popBackStack() },
                onDraftChange = vm::update,
                onSave = vm::save,
                onDelete = vm::delete,
                onSaved = {
                    navController.previousBackStackEntry?.savedStateHandle?.set(Routes.REFRESH_KEY, true)
                    navController.popBackStack()
                },
                onDeleted = { navController.popBackStack() },
            )
        }

        composable(
            route = Routes.EDITOR_EDIT,
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { entry ->
            val promptId = entry.arguments?.getLong("id") ?: 0L
            val vm: EditorViewModel = viewModel(
                key = "editor-$promptId",
                factory = containerViewModelFactory(container) { EditorViewModel(it.promptRepository, promptId) },
            )
            val state by vm.state.collectAsStateWithLifecycle()
            EditorScreen(
                state = state,
                isEdit = true,
                onBack = { navController.popBackStack() },
                onDraftChange = vm::update,
                onSave = vm::save,
                onDelete = vm::delete,
                onSaved = {
                    navController.previousBackStackEntry?.savedStateHandle?.set(Routes.REFRESH_KEY, true)
                    navController.popBackStack()
                },
                onDeleted = {
                    runCatching {
                        navController.getBackStackEntry(Routes.HOME).savedStateHandle[Routes.REFRESH_KEY] = true
                    }
                    navController.popBackStack(Routes.HOME, false)
                },
            )
        }

        composable(Routes.SERVERS) {
            val vm: ServersViewModel = viewModel(
                factory = containerViewModelFactory(container) { ServersViewModel(it.promptRepository) },
            )
            val state by vm.state.collectAsStateWithLifecycle()
            ServersScreen(
                state = state,
                onBack = { navController.popBackStack() },
                onAdd = vm::addServer,
                onActivate = vm::activate,
                onRemove = vm::remove,
                onLogin = vm::login,
                onLogout = vm::logout,
                onNoticeShown = vm::consumeNotice,
            )
        }

        composable(Routes.SETTINGS) {
            val vm: SettingsViewModel = viewModel(
                factory = containerViewModelFactory(container) {
                    SettingsViewModel(it.settingsRepository, it.promptRepository)
                },
            )
            val state by vm.state.collectAsStateWithLifecycle()
            SettingsScreen(
                state = state,
                onBack = { navController.popBackStack() },
                onThemeMode = vm::setThemeMode,
                onDynamicColor = vm::setDynamicColor,
                onOpenServers = { navController.navigate(Routes.SERVERS) },
            )
        }
    }
}
