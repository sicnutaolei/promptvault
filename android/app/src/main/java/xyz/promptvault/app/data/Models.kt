package xyz.promptvault.app.data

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

/** 提示词摘要，来自 `GET /api/v1/prompts`。 */
data class PromptSummary(
    val id: Long,
    val title: String,
    val tags: List<String>,
    val thumbUrl: String?,
    val updatedAt: String?,
)

data class PromptImage(
    val id: Long,
    val url: String,
    val thumbUrl: String?,
)

/** 提示词详情，来自 `GET /api/v1/prompts/{id}`。 */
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
 * 编辑器表单。界面只改文本类字段；模型/采样器/步数等旧字段不在界面里编辑，
 * 但 PUT 是全量语义（未提供的可选字段会被写成 NULL），所以必须原样回传。
 */
data class PromptDraft(
    val title: String = "",
    val positive: String = "",
    val negative: String = "",
    val sourceUrl: String = "",
    val notes: String = "",
    val visibility: String = "public",
    val tagsText: String = "",
    val type: String? = null,
    val model: String? = null,
    val sampler: String? = null,
    val steps: Int? = null,
    val cfgScale: Double? = null,
    val seed: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val lora: String? = null,
) {
    /** 与后台一致：逗号或中文逗号分隔，去空去重。 */
    fun tags(): List<String> =
        tagsText.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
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
    model = model,
    sampler = sampler,
    steps = steps,
    cfgScale = cfgScale,
    seed = seed,
    width = width,
    height = height,
    lora = lora,
)

/** 一页摘要 + 下一页游标。 */
data class FeedPage(
    val items: List<PromptSummary>,
    val nextCursor: String?,
)
