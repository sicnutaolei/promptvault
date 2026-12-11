package xyz.promptvault.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * 线上契约的 DTO 层：只负责“跟服务端对上”，不参与 UI。
 * 字段命名严格按 /api/v1 的返回（见仓库根 API设计.md），跨版本差异一律容错处理。
 */

@Serializable
data class MetaDto(
    val ok: Boolean = false,
    val api: ApiDto? = null,
    val site: SiteDto? = null,
    val auth: AuthDto? = null,
    val features: Map<String, JsonElement>? = null,
    val limits: LimitsDto? = null,
)

@Serializable
data class ApiDto(
    // 服务端给的是数字 1，未来可能升成 "1.1"，用 JsonElement 兼容两种写法
    val version: JsonElement? = null,
    val minClient: JsonElement? = null,
)

@Serializable
data class SiteDto(
    val name: String = "",
    val url: String? = null,
)

@Serializable
data class AuthDto(
    val modes: List<String> = emptyList(),
    val tokenTtlSeconds: Long? = null,
)

@Serializable
data class LimitsDto(
    val pageSize: Int? = null,
    val maxPageSize: Int? = null,
    val uploadMaxMb: Int? = null,
)

@Serializable
data class ErrorDto(
    val ok: Boolean = false,
    val code: String? = null,
    val error: String? = null,
    /** 400 时的 zod 字段级错误：`{ "title": ["标题必填"] }`。 */
    val fields: Map<String, List<String>>? = null,
)

@Serializable
data class TokenDto(
    val ok: Boolean = false,
    val token: String = "",
    @SerialName("token_type") val tokenType: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val user: UserDto? = null,
)

@Serializable
data class UserDto(
    val id: Long = 0,
    val username: String = "",
)

@Serializable
data class FeedDto(
    val ok: Boolean = false,
    val items: List<SummaryDto> = emptyList(),
    val nextCursor: String? = null,
)

@Serializable
data class SummaryDto(
    val id: Long,
    val title: String = "",
    val tags: List<String> = emptyList(),
    val thumbUrl: String? = null,
    val updatedAt: String? = null,
)

@Serializable
data class DetailDto(
    val ok: Boolean = false,
    val prompt: PromptDto? = null,
)

@Serializable
data class PromptDto(
    val id: Long,
    val title: String = "",
    val type: String = "text2img",
    val positivePrompt: String = "",
    val negativePrompt: String? = null,
    val model: String? = null,
    val sampler: String? = null,
    val steps: Int? = null,
    val cfgScale: Double? = null,
    val seed: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val lora: String? = null,
    val sourceUrl: String? = null,
    val notes: String? = null,
    val visibility: String = "public",
    val tags: List<String> = emptyList(),
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val images: List<ImageDto> = emptyList(),
)

@Serializable
data class ImageDto(
    val id: Long,
    val role: String = "example",
    val url: String? = null,
    val thumbUrl: String? = null,
    val sortOrder: Int = 0,
)

@Serializable
data class TagsDto(
    val ok: Boolean = false,
    val items: List<TagDto> = emptyList(),
)

@Serializable
data class TagDto(
    val name: String = "",
    val count: Int = 0,
)

@Serializable
data class TokenRequest(
    val username: String,
    val password: String,
)

/**
 * 写接口请求体（POST /api/v1/prompts、PUT /api/v1/prompts/{id}），字段名与 API设计.md 第 5 节一致。
 * null 字段不会被编码（Json.explicitNulls = false）。
 * 不带 images：客户端不能上传图片，PUT 省略该字段时服务端保留现有图片。
 */
@Serializable
data class PromptWriteRequest(
    val title: String,
    val positive_prompt: String,
    val type: String? = null,
    val negative_prompt: String? = null,
    val model: String? = null,
    val sampler: String? = null,
    val steps: Int? = null,
    val cfg_scale: Double? = null,
    val seed: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val lora: String? = null,
    val source_url: String? = null,
    val notes: String? = null,
    val visibility: String? = null,
    val tags: List<String>? = null,
)

@Serializable
data class DeleteDto(
    val ok: Boolean = false,
    val deletedId: Long? = null,
)
