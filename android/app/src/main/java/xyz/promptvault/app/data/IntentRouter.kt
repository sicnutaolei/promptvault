package xyz.promptvault.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed interface IncomingIntent {
    /** 来自系统分享的文本/图片。imageFiles 是已复制到应用私有目录的压缩 WebP 绝对路径。 */
    data class Share(
        val text: String?,
        val sourceUrl: String?,
        val imageFiles: List<String>,
        val truncated: Boolean,
        val imageError: String?,
    ) : IncomingIntent

    data class PromptLink(val target: PromptLinkTarget) : IncomingIntent
}

/**
 * 把外部 Intent 收敛成应用内可消费事件：
 * - 分享 URI 的读取授权只在本次 Intent 生命周期内有效，因此立即在 IO 线程压缩并复制到私有目录后再发布事件；
 * - 深链只解析出 origin + 正整数 id，交给 UI 去匹配“已保存的服务器”，不会自动请求或添加不可信地址。
 */
class IntentRouter(
    private val context: Context,
    private val localStore: LocalDataStore,
    private val scope: CoroutineScope,
) {
    private val _pending = MutableStateFlow<IncomingIntent?>(null)
    val pending: StateFlow<IncomingIntent?> = _pending.asStateFlow()

    fun handle(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> handleSend(intent)
            Intent.ACTION_SEND_MULTIPLE -> handleSendMultiple(intent)
            Intent.ACTION_VIEW -> handleView(intent)
        }
    }

    /** 仅供快速创建编辑器取走分享事件；取走后清空，避免重复预填。 */
    fun takePendingShare(): IncomingIntent.Share? {
        val current = _pending.value
        if (current is IncomingIntent.Share) {
            _pending.value = null
            return current
        }
        return null
    }

    fun consume() {
        _pending.value = null
    }

    private fun handleSend(intent: Intent) {
        val uri = sendStream(intent)
        handleShare(intent, if (uri != null) listOf(uri) else emptyList())
    }

    private fun handleSendMultiple(intent: Intent) {
        handleShare(intent, sendMultipleStreams(intent))
    }

    private fun handleView(intent: Intent) {
        val raw = intent.dataString ?: return
        val target = ShareParser.parsePromptLink(raw) ?: return
        _pending.value = IncomingIntent.PromptLink(target)
    }

    private fun handleShare(intent: Intent, uris: List<Uri>) {
        val rawText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.takeIf { it.isNotEmpty() }
        val uniqueUris = uris.distinct().take(MAX_SHARED_IMAGES)

        if (uniqueUris.isEmpty()) {
            if (rawText == null) {
                _pending.value = IncomingIntent.Share(null, null, emptyList(), false, "分享内容为空，或没有可读取的图片")
                return
            }
            val (text, truncated) = ShareParser.truncate(rawText)
            _pending.value = IncomingIntent.Share(text, ShareParser.extractSourceUrl(rawText), emptyList(), truncated, null)
            return
        }

        scope.launch {
            val files = mutableListOf<String>()
            var failed = 0
            val dir = localStore.shareInboxDir()
            for (uri in uniqueUris) {
                val out = File(dir, "${UUID.randomUUID()}.webp")
                val ok = withContext(Dispatchers.IO) {
                    runCatching { ImageCompressor.compress(context, uri, out) }.isSuccess
                }
                if (ok) files += out.absolutePath else failed++
            }
            val (text, truncated) = rawText?.let { ShareParser.truncate(it) } ?: (null to false)
            val imageError = when {
                files.isEmpty() -> "无法读取分享的图片，可能来源已失效"
                failed > 0 -> "有 $failed 张图片无法读取，已跳过"
                uniqueUris.size < uris.distinct().size -> "最多一次导入 $MAX_SHARED_IMAGES 张图片"
                else -> null
            }
            _pending.value = IncomingIntent.Share(
                text = text,
                sourceUrl = rawText?.let { ShareParser.extractSourceUrl(it) },
                imageFiles = files,
                truncated = truncated,
                imageError = imageError,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun sendStream(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    @Suppress("DEPRECATION")
    private fun sendMultipleStreams(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }

    private companion object {
        const val MAX_SHARED_IMAGES = 10
    }
}
