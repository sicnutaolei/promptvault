package xyz.promptvault.app.ui.collections

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xyz.promptvault.app.data.CollectionSummary
import xyz.promptvault.app.data.PromptSummary
import xyz.promptvault.app.ui.common.EmptyState
import xyz.promptvault.app.ui.common.LoadingBlock
import xyz.promptvault.app.ui.common.NetworkImage
import xyz.promptvault.app.ui.common.PromptCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionDetailScreen(
    state: CollectionDetailUiState,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onRefresh: () -> Unit,
    onOpenPrompt: (Long) -> Unit,
    onOpenPicker: () -> Unit,
    onClosePicker: () -> Unit,
    onSearchChange: (String) -> Unit,
    onAddPrompt: (Long) -> Unit,
    onRemovePrompt: (Long) -> Unit,
    onDelete: () -> Unit,
    onDeleted: () -> Unit,
    onOpenServers: () -> Unit,
    onNoticeShown: () -> Unit,
) {
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(state.deleted) { if (state.deleted) onDeleted() }
    LaunchedEffect(state.notice) {
        val notice = state.notice ?: return@LaunchedEffect
        Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
        onNoticeShown()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.collection?.name ?: "收藏夹",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.canWrite && state.collection != null) {
                        IconButton(onClick = onEdit) {
                            Icon(Icons.Default.Edit, contentDescription = "编辑收藏夹")
                        }
                        IconButton(onClick = { confirmDelete = true }, enabled = !state.deleting) {
                            Icon(Icons.Default.Delete, contentDescription = "删除收藏夹")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        when {
            state.loading && state.collection == null -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) { LoadingBlock() }

            state.collection == null -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                if (!state.canWrite) {
                    EmptyState(
                        icon = Icons.Default.Warning,
                        title = "需要登录",
                        message = "收藏夹接口需要登录后访问。",
                        actionLabel = "去登录",
                        onAction = onOpenServers,
                    )
                } else {
                    EmptyState(
                        icon = Icons.Default.Warning,
                        title = "打不开这个收藏夹",
                        message = state.error ?: "收藏夹可能已被删除，或当前账号没有权限。",
                        actionLabel = "重试",
                        onAction = onRefresh,
                    )
                }
            }

            else -> PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "header") {
                        CollectionHeader(
                            collection = state.collection,
                            canWrite = state.canWrite,
                            removingAny = state.removingPromptId != null,
                            onOpenPicker = onOpenPicker,
                        )
                    }
                    if (state.error != null) {
                        item(key = "error") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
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
                    item(key = "list-title") {
                        Text(
                            text = "收藏的提示词（${state.prompts.size}）",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    when {
                        state.loadingPrompts && state.prompts.isEmpty() -> item(key = "prompts-loading") {
                            LoadingBlock(modifier = Modifier.heightIn(min = 120.dp))
                        }

                        state.prompts.isEmpty() -> item(key = "prompts-empty") {
                            Text(
                                text = if (state.canWrite) "还没有提示词，点上方“添加提示词”从服务器里挑选。" else "收藏夹里还没有提示词。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 20.dp),
                            )
                        }

                        else -> items(state.prompts, key = { it.id }) { prompt ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PromptCard(
                                    item = prompt,
                                    onClick = { onOpenPrompt(prompt.id) },
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { onRemovePrompt(prompt.id) },
                                    enabled = state.canWrite && state.removingPromptId == null,
                                ) {
                                    if (state.removingPromptId == prompt.id) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Default.Close, contentDescription = "移出收藏夹")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除收藏夹") },
            text = { Text("只会删除这个收藏夹及其封面图（未被其他内容引用时），收藏夹里的提示词本身不会被删除。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }

    if (state.pickerVisible) {
        AddPromptPickerDialog(
            state = state,
            onDismiss = onClosePicker,
            onSearchChange = onSearchChange,
            onAdd = onAddPrompt,
        )
    }
}

@Composable
private fun CollectionHeader(
    collection: CollectionSummary,
    canWrite: Boolean,
    removingAny: Boolean,
    onOpenPicker: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val cover = collection.coverUrl ?: collection.coverThumbUrl
        if (cover != null) {
            NetworkImage(
                model = cover,
                contentDescription = collection.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            Spacer(Modifier.padding(top = 10.dp))
        }
        Text(
            text = collection.name,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        if (!collection.description.isNullOrBlank()) {
            Text(
                text = collection.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Row(
            modifier = Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                color = if (collection.isPublic) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    text = if (collection.isPublic) "公开" else "私有",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    text = "${collection.promptCount} 条",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        if (canWrite) {
            Button(
                onClick = onOpenPicker,
                enabled = !removingAny,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) { Text("添加提示词") }
        }
    }
}

@Composable
private fun AddPromptPickerDialog(
    state: CollectionDetailUiState,
    onDismiss: () -> Unit,
    onSearchChange: (String) -> Unit,
    onAdd: (Long) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加提示词") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onSearchChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索标题、提示词、标签") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                )
                Spacer(Modifier.padding(top = 8.dp))
                state.searchError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                when {
                    state.searching && state.searchResults.isEmpty() -> Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 3.dp) }

                    state.searchResults.isEmpty() -> Text(
                        text = "没有找到提示词，换个关键词试试。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )

                    else -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.searchResults.forEach { prompt ->
                            val inCollection = prompt.id in state.promptIds
                            val adding = state.addingPromptId == prompt.id
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = prompt.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (prompt.tags.isNotEmpty()) {
                                            Text(
                                                text = prompt.tags.take(3).joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    TextButton(
                                        onClick = { onAdd(prompt.id) },
                                        enabled = !inCollection && state.addingPromptId == null,
                                    ) {
                                        if (adding) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        } else {
                                            Text(if (inCollection) "已添加" else "添加")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
