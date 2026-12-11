package xyz.promptvault.app.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.unit.dp
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.ui.common.LoadingBlock

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    state: EditorUiState,
    isEdit: Boolean,
    onBack: () -> Unit,
    onDraftChange: ((PromptDraft) -> PromptDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onSaved: () -> Unit,
    onDeleted: () -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(state.saved) { if (state.saved) onSaved() }
    LaunchedEffect(state.deleted) { if (state.deleted) onDeleted() }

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
                            enabled = !state.submitting && !state.deleting,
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
        if (state.loading) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) { LoadingBlock() }
            return@Scaffold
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
                Text(
                    text = "当前服务器未登录，登录后才能保存。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            state.error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            DraftField(
                label = "标题",
                value = state.draft.title,
                onValueChange = { value -> onDraftChange { it.copy(title = value) } },
                error = state.fieldErrors["title"],
                singleLine = true,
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
                )
                Text("公开")
                Spacer(Modifier.padding(horizontal = 6.dp))
                RadioButton(
                    selected = state.draft.visibility == "private",
                    onClick = { onDraftChange { it.copy(visibility = "private") } },
                )
                Text("私有")
            }

            DraftField(
                label = "标签（逗号分隔）",
                value = state.draft.tagsText,
                onValueChange = { value -> onDraftChange { it.copy(tagsText = value) } },
                error = state.fieldErrors["tags"],
                singleLine = true,
            )
            DraftField(
                label = "正向提示词",
                value = state.draft.positive,
                onValueChange = { value -> onDraftChange { it.copy(positive = value) } },
                error = state.fieldErrors["positive_prompt"],
                minLines = 5,
            )
            DraftField(
                label = "负向提示词",
                value = state.draft.negative,
                onValueChange = { value -> onDraftChange { it.copy(negative = value) } },
                error = state.fieldErrors["negative_prompt"],
                minLines = 3,
            )
            DraftField(
                label = "来源链接",
                value = state.draft.sourceUrl,
                onValueChange = { value -> onDraftChange { it.copy(sourceUrl = value) } },
                error = state.fieldErrors["source_url"],
                singleLine = true,
            )
            DraftField(
                label = "备注",
                value = state.draft.notes,
                onValueChange = { value -> onDraftChange { it.copy(notes = value) } },
                error = state.fieldErrors["notes"],
                minLines = 3,
            )

            Text(
                text = "客户端暂不支持上传图片；编辑时会保留服务器上已有的图片。",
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
                    Spacer(Modifier.padding(horizontal = 6.dp))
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
            text = { Text("删除后无法恢复，关联图片会一起删除。") },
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
private fun DraftField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    singleLine: Boolean = false,
    minLines: Int = 1,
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
    )
}
