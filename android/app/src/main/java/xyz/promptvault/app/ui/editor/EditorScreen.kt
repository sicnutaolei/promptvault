package xyz.promptvault.app.ui.editor

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xyz.promptvault.app.data.EditableImage
import xyz.promptvault.app.data.ImageRoles
import xyz.promptvault.app.data.MAX_PROMPT_IMAGES
import xyz.promptvault.app.data.PendingUpload
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.ui.common.EmptyState
import xyz.promptvault.app.ui.common.LoadingBlock
import xyz.promptvault.app.ui.common.NetworkImage
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    state: EditorUiState,
    isEdit: Boolean,
    onBack: () -> Unit,
    onRetryLoad: () -> Unit,
    onDraftChange: ((PromptDraft) -> PromptDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onSaved: (Long?) -> Unit,
    onDeleted: () -> Unit,
    onPickImages: (List<Uri>) -> Unit,
    onRetryUpload: (String) -> Unit,
    onCancelUpload: (String) -> Unit,
    onRemovePending: (String) -> Unit,
    onCyclePendingRole: (String) -> Unit,
    onRemoveImage: (String) -> Unit,
    onCycleImageRole: (String) -> Unit,
    onOpenServers: () -> Unit,
    onNoticeShown: () -> Unit,
) {
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_PROMPT_IMAGES),
    ) { uris ->
        if (uris.isNotEmpty()) onPickImages(uris)
    }

    LaunchedEffect(state.saved) { if (state.saved) onSaved(state.savedId) }
    LaunchedEffect(state.deleted) { if (state.deleted) onDeleted() }
    LaunchedEffect(state.notice) {
        val notice = state.notice ?: return@LaunchedEffect
        Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
        onNoticeShown()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isEdit) "编辑提示词" else "新建提示词") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (isEdit) {
                        IconButton(
                            onClick = { confirmDelete = true },
                            enabled = !state.submitting && !state.deleting && state.editableReady,
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "删除")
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
            state.loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) { LoadingBlock() }
                return@Scaffold
            }

            !state.editableReady -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = Icons.Default.Warning,
                        title = "无法加载这条提示词",
                        message = state.loadError ?: "请检查网络后重试。",
                        actionLabel = "重试",
                        onAction = onRetryLoad,
                    )
                }
                return@Scaffold
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!state.canWrite) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "当前服务器未登录，草稿会保留在本机，登录后才能保存和上传图片。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenServers) { Text("去登录") }
                    }
                }
            }
            state.error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // ---------- 图片 ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "图片 ${state.totalImages}/$MAX_PROMPT_IMAGES",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        imagePicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    enabled = !state.submitting && !state.deleting && state.totalImages < MAX_PROMPT_IMAGES,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加图片")
                }
            }
            Text(
                text = "支持相册多选，上传前压缩为最长边 2048 的 WebP；点击图片上的角色标签可切换 示例图/参考图/生成结果。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.totalImages > 0) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(state.images, key = { "img-${it.clientId}" }) { image ->
                        EditableImageTile(
                            image = image,
                            removing = image.clientId in state.removingImageIds,
                            enabled = !state.submitting && !state.deleting,
                            onRemove = { onRemoveImage(image.clientId) },
                            onCycleRole = { onCycleImageRole(image.clientId) },
                        )
                    }
                    items(state.pending, key = { "pending-${it.clientId}" }) { item ->
                        PendingUploadTile(
                            item = item,
                            enabled = !state.submitting && !state.deleting,
                            onCancel = { onCancelUpload(item.clientId) },
                            onRetry = { onRetryUpload(item.clientId) },
                            onRemove = { onRemovePending(item.clientId) },
                            onCycleRole = { onCyclePendingRole(item.clientId) },
                        )
                    }
                }
                state.pending.filter { it.status == PendingUpload.STATUS_FAILED && !it.error.isNullOrBlank() }
                    .forEach { failed ->
                        Text(
                            text = "图片上传失败：${failed.error}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
            }

            // ---------- 文本字段 ----------
            DraftField(
                label = "标题",
                value = state.draft.title,
                onValueChange = { value -> onDraftChange { it.copy(title = value) } },
                error = state.fieldErrors["title"],
                singleLine = true,
                enabled = !state.submitting && !state.deleting,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "可见性",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(end = 12.dp),
                )
                RadioButton(
                    selected = state.draft.visibility != "private",
                    onClick = { onDraftChange { it.copy(visibility = "public") } },
                    enabled = !state.submitting && !state.deleting,
                )
                Text("公开")
                Spacer(Modifier.padding(horizontal = 6.dp))
                RadioButton(
                    selected = state.draft.visibility == "private",
                    onClick = { onDraftChange { it.copy(visibility = "private") } },
                    enabled = !state.submitting && !state.deleting,
                )
                Text("私有")
            }

            DraftField(
                label = "标签（逗号分隔）",
                value = state.draft.tagsText,
                onValueChange = { value -> onDraftChange { it.copy(tagsText = value) } },
                error = state.fieldErrors["tags"],
                singleLine = true,
                enabled = !state.submitting && !state.deleting,
            )
            DraftField(
                label = "正向提示词",
                value = state.draft.positive,
                onValueChange = { value -> onDraftChange { it.copy(positive = value) } },
                error = state.fieldErrors["positive_prompt"],
                minLines = 5,
                enabled = !state.submitting && !state.deleting,
            )
            DraftField(
                label = "负向提示词",
                value = state.draft.negative,
                onValueChange = { value -> onDraftChange { it.copy(negative = value) } },
                error = state.fieldErrors["negative_prompt"],
                minLines = 3,
                enabled = !state.submitting && !state.deleting,
            )
            DraftField(
                label = "来源链接",
                value = state.draft.sourceUrl,
                onValueChange = { value -> onDraftChange { it.copy(sourceUrl = value) } },
                error = state.fieldErrors["source_url"],
                singleLine = true,
                enabled = !state.submitting && !state.deleting,
            )
            DraftField(
                label = "备注",
                value = state.draft.notes,
                onValueChange = { value -> onDraftChange { it.copy(notes = value) } },
                error = state.fieldErrors["notes"],
                minLines = 3,
                enabled = !state.submitting && !state.deleting,
            )

            Text(
                text = if (isEdit) {
                    "仅提交本页可编辑的文字与图片；模型、采样器、步数等由服务端保持原值。"
                } else {
                    "保存成功后才会出现在服务器；草稿自动保存在本机，可按服务器分别恢复。"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = onSave,
                enabled = state.canWrite && !state.submitting && !state.deleting,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.submitting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("保存中…")
                } else {
                    Text("保存")
                }
            }
            Spacer(Modifier.padding(top = 16.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除提示词") },
            text = { Text("删除后无法恢复，关联的图片文件会一起删除。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun RoleChip(role: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(6.dp),
        color = Color.Black.copy(alpha = 0.62f),
        contentColor = Color.White,
    ) {
        Text(
            text = ImageRoles.label(role),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun EditableImageTile(
    image: EditableImage,
    removing: Boolean,
    enabled: Boolean,
    onRemove: () -> Unit,
    onCycleRole: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(112.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        NetworkImage(
            model = image.thumbUrl ?: image.url,
            contentDescription = image.url,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        RoleChip(
            role = image.role,
            onClick = if (enabled && !removing) onCycleRole else null,
            modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
        )
        if (removing) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = Color.White)
            }
        } else {
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.55f),
                contentColor = Color.White,
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "移除图片",
                    modifier = Modifier
                        .size(24.dp)
                        .clickable(enabled = enabled, onClick = onRemove)
                        .padding(4.dp),
                )
            }
        }
    }
}

@Composable
private fun PendingUploadTile(
    item: PendingUpload,
    enabled: Boolean,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onCycleRole: () -> Unit,
) {
    val uploading = item.status == PendingUpload.STATUS_UPLOADING
    Box(
        modifier = Modifier
            .size(112.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        NetworkImage(
            model = File(item.localPath),
            contentDescription = "待上传图片",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        // 底部半透明遮罩承载状态与操作。
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (item.status) {
                PendingUpload.STATUS_FAILED -> {
                    Text(
                        text = "上传失败",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFFB4AB),
                    )
                    Row {
                        TextButton(
                            onClick = onRetry,
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        ) {
                            Text("重试", style = MaterialTheme.typography.labelSmall, color = Color.White)
                        }
                        TextButton(
                            onClick = onRemove,
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        ) {
                            Text("移除", style = MaterialTheme.typography.labelSmall, color = Color.White)
                        }
                    }
                }

                PendingUpload.STATUS_UPLOADING -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            progress = { item.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "${(item.progress.coerceIn(0f, 1f) * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "取消",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier
                                .clickable(enabled = enabled, onClick = onCancel)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }

                else -> {
                    Text(
                        text = "等待上传",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            }
        }
        RoleChip(
            role = item.role,
            onClick = if (enabled && !uploading) onCycleRole else null,
            modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
        )
        if (uploading) {
            // 顶部提示上传中，避免和底部进度重叠。
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.55f),
            ) {
                Text(
                    text = "上传中",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun DraftField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    singleLine: Boolean = false,
    minLines: Int = 1,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        isError = error != null,
        supportingText = { if (error != null) Text(error) },
        singleLine = singleLine,
        minLines = minLines,
        enabled = enabled,
    )
}
