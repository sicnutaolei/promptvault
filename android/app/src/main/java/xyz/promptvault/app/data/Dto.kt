package xyz.promptvault.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * 线上契约的 DTO 层：只负责“跟服务端对上”，不参与 UI。
 * 字段命名严格按 /api/v1 的返回，跨版本差异由默认值 + ignoreUnknownKeys 容错。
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
    val role: String = ImageRoles.EXAMPLE,
    val url: String? = null,
    val thumbUrl: String? = null,
    /** v2.0 服务端新增；旧服务端不返回时为 null，此时编辑器不会改图片列表。 */
    val filePath: String? = null,
    val thumbPath: String? = null,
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

@Serializable
data class ImageWriteDto(
    val role: String,
    val filePath: String,
    val thumbPath: String,
)

/** 新建请求体（POST /api/v1/prompts），字段名与服务端 promptSchema 一致。 */
@Serializable
data class PromptWriteRequest(
    val title: String,
    val positive_prompt: String,
    val type: String? = null,
    val negative_prompt: String? = null,
    val source_url: String? = null,
    val notes: String? = null,
    val visibility: String? = null,
    val tags: List<String>? = null,
    val images: List<ImageWriteDto>? = null,
)

/**
 * 局部更新请求体（PATCH /api/v1/prompts/{id}）。
 * 未编辑的旧字段（model/sampler/steps/...）不放进请求，由服务端保持，避免覆盖其他端修改。
 */
@Serializable
data class PromptPatchRequest(
    val title: String? = null,
    val positive_prompt: String? = null,
    val type: String? = null,
    val negative_prompt: String? = null,
    val source_url: String? = null,
    val notes: String? = null,
    val visibility: String? = null,
    val tags: List<String>? = null,
    val images: List<ImageWriteDto>? = null,
)

@Serializable
data class DeleteDto(
    val ok: Boolean = false,
    val deletedId: Long? = null,
)

@Serializable
data class UploadDto(
    val role: String = ImageRoles.EXAMPLE,
    val filePath: String,
    val thumbPath: String,
    val url: String,
    val thumbUrl: String,
)

@Serializable
data class UploadResponseDto(
    val ok: Boolean = false,
    val upload: UploadDto? = null,
    val limits: LimitsDto? = null,
)

@Serializable
data class DeleteUploadDto(
    val ok: Boolean = false,
    val deleted: Boolean? = null,
)

@Serializable
data class CollectionDto(
    val id: Long,
    val name: String = "",
    val slug: String = "",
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
data class CollectionListDto(
    val ok: Boolean = false,
    val items: List<CollectionDto> = emptyList(),
)

@Serializable
data class CollectionDetailDto(
    val ok: Boolean = false,
    val collection: CollectionDto? = null,
    val promptIds: List<Long> = emptyList(),
)

@Serializable
data class PromptIdsDto(
    val ok: Boolean = false,
    val promptIds: List<Long> = emptyList(),
)

@Serializable
data class PromptIdRequest(val promptId: Long)
