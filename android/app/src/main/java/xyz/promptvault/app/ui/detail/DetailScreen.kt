package xyz.promptvault.app.ui.detail

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import xyz.promptvault.app.data.PromptDetail
import xyz.promptvault.app.ui.common.EmptyState
import xyz.promptvault.app.ui.common.LoadingBlock
import xyz.promptvault.app.ui.common.formatDay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    state: DetailUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    fun copy(text: String, label: String) {
        clipboard.setText(AnnotatedString(text))
        Toast.makeText(context, "$label 已复制", Toast.LENGTH_SHORT).show()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.detail?.title ?: "详情",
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
                    val detail = state.detail
                    if (detail != null) {
                        if (state.canWrite) {
                            IconButton(onClick = onEdit) {
                                Icon(Icons.Default.Edit, contentDescription = "编辑")
                            }
                        }
                        IconButton(onClick = {
                            val text = buildString {
                                appendLine(detail.title)
                                appendLine()
                                appendLine(detail.positive)
                                if (detail.negative.isNotBlank()) {
                                    appendLine()
                                    appendLine("Negative: ${detail.negative}")
                                }
                                state.pageUrl?.let { appendLine(); append(it) }
                            }
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            context.startActivity(Intent.createChooser(intent, "分享提示词"))
                        }) {
                            Icon(Icons.Default.Share, contentDescription = "分享")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        val detail = state.detail
        when {
            state.loading && detail == null -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) { LoadingBlock() }

            detail == null -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = Icons.Default.Warning,
                    title = "打不开这条提示词",
                    message = state.error ?: "服务器没有返回内容。",
                    actionLabel = "重试",
                    onAction = onRetry,
                )
            }

            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                if (detail.images.isNotEmpty()) {
                    PromptGallery(detail)
                    Spacer(Modifier.padding(top = 12.dp))
                }

                Text(
                    text = detail.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )

                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MetaChip(if (detail.type == "img2img") "图生图" else "文生图")
                    MetaChip(if (detail.visibility == "private") "私有" else "公开")
                    formatDay(detail.updatedAt)?.let { MetaChip(it) }
                }

                if (detail.tags.isNotEmpty()) {
                    Row(
                        modifier = Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        detail.tags.take(4).forEach { tag ->
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }

                val meta = buildList {
                    detail.model?.takeIf { it.isNotBlank() }?.let { add("模型" to it) }
                    detail.sampler?.takeIf { it.isNotBlank() }?.let { add("采样器" to it) }
                    detail.steps?.let { add("步数" to it.toString()) }
                    detail.cfgScale?.let { add("CFG" to it.toString()) }
                    detail.seed?.takeIf { it.isNotBlank() }?.let { add("种子" to it) }
                    detail.sizeLabel?.let { add("尺寸" to it) }
                    detail.lora?.takeIf { it.isNotBlank() }?.let { add("LoRA" to it) }
                }
                if (meta.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            meta.forEach { (label, value) ->
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(width = 56.dp, height = 20.dp),
                                    )
                                    Text(
                                        text = value,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                PromptBlock(
                    label = "正向提示词",
                    text = detail.positive,
                    onCopy = { copy(detail.positive, "正向提示词") },
                )
                if (detail.negative.isNotBlank()) {
                    PromptBlock(
                        label = "负向提示词",
                        text = detail.negative,
                        onCopy = { copy(detail.negative, "负向提示词") },
                    )
                }
                if (!detail.notes.isNullOrBlank()) {
                    PromptBlock(
                        label = "备注",
                        text = detail.notes,
                        onCopy = { copy(detail.notes, "备注") },
                    )
                }

                Spacer(Modifier.padding(top = 8.dp))
                Button(
                    onClick = { copy(detail.positive, "正向提示词") },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("复制正向提示词") }

                val pageUrl = state.pageUrl
                if (pageUrl != null) {
                    OutlinedButton(
                        onClick = { uriHandler.openUri(pageUrl) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    ) { Text("在浏览器打开") }
                }

                detail.sourceUrl?.takeIf { it.isNotBlank() }?.let { url ->
                    FilledTonalButton(
                        onClick = { uriHandler.openUri(url) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    ) { Text("查看原始出处") }
                }

                Spacer(Modifier.padding(top = 24.dp))
            }
        }
    }
}

@Composable
private fun PromptGallery(detail: PromptDetail) {
    val pagerState = rememberPagerState(pageCount = { detail.images.size })
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
            val image = detail.images[page]
            AsyncImage(
                model = image.url,
                contentDescription = detail.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (detail.images.size > 1) {
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            ) {
                Text(
                    text = "${pagerState.currentPage + 1}/${detail.images.size}",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun MetaChip(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun PromptBlock(label: String, text: String, onCopy: () -> Unit) {
    Column(modifier = Modifier.padding(top = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "复制",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onCopy)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = null,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(14.dp),
            )
        }
    }
}
