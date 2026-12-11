package xyz.promptvault.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 服务端返回的业务错误或网络错误，UI 只认 code、message 与字段级错误。 */
class ApiException(
    val code: String,
    override val message: String,
    val fields: Map<String, List<String>> = emptyMap(),
) : Exception(message)

/** 服务器地址的规范化与拼接。 */
object ServerUrls {

    fun normalize(raw: String): String? {
        var value = raw.trim()
        if (value.isEmpty()) return null
        if (!value.startsWith("http://", true) && !value.startsWith("https://", true)) {
            value = "https://$value"
        }
        value = value.trimEnd('/')
        value = value.removeSuffix("/api/v1").removeSuffix("/api").trimEnd('/')
        val host = value.substringAfter("://", "")
        if (host.isBlank() || host.startsWith("/")) return null
        return value
    }

    fun join(baseUrl: String, path: String): String =
        baseUrl.trimEnd('/') + if (path.startsWith("/")) path else "/$path"

    /** 服务端返回的图片多为 `/media/...` 相对路径，统一补成绝对地址。 */
    fun resolve(baseUrl: String, url: String?): String? {
        if (url.isNullOrBlank()) return null
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        return join(baseUrl, url)
    }

    fun promptPage(baseUrl: String, id: Long): String = join(baseUrl, "/p/$id")
}

/** 能力探测结果，来自 `GET /api/v1/meta`。 */
data class ServerMeta(
    val name: String,
    val apiVersion: String,
    val siteUrl: String?,
    val features: List<String>,
    val authModes: List<String>,
    val pageSize: Int,
)

/**
 * 轻量 v1 客户端：OkHttp + kotlinx.serialization，手写而不引 Retrofit，减少一层版本风险。
 * 所有方法都是 suspend，内部切 IO。
 */
class RemoteApi {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun fetchMeta(baseUrl: String): ServerMeta {
        val element = call(baseUrl, "/api/v1/meta")
        val meta = decode<MetaDto>(element)
        val version = meta.api?.version?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            ?: throw ApiException("INCOMPATIBLE", "该地址不是 PromptVault 兼容服务（缺少 api.version）")
        val features = meta.features.orEmpty()
            .filterValues { runCatching { it.jsonPrimitive.booleanOrNull == true }.getOrDefault(false) }
            .keys
            .toList()
        return ServerMeta(
            name = meta.site?.name?.takeIf { it.isNotBlank() } ?: baseUrl.substringAfter("://"),
            apiVersion = version,
            siteUrl = meta.site?.url,
            features = features,
            authModes = meta.auth?.modes.orEmpty(),
            pageSize = (meta.limits?.pageSize ?: 24).coerceIn(1, 60),
        )
    }

    suspend fun requestToken(
        baseUrl: String,
        username: String,
        password: String,
    ): TokenDto {
        val body = json.encodeToString(TokenRequest.serializer(), TokenRequest(username, password))
        val element = call(baseUrl, "/api/v1/auth/token", httpMethod = "POST", body = body)
        val token = decode<TokenDto>(element)
        if (token.token.isBlank()) throw ApiException("UNAUTHORIZED", "服务器没有返回 token")
        return token
    }

    suspend fun feed(
        server: ServerProfile,
        query: String,
        tag: String?,
        cursor: String?,
        limit: Int,
    ): FeedPage {
        val params = linkedMapOf("limit" to limit.toString())
        if (query.isNotBlank()) params["q"] = query.trim()
        if (!tag.isNullOrBlank()) params["tag"] = tag
        if (!cursor.isNullOrBlank()) params["cursor"] = cursor
        val dto = decode<FeedDto>(call(server.baseUrl, "/api/v1/prompts", server = server, params = params))
        return FeedPage(
            items = dto.items.map {
                PromptSummary(
                    id = it.id,
                    title = it.title.ifBlank { "未命名" },
                    tags = it.tags,
                    thumbUrl = ServerUrls.resolve(server.baseUrl, it.thumbUrl),
                    updatedAt = it.updatedAt,
                )
            },
            nextCursor = dto.nextCursor?.takeIf { it.isNotBlank() },
        )
    }

    suspend fun detail(server: ServerProfile, id: Long): PromptDetail {
        val dto = decode<DetailDto>(call(server.baseUrl, "/api/v1/prompts/$id", server = server))
        val prompt = dto.prompt ?: throw ApiException("NOT_FOUND", "提示词不存在")
        return PromptDetail(
            id = prompt.id,
            title = prompt.title.ifBlank { "未命名" },
            type = prompt.type,
            positive = prompt.positivePrompt,
            negative = prompt.negativePrompt.orEmpty(),
            model = prompt.model,
            sampler = prompt.sampler,
            steps = prompt.steps,
            cfgScale = prompt.cfgScale,
            seed = prompt.seed,
            width = prompt.width,
            height = prompt.height,
            lora = prompt.lora,
            sourceUrl = prompt.sourceUrl,
            notes = prompt.notes,
            visibility = prompt.visibility,
            tags = prompt.tags,
            updatedAt = prompt.updatedAt,
            images = prompt.images
                .sortedBy { it.sortOrder }
                .mapNotNull { image ->
                    val url = ServerUrls.resolve(server.baseUrl, image.url) ?: return@mapNotNull null
                    PromptImage(
                        id = image.id,
                        url = url,
                        thumbUrl = ServerUrls.resolve(server.baseUrl, image.thumbUrl),
                    )
                },
        )
    }

    suspend fun tags(server: ServerProfile): List<TagCount> {
        val dto = decode<TagsDto>(call(server.baseUrl, "/api/v1/tags", server = server))
        return dto.items.map { TagCount(it.name, it.count) }
    }

    /** 新建提示词，返回服务端分配的 id。 */
    suspend fun createPrompt(server: ServerProfile, input: PromptWriteRequest): Long {
        val body = json.encodeToString(PromptWriteRequest.serializer(), input)
        val dto = decode<DetailDto>(call(server.baseUrl, "/api/v1/prompts", server = server, httpMethod = "POST", body = body))
        return dto.prompt?.id ?: throw ApiException("BAD_RESPONSE", "服务器没有返回新建的提示词")
    }

    /** 全量更新；请求体不带 images，服务端保留现有图片。 */
    suspend fun updatePrompt(server: ServerProfile, id: Long, input: PromptWriteRequest) {
        val body = json.encodeToString(PromptWriteRequest.serializer(), input)
        call(server.baseUrl, "/api/v1/prompts/$id", server = server, httpMethod = "PUT", body = body)
    }

    suspend fun deletePrompt(server: ServerProfile, id: Long) {
        val dto = decode<DeleteDto>(call(server.baseUrl, "/api/v1/prompts/$id", server = server, httpMethod = "DELETE"))
        if (dto.deletedId == null) throw ApiException("BAD_RESPONSE", "服务器没有确认删除")
    }

    private inline fun <reified T> decode(element: JsonElement): T =
        try {
            json.decodeFromJsonElement(serializer<T>(), element)
        } catch (e: Exception) {
            throw ApiException("BAD_RESPONSE", "响应格式无法识别：${e.message ?: "解析失败"}")
        }

    private suspend fun call(
        baseUrl: String,
        path: String,
        server: ServerProfile? = null,
        params: Map<String, String> = emptyMap(),
        httpMethod: String = "GET",
        body: String? = null,
    ): JsonElement = withContext(Dispatchers.IO) {
        val rawUrl = ServerUrls.join(baseUrl, path)
        val url = rawUrl.toHttpUrlOrNull() ?: throw ApiException("BAD_URL", "服务器地址无效")
        val builder = url.newBuilder()
        params.forEach { (key, value) -> builder.addQueryParameter(key, value) }

        val request = Request.Builder()
            .url(builder.build())
            .header("Accept", "application/json")
            .apply {
                val token = server?.takeIf { it.hasValidToken }?.token
                if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
                when (httpMethod) {
                    "GET" -> get()
                    "DELETE" -> delete()
                    else -> method(httpMethod, (body ?: "{}").toRequestBody(JSON_MEDIA))
                }
            }
            .build()

        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw ApiException("NETWORK", e.message ?: "无法连接服务器")
        }

        response.use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val error = runCatching { json.decodeFromString(ErrorDto.serializer(), text) }.getOrNull()
                throw ApiException(
                    code = error?.code ?: "HTTP_${resp.code}",
                    message = error?.error ?: "请求失败（HTTP ${resp.code}）",
                    fields = error?.fields.orEmpty(),
                )
            }
            if (text.isBlank()) throw ApiException("BAD_RESPONSE", "服务器返回了空响应")
            runCatching { json.parseToJsonElement(text) }
                .getOrElse { throw ApiException("BAD_RESPONSE", "服务器返回的不是 JSON") }
        }
    }

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
