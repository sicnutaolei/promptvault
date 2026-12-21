package xyz.promptvault.app.data

import java.net.URI

/** 外部文本/链接的纯解析逻辑（不依赖 Android，便于 JVM 单测）。 */
data class PromptLinkTarget(
    val origin: String,
    val promptId: Long,
    val url: String,
)

object ShareParser {
    private const val TRAILING_PUNCTUATION = ".,;:!?)]}，。；：！？）】、》\"'"
    private val URL_REGEX = Regex("""https?://[^\s<>"'，。；：！？、）】》〉」』]+""", RegexOption.IGNORE_CASE)
    private val PROMPT_PATH = Regex("""^/p/(\d+)/?$""")

    /** 从分享文本中提取第一条 http(s) 链接作为来源链接；去掉句末标点。 */
    fun extractSourceUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return URL_REGEX.find(text)?.value?.trimEnd { it in TRAILING_PUNCTUATION }?.takeIf { it.length > 8 }
    }

    /** 过长文本截断到正向提示词上限，返回 (内容, 是否截断)。 */
    fun truncate(text: String, max: Int = MAX_POSITIVE_LENGTH): Pair<String, Boolean> {
        if (text.length <= max) return text to false
        return text.substring(0, max) to true
    }

    /**
     * 解析 `scheme://host[:port]/p/{id}`；不接受其他 scheme/host 形式或额外路径，不解析用户信息。
     * 返回的 origin 只由 scheme + host + 非默认端口组成，作为不可信输入交给上层匹配已保存服务器，绝不会自动添加。
     */
    fun parsePromptLink(rawUrl: String): PromptLinkTarget? {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val path = uri.path ?: return null
        val match = PROMPT_PATH.matchEntire(path) ?: return null
        val id = match.groupValues[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val defaultPort = if (scheme == "https") 443 else 80
        val port = uri.port.takeIf { it > 0 && it != defaultPort }
        val origin = buildString {
            append(scheme).append("://").append(host)
            if (port != null) append(':').append(port)
        }
        return PromptLinkTarget(origin = origin, promptId = id, url = rawUrl)
    }
}
