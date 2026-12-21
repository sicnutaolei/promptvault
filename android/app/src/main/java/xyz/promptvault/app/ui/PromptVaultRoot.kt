package xyz.promptvault.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import xyz.promptvault.app.di.AppContainer
import xyz.promptvault.app.diag.CrashReporter
import xyz.promptvault.app.data.AuthEvent
import xyz.promptvault.app.data.IncomingIntent
import xyz.promptvault.app.data.PromptLinkTarget
import xyz.promptvault.app.data.ServerUrls
import xyz.promptvault.app.ui.collections.CollectionDetailScreen
import xyz.promptvault.app.ui.collections.CollectionDetailViewModel
import xyz.promptvault.app.ui.collections.CollectionEditScreen
import xyz.promptvault.app.ui.collections.CollectionEditViewModel
import xyz.promptvault.app.ui.collections.CollectionsScreen
import xyz.promptvault.app.ui.collections.CollectionsViewModel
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
    const val COLLECTIONS = "collections"
    const val COLLECTION_DETAIL = "collections/{id}"
    const val COLLECTION_EDIT = "collections/edit?id={id}"

    /** 上一页在编辑器保存/删除后置位，返回时据此重新向服务器取数。 */
    const val REFRESH_KEY = "refresh"

    fun detail(id: Long) = "detail/$id"
    fun editor(id: Long) = "editor/$id"
    fun collectionDetail(id: Long) = "collections/$id"
    fun collectionEdit(id: Long?) = "collections/edit?id=${id ?: 0L}"
}

private fun NavBackStackEntry.markRefresh() {
    savedStateHandle[Routes.REFRESH_KEY] = true
}

/**
 * 单 Activity + Compose 导航。
 * 首页永远存在，未连接服务器时首页显示空态引导，而不是替换掉整个导航栈。
 * 全局承接：401 认证失效提示、系统分享→快速创建、App Link 仅匹配已保存服务器。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptVaultRoot(container: AppContainer) {
    val navController = rememberNavController()
    val context = LocalContext.current

    LaunchedEffect(Unit) { CrashReporter.mark(context, "route:${Routes.HOME}") }

    // 401 服务器级失效：只提示、不自动跳转，不丢草稿。
    var authDialog by remember { mutableStateOf<AuthEvent?>(null) }
    LaunchedEffect(Unit) {
        container.promptRepository.authEvents.collect { event -> authDialog = event }
    }

    // 深链未能匹配任何已保存服务器时，仅展示引导，不自动请求或添加。
    var unmatchedLink by remember { mutableStateOf<PromptLinkTarget?>(null) }

    // 系统分享 → 快速创建编辑器；App Links → 匹配已保存服务器后进入详情。
    LaunchedEffect(Unit) {
        container.intentRouter.pending.collect { incoming ->
            when (incoming) {
                null -> Unit
                is IncomingIntent.Share -> {
                    val snapshot = container.promptRepository.currentSnapshot()
                    val activeExists = snapshot.servers.any { it.id == snapshot.activeId }
                    if (activeExists) {
                        navController.navigate(Routes.EDITOR_NEW)
                    } else {
                        // 没有服务器时先把分享内容留在待处理区，引导添加服务器后再创建。
                        navController.navigate(Routes.SERVERS)
                    }
                }

                is IncomingIntent.PromptLink -> {
                    val target = incoming.target
                    val snapshot = container.promptRepository.currentSnapshot()
                    val matched = snapshot.servers.firstOrNull { ServerUrls.sameOrigin(it.baseUrl, target.origin) }
                    container.intentRouter.consume()
                    if (matched == null) {
                        unmatchedLink = target
                    } else {
                        if (snapshot.activeId != matched.id) {
                            runCatching { container.promptRepository.setActive(matched.id) }
                        }
                        navController.navigate(Routes.detail(target.promptId))
                    }
                }
            }
        }
    }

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
                onOpenCollections = { navController.navigate(Routes.COLLECTIONS) },
                onClearRecent = vm::clearRecent,
            )
        }

        composable(
            route = Routes.DETAIL,
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { entry ->
            val promptId = entry.arguments?.getLong("id") ?: 0L
            val active by container.promptRepository.activeServer.collectAsStateWithLifecycle(initialValue = null)
            val serverId = active?.id
            if (serverId != null) {
                val vm: DetailViewModel = viewModel(
                    key = "detail-$serverId-$promptId",
                    factory = containerViewModelFactory(container) {
                        DetailViewModel(it.promptRepository, serverId, promptId)
                    },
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
                    onOpenServers = { navController.navigate(Routes.SERVERS) },
                    onOpenCollectionPicker = vm::openCollectionPicker,
                    onCloseCollectionPicker = vm::closeCollectionPicker,
                    onRetryCollections = vm::retryCollections,
                    onAddToCollection = vm::addToCollection,
                    onNoticeShown = vm::consumeNotice,
                )
            } else {
                MissingServerPlaceholder(onBack = { navController.popBackStack() })
            }
        }

        composable(Routes.EDITOR_NEW) {
            val active by container.promptRepository.activeServer.collectAsStateWithLifecycle(initialValue = null)
            val serverId = active?.id
            if (serverId == null) {
                MissingServerPlaceholder(onBack = { navController.popBackStack() })
            } else {
                val vm: EditorViewModel = viewModel(
                    factory = containerViewModelFactory(container) {
                        EditorViewModel(
                            repo = it.promptRepository,
                            imageStore = it.imageStore,
                            serverId = serverId,
                            promptId = null,
                            initialShare = it.intentRouter.takePendingShare(),
                            persistScope = it.applicationScope,
                        )
                    },
                )
                val state by vm.state.collectAsStateWithLifecycle()
                EditorScreen(
                    state = state,
                    isEdit = false,
                    onBack = {
                        vm.persistDraftNow()
                        navController.popBackStack()
                    },
                    onRetryLoad = vm::retryLoad,
                    onDraftChange = vm::update,
                    onSave = vm::save,
                    onDelete = vm::delete,
                    onSaved = {
                        navController.previousBackStackEntry?.markRefresh()
                        navController.markHomeRefresh()
                        navController.popBackStack()
                    },
                    onDeleted = {
                        navController.markHomeRefresh()
                        navController.popBackStack(Routes.HOME, false)
                    },
                    onPickImages = vm::addImages,
                    onRetryUpload = vm::retryUpload,
                    onCancelUpload = vm::cancelUpload,
                    onRemovePending = vm::removePending,
                    onCyclePendingRole = vm::cyclePendingRole,
                    onRemoveImage = vm::removeImage,
                    onCycleImageRole = vm::cycleImageRole,
                    onOpenServers = { navController.navigate(Routes.SERVERS) },
                    onNoticeShown = vm::consumeNotice,
                )
            }
        }

        composable(
            route = Routes.EDITOR_EDIT,
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { entry ->
            val promptId = entry.arguments?.getLong("id") ?: 0L
            val active by container.promptRepository.activeServer.collectAsStateWithLifecycle(initialValue = null)
            val serverId = active?.id
            if (serverId == null) {
                MissingServerPlaceholder(onBack = { navController.popBackStack() })
            } else {
                val vm: EditorViewModel = viewModel(
                    key = "editor-$serverId-$promptId",
                    factory = containerViewModelFactory(container) {
                        EditorViewModel(
                            repo = it.promptRepository,
                            imageStore = it.imageStore,
                            serverId = serverId,
                            promptId = promptId,
                            initialShare = null,
                            persistScope = it.applicationScope,
                        )
                    },
                )
                val state by vm.state.collectAsStateWithLifecycle()
                EditorScreen(
                    state = state,
                    isEdit = true,
                    onBack = {
                        vm.persistDraftNow()
                        navController.popBackStack()
                    },
                    onRetryLoad = vm::retryLoad,
                    onDraftChange = vm::update,
                    onSave = vm::save,
                    onDelete = vm::delete,
                    onSaved = {
                        navController.previousBackStackEntry?.markRefresh()
                        navController.markHomeRefresh()
                        navController.popBackStack()
                    },
                    onDeleted = {
                        navController.markHomeRefresh()
                        navController.popBackStack(Routes.HOME, false)
                    },
                    onPickImages = vm::addImages,
                    onRetryUpload = vm::retryUpload,
                    onCancelUpload = vm::cancelUpload,
                    onRemovePending = vm::removePending,
                    onCyclePendingRole = vm::cyclePendingRole,
                    onRemoveImage = vm::removeImage,
                    onCycleImageRole = vm::cycleImageRole,
                    onOpenServers = { navController.navigate(Routes.SERVERS) },
                    onNoticeShown = vm::consumeNotice,
                )
            }
        }

        composable(Routes.COLLECTIONS) { entry ->
            val active by container.promptRepository.activeServer.collectAsStateWithLifecycle(initialValue = null)
            val serverId = active?.id
            if (serverId == null) {
                MissingServerPlaceholder(onBack = { navController.popBackStack() })
            } else {
                val vm: CollectionsViewModel = viewModel(
                    key = "collections-$serverId",
                    factory = containerViewModelFactory(container) {
                        CollectionsViewModel(it.promptRepository, serverId)
                    },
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
                CollectionsScreen(
                    state = state,
                    serverName = active?.name,
                    onBack = { navController.popBackStack() },
                    onRefresh = vm::refresh,
                    onOpenCollection = { id -> navController.navigate(Routes.collectionDetail(id)) },
                    onCreate = { navController.navigate(Routes.collectionEdit(null)) },
                    onOpenServers = { navController.navigate(Routes.SERVERS) },
                )
            }
        }

        composable(
            route = Routes.COLLECTION_DETAIL,
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { entry ->
            val collectionId = entry.arguments?.getLong("id") ?: 0L
            val active by container.promptRepository.activeServer.collectAsStateWithLifecycle(initialValue = null)
            val serverId = active?.id
            if (serverId == null) {
                MissingServerPlaceholder(onBack = { navController.popBackStack() })
            } else {
                val vm: CollectionDetailViewModel = viewModel(
                    key = "collection-$serverId-$collectionId",
                    factory = containerViewModelFactory(container) {
                        CollectionDetailViewModel(it.promptRepository, serverId, collectionId)
                    },
                )
                val state by vm.state.collectAsStateWithLifecycle()
                val refresh by entry.savedStateHandle
                    .getStateFlow(Routes.REFRESH_KEY, false)
                    .collectAsStateWithLifecycle()
                LaunchedEffect(refresh) {
                    if (refresh) {
                        entry.savedStateHandle[Routes.REFRESH_KEY] = false
                        vm.load(fromRefresh = true)
                    }
                }
                CollectionDetailScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onEdit = { navController.navigate(Routes.collectionEdit(collectionId)) },
                    onRefresh = { vm.load(fromRefresh = true) },
                    onOpenPrompt = { promptId -> navController.navigate(Routes.detail(promptId)) },
                    onOpenPicker = vm::openPicker,
                    onClosePicker = vm::closePicker,
                    onSearchChange = vm::onSearchChange,
                    onAddPrompt = vm::addPrompt,
                    onRemovePrompt = vm::removePrompt,
                    onDelete = vm::deleteCollection,
                    onDeleted = {
                        navController.markRefreshOrNull(Routes.COLLECTIONS)
                        navController.popBackStack(Routes.COLLECTIONS, false)
                    },
                    onOpenServers = { navController.navigate(Routes.SERVERS) },
                    onNoticeShown = vm::consumeNotice,
                )
            }
        }

        composable(
            route = Routes.COLLECTION_EDIT,
            arguments = listOf(
                navArgument("id") {
                    type = NavType.LongType
                    defaultValue = 0L
                },
            ),
        ) { entry ->
            val rawId = entry.arguments?.getLong("id") ?: 0L
            val collectionId = rawId.takeIf { it > 0 }
            val active by container.promptRepository.activeServer.collectAsStateWithLifecycle(initialValue = null)
            val serverId = active?.id
            if (serverId == null) {
                MissingServerPlaceholder(onBack = { navController.popBackStack() })
            } else {
                val vm: CollectionEditViewModel = viewModel(
                    key = "collection-edit-$serverId-${collectionId ?: 0L}",
                    factory = containerViewModelFactory(container) {
                        CollectionEditViewModel(it.promptRepository, it.imageStore, serverId, collectionId)
                    },
                )
                val state by vm.state.collectAsStateWithLifecycle()
                CollectionEditScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onRetryLoad = vm::retryLoad,
                    onNameChange = vm::setName,
                    onDescriptionChange = vm::setDescription,
                    onPublicChange = vm::setPublic,
                    onPickCover = vm::uploadCover,
                    onRemoveCover = vm::removeCover,
                    onSave = vm::save,
                    onSaved = {
                        navController.previousBackStackEntry?.markRefresh()
                        navController.markRefreshOrNull(Routes.COLLECTIONS)
                        navController.popBackStack()
                    },
                    onNoticeShown = vm::consumeNotice,
                    onDiscard = vm::discard,
                )
            }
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
                onTest = vm::testConnection,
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
                    SettingsViewModel(it.settingsRepository, it.promptRepository) { it.clearImageCache() }
                },
            )
            val state by vm.state.collectAsStateWithLifecycle()
            SettingsScreen(
                state = state,
                onBack = { navController.popBackStack() },
                onThemeMode = vm::setThemeMode,
                onDynamicColor = vm::setDynamicColor,
                onOpenServers = { navController.navigate(Routes.SERVERS) },
                onClearCache = vm::clearCache,
            )
        }
    }

    authDialog?.let { event ->
        AlertDialog(
            onDismissRequest = { authDialog = null },
            title = { Text("登录已失效") },
            text = {
                Text(
                    "「${event.serverName}」的登录状态已失效，请重新登录后继续操作。草稿、最近浏览和待上传图片不会丢失。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    authDialog = null
                    if (navController.currentDestination?.route != Routes.SERVERS) {
                        navController.navigate(Routes.SERVERS)
                    }
                }) { Text("重新登录") }
            },
            dismissButton = {
                TextButton(onClick = { authDialog = null }) { Text("稍后") }
            },
        )
    }

    unmatchedLink?.let { target ->
        AlertDialog(
            onDismissRequest = { unmatchedLink = null },
            title = { Text("未添加的服务器链接") },
            text = {
                Text(
                    "这个链接属于尚未在本机添加的服务器：\n${target.origin}\n\n" +
                        "为避免向不可信地址发送请求，应用不会自动打开或添加它。请先在“服务器”页面确认地址并添加，再打开该链接。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    unmatchedLink = null
                    navController.navigate(Routes.SERVERS)
                }) { Text("去添加服务器") }
            },
            dismissButton = {
                TextButton(onClick = { unmatchedLink = null }) { Text("取消") }
            },
        )
    }
}

private fun NavHostController.markHomeRefresh() {
    runCatching {
        getBackStackEntry(Routes.HOME).savedStateHandle[Routes.REFRESH_KEY] = true
    }
}

private fun NavHostController.markRefreshOrNull(route: String) {
    runCatching {
        getBackStackEntry(route).savedStateHandle[Routes.REFRESH_KEY] = true
    }
}

@Composable
private fun MissingServerPlaceholder(onBack: () -> Unit) {
    Scaffold { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.Center,
        ) {
            TextButton(onClick = onBack) { Text("没有可用服务器，返回") }
        }
    }
}
