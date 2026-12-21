package xyz.promptvault.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xyz.promptvault.app.data.PromptSummary
import xyz.promptvault.app.data.TagCount
import xyz.promptvault.app.ui.common.EmptyState
import xyz.promptvault.app.ui.common.LoadingBlock
import xyz.promptvault.app.ui.common.NetworkImage
import xyz.promptvault.app.ui.common.PromptCard
import xyz.promptvault.app.ui.common.TagChip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    onQueryChange: (String) -> Unit,
    onTagSelect: (String?) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenPrompt: (Long) -> Unit,
    onCreate: () -> Unit,
    onOpenServers: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCollections: () -> Unit,
    onClearRecent: () -> Unit,
) {
    val listState = rememberLazyListState()

    // 滑到接近底部就取下一页，游标分页不会重复。
    val shouldLoadMore by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = listState.layoutInfo.totalItemsCount
            total > 0 && last >= total - 4
        }
    }
    LaunchedEffect(shouldLoadMore, state.nextCursor, state.loadingMore) {
        if (shouldLoadMore && state.nextCursor != null && !state.loadingMore && !state.loading) onLoadMore()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(text = "PromptVault", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = state.serverName ?: "未连接服务器",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (state.hasServer) {
                        IconButton(onClick = onOpenCollections) {
                            Icon(Icons.Default.Star, contentDescription = "收藏夹")
                        }
                    }
                    IconButton(onClick = onOpenServers) {
                        Icon(Icons.Default.List, contentDescription = "服务器")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        floatingActionButton = {
            if (state.hasServer && state.canWrite) {
                FloatingActionButton(onClick = onCreate) {
                    Icon(Icons.Default.Add, contentDescription = "新建提示词")
                }
            }
        },
    ) { padding ->
        if (!state.hasServer) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = Icons.Default.List,
                    title = "还没连接服务器",
                    message = "添加一台 PromptVault 兼容服务器，之后可随时切换；草稿与最近浏览按服务器分开保存。",
                    actionLabel = "添加服务器",
                    onAction = onOpenServers,
                )
            }
            return@Scaffold
        }

        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("搜索标题、提示词、标签") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "清空")
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onRefresh() }),
            )

            if (!state.canWrite) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "当前服务器未登录，只能浏览公开内容。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenServers) { Text("去登录") }
                    }
                }
            }

            if (state.tags.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.tags, key = { it.name }) { tag: TagCount ->
                        TagChip(
                            text = "${tag.name} ${tag.count}",
                            selected = state.selectedTag == tag.name,
                            onClick = { onTagSelect(tag.name) },
                        )
                    }
                }
            }

            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize().weight(1f),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.error != null) {
                        item(key = "error") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                                Text(
                                    text = state.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                )
                                TextButton(onClick = onRefresh) { Text("重试") }
                            }
                        }
                    }

                    val showRecent = state.recent.isNotEmpty() &&
                        state.query.isBlank() && state.selectedTag == null
                    if (showRecent) {
                        item(key = "recent") {
                            RecentSection(
                                items = state.recent,
                                onOpen = onOpenPrompt,
                                onClear = onClearRecent,
                            )
                        }
                    }

                    when {
                        state.loading && state.items.isEmpty() -> item(key = "loading") {
                            LoadingBlock(modifier = Modifier.heightIn(min = 180.dp))
                        }

                        state.items.isEmpty() && state.error == null && !state.loading -> item(key = "empty") {
                            Box(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                EmptyState(
                                    icon = Icons.Default.Search,
                                    title = "没有匹配的结果",
                                    message = "换个关键词或清掉标签筛选试试；也可以下拉刷新。",
                                )
                            }
                        }

                        else -> {
                            val startIndex = if (showRecent) 1 else 0
                            items(state.items, key = { "prompt-${it.id}" }) { item ->
                                PromptCard(item = item, onClick = { onOpenPrompt(item.id) })
                            }
                            if (state.loadingMore) {
                                item(key = "more") { LoadingBlock(modifier = Modifier.heightIn(min = 56.dp)) }
                            }
                            if (state.nextCursor == null && state.items.isNotEmpty() && startIndex >= 0) {
                                item(key = "end") {
                                    Spacer(Modifier.padding(6.dp))
                                    Text(
                                        text = "已经到底了",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 最近浏览：只保存在本机、按服务器隔离；点击进入详情，可一键清空。 */
@Composable
private fun RecentSection(
    items: List<PromptSummary>,
    onOpen: (Long) -> Unit,
    onClear: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "最近浏览",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClear) { Text("清空") }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items, key = { "recent-${it.id}" }) { item ->
                RecentCard(item = item, onClick = { onOpen(item.id) })
            }
        }
        Spacer(Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun RecentCard(item: PromptSummary, onClick: () -> Unit) {
    ElevatedCard(
        modifier = Modifier.width(220.dp),
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (item.thumbUrl != null) {
                    NetworkImage(
                        model = item.thumbUrl,
                        contentDescription = item.title,
                        modifier = Modifier.size(48.dp),
                    )
                } else {
                    Text(
                        text = "PV",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
