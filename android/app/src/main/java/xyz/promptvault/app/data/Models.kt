package xyz.promptvault.app.data

import kotlinx.serialization.Serializable

const val MAX_PROMPT_IMAGES = 20
const val MAX_POSITIVE_LENGTH = 20000

/** 外观设置：只影响本机，与所选服务器无关。 */
data class AppSettings(
    val dynamicColor: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
)

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK;

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: SYSTEM
    }
}

/** 提示词摘要，来自 `GET /api/v1/prompts`，也用于本地最近浏览。 */
@Serializable
data class PromptSummary(
    val id: Long,
    val title: String,
    val tags: List<String> = emptyList(),
    val thumbUrl: String? = null,
    val updatedAt: String? = null,
)

/** 图片角色统一用字符串在 DTO/草稿间流转，UI 负责中文标签。 */
object ImageRoles {
    const val EXAMPLE = "example"
    const val REFERENCE = "reference"
    const val GENERATED = "generated"
    val all = listOf(EXAMPLE, REFERENCE, GENERATED)

    fun next(role: String): String {
        val index = all.indexOf(role)
        return all[(index + 1).mod(all.size)]
    }

    fun label(role: String): String = when (role) {
        REFERENCE -> "参考图"
        GENERATED -> "生成结果"
        else -> "示例图"
    }
}

@Serializable
data class PromptImage(
    val id: Long,
    val url: String,
    val thumbUrl: String?,
    val filePath: String? = null,
    val thumbPath: String? = null,
    val role: String = ImageRoles.EXAMPLE,
    val sortOrder: Int = 0,
)

/** 提示词详情，来自 `GET /api/v1/prompts/{id}`。 */
@Serializable
data class PromptDetail(
    val id: Long,
    val title: String,
    val type: String,
    val positive: String,
    val negative: String,
    val model: String?,
    val sampler: String?,
    val steps: Int?,
    val cfgScale: Double?,
    val seed: String?,
    val width: Int?,
    val height: Int?,
    val lora: String?,
    val sourceUrl: String?,
    val notes: String?,
    val visibility: String,
    val tags: List<String>,
    val updatedAt: String?,
    val images: List<PromptImage>,
) {
    val sizeLabel: String? = if (width != null && height != null) "$width × $height" else null
}

data class TagCount(
    val name: String,
    val count: Int,
)

/**
 * 编辑器表单，只包含本客户端可编辑的字段（文本与基础属性）。
 * 模型/采样器/步数等旧字段不再由本地表单携带：更新改用 PATCH，未提交字段由服务端保持原值。
 */
@Serializable
data class PromptDraft(
    val title: String = "",
    val positive: String = "",
    val negative: String = "",
    val sourceUrl: String = "",
    val notes: String = "",
    val visibility: String = "public",
    val tagsText: String = "",
    val type: String? = null,
) {
    /** 与后台一致：逗号或中文逗号分隔，去空去重。 */
    fun tags(): List<String> =
        tagsText.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}

/** 详情转列表摘要：缩略图取角色优先（示例图 > 生成结果 > 参考图）且顺序最靠前的一张。 */
fun PromptDetail.toSummary(): PromptSummary {
    val rank = mapOf(ImageRoles.EXAMPLE to 0, ImageRoles.GENERATED to 1, ImageRoles.REFERENCE to 2)
    val thumb = images
        .sortedWith(compareBy({ rank[it.role] ?: 3 }, { it.sortOrder }))
        .firstOrNull()
        ?.let { it.thumbUrl ?: it.url }
    return PromptSummary(
        id = id,
        title = title,
        tags = tags,
        thumbUrl = thumb,
        updatedAt = updatedAt,
    )
}

fun PromptDetail.toDraft(): PromptDraft = PromptDraft(
    title = title,
    positive = positive,
    negative = negative,
    sourceUrl = sourceUrl.orEmpty(),
    notes = notes.orEmpty(),
    visibility = visibility,
    tagsText = tags.joinToString(", "),
    type = type,
)

/** 编辑器内已上传/已存在的图片引用。 */
@Serializable
data class EditableImage(
    val clientId: String,
    val role: String = ImageRoles.EXAMPLE,
    val url: String,
    val thumbUrl: String? = null,
    val filePath: String? = null,
    val thumbPath: String? = null,
    /** true 表示本次会话新上传，尚未随提示词保存；移除时可立即要求服务端删除文件。 */
    val uploadedLocally: Boolean = false,
)

@Serializable
data class PendingUpload(
    val clientId: String,
    val localPath: String,
    val role: String = ImageRoles.EXAMPLE,
    /** queued / uploading / failed（uploaded 会转成 EditableImage，不再留在队列）。 */
    val status: String = STATUS_QUEUED,
    val error: String? = null,
    val progress: Float = 0f,
) {
    companion object {
        const val STATUS_QUEUED = "queued"
        const val STATUS_UPLOADING = "uploading"
        const val STATUS_FAILED = "failed"
    }
}

/** 本地草稿：文本 + 图片列表 + 待上传队列，按服务器隔离保存。 */
@Serializable
data class SavedEditorState(
    val draft: PromptDraft = PromptDraft(),
    val images: List<EditableImage> = emptyList(),
    val pending: List<PendingUpload> = emptyList(),
    val dirty: Boolean = true,
    val updatedAt: Long = 0L,
)

@Serializable
data class CollectionSummary(
    val id: Long,
    val name: String,
    val slug: String,
    val description: String? = null,
    val isPublic: Boolean = true,
    val coverPath: String? = null,
    val coverThumbPath: String? = null,
    val coverUrl: String? = null,
    val coverThumbUrl: String? = null,
    val promptCount: Int = 0,
    val sortOrder: Int = 0,
    val createdAt: String? = null,
    val updatedAt: String? = null,
)

@Serializable
data class CollectionDetail(
    val collection: CollectionSummary,
    val promptIds: List<Long> = emptyList(),
)

@Serializable
data class UploadedImage(
    val role: String,
    val filePath: String,
    val thumbPath: String,
    val url: String,
    val thumbUrl: String,
) {
    fun toEditable(clientId: String, uploadedLocally: Boolean = true) = EditableImage(
        clientId = clientId,
        role = role,
        url = url,
        thumbUrl = thumbUrl,
        filePath = filePath,
        thumbPath = thumbPath,
        uploadedLocally = uploadedLocally,
    )
}

/** 服务端 `/api/v1/meta` 的能力快照。 */
data class ServerMeta(
    val name: String,
    val apiVersion: String,
    val siteUrl: String?,
    val features: List<String>,
    val authModes: List<String>,
    val pageSize: Int,
    val uploadMaxMb: Int = 10,
)

/** 一页摘要 + 下一页游标。 */
data class FeedPage(
    val items: List<PromptSummary>,
    val nextCursor: String?,
)

/** 401 后对外广播的服务器级认证失效事件。 */
data class AuthEvent(
    val serverId: String,
    val serverName: String,
)

/** 编辑器字段校验：与服务端 promptSchema 对齐，客户端只做提前拦截。 */
object PromptDraftValidator {
    fun validate(draft: PromptDraft): Map<String, String> {
        val errors = linkedMapOf<String, String>()
        val title = draft.title.trim()
        if (title.isEmpty()) errors["title"] = "标题必填"
        else if (title.length > 200) errors["title"] = "标题最多 200 字"
        if (draft.positive.isEmpty()) errors["positive_prompt"] = "正向提示词必填"
        else if (draft.positive.length > MAX_POSITIVE_LENGTH) errors["positive_prompt"] = "正向提示词最多 20000 字"
        if (draft.negative.length > MAX_POSITIVE_LENGTH) errors["negative_prompt"] = "负向提示词最多 20000 字"
        if (draft.sourceUrl.trim().length > 1000) errors["source_url"] = "来源链接最多 1000 字"
        if (draft.notes.length > 8000) errors["notes"] = "备注最多 8000 字"
        val tags = draft.tags()
        if (tags.size > 50) errors["tags"] = "标签最多 50 个"
        else if (tags.any { it.length > 60 }) errors["tags"] = "单个标签最多 60 字"
        if (draft.visibility != "public" && draft.visibility != "private") errors["visibility"] = "可见性不合法"
        return errors
    }
}
