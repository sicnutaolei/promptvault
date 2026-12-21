package xyz.promptvault.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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

    /** 判断两个站点地址是否同源（scheme/host/port），用于 App Links 匹配多服务器，避免被路径大小写绕过。 */
    fun sameOrigin(a: String, b: String): Boolean {
        val ua = a.toHttpUrlOrNull() ?: return false
        val ub = b.toHttpUrlOrNull() ?: return false
        return ua.scheme.equals(ub.scheme, true) && ua.host.equals(ub.host, true) && ua.port == ub.port
    }
}

/** 网络层接口：生产实现是 [RemoteApi]，JVM 单测可注入假实现验证仓库/ViewModel 行为。 */
interface PromptApi {
    suspend fun fetchMeta(baseUrl: String, allowInsecureHttp: Boolean): ServerMeta
    suspend fun requestToken(baseUrl: String, username: String, password: String, allowInsecureHttp: Boolean): TokenDto
    suspend fun feed(server: ServerProfile, query: String, tag: String?, cursor: String?, limit: Int): FeedPage
    suspend fun detail(server: ServerProfile, id: Long): PromptDetail
    suspend fun tags(server: ServerProfile): List<TagCount>
    suspend fun createPrompt(server: ServerProfile, input: PromptWriteRequest): PromptDetail
    suspend fun patchPrompt(server: ServerProfile, id: Long, input: PromptPatchRequest): PromptDetail
    suspend fun deletePrompt(server: ServerProfile, id: Long)
    suspend fun uploadImage(server: ServerProfile, file: File, fileName: String, mimeType: String, role: String, onProgress: (Float) -> Unit): UploadedImage
    suspend fun deleteUpload(server: ServerProfile, filePath: String, thumbPath: String)
    suspend fun listCollections(server: ServerProfile): List<CollectionSummary>
    suspend fun collectionDetail(server: ServerProfile, id: Long): CollectionDetail
    suspend fun createCollection(server: ServerProfile, name: String, description: String?, isPublic: Boolean): CollectionSummary
    suspend fun updateCollection(server: ServerProfile, id: Long, name: String, description: String?, isPublic: Boolean, coverPath: String?, coverThumbPath: String?, clearCover: Boolean): CollectionSummary
    suspend fun deleteCollection(server: ServerProfile, id: Long)
    suspend fun addPromptToCollection(server: ServerProfile, collectionId: Long, promptId: Long): List<Long>
    suspend fun removePromptFromCollection(server: ServerProfile, collectionId: Long, promptId: Long): List<Long>
    suspend fun setCollectionPrompts(server: ServerProfile, collectionId: Long, promptIds: List<Long>): List<Long>
}

/**
 * 轻量 v1 客户端：OkHttp + kotlinx.serialization，手写而不引 Retrofit。
 * 所有方法都是 suspend；错误统一转成 ApiException，细分网络/超时/DNS/TLS/服务端/认证等类别。
 */
class RemoteApi : PromptApi {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    override suspend fun fetchMeta(baseUrl: String, allowInsecureHttp: Boolean): ServerMeta {
        val element = try {
            callJson(baseUrl, "/api/v1/meta", allowInsecureHttp = allowInsecureHttp)
        } catch (e: ApiException) {
            if (e.code == "BAD_RESPONSE" || e.httpStatus == 404 || e.httpStatus == 405) {
                throw ApiException("INCOMPATIBLE", "该地址不是 PromptVault 兼容服务")
            }
            throw e
        }
        val meta = try {
            decode<MetaDto>(element)
        } catch (e: ApiException) {
            throw ApiException("INCOMPATIBLE", "该地址不是 PromptVault 兼容服务（响应结构不匹配）")
        }
        val version = (meta.api?.version as? JsonPrimitive)?.contentOrNull
            ?: throw ApiException("INCOMPATIBLE", "该地址不是 PromptVault 兼容服务（缺少 api.version）")
        val features = meta.features.orEmpty()
            .filterValues { (it as? JsonPrimitive)?.booleanOrNull == true }
            .keys
            .toList()
        return ServerMeta(
            name = meta.site?.name?.takeIf { it.isNotBlank() } ?: baseUrl.substringAfter("://"),
            apiVersion = version,
            siteUrl = meta.site?.url,
            features = features,
            authModes = meta.auth?.modes.orEmpty(),
            pageSize = (meta.limits?.pageSize ?: 24).coerceIn(1, 60),
            uploadMaxMb = (meta.limits?.uploadMaxMb ?: 10).coerceIn(1, 100),
        )
    }

    override suspend fun requestToken(
        baseUrl: String,
        username: String,
        password: String,
        allowInsecureHttp: Boolean,
    ): TokenDto {
        val body = json.encodeToString(TokenRequest.serializer(), TokenRequest(username, password))
        val element = callJson(baseUrl, "/api/v1/auth/token", httpMethod = "POST", body = body, allowInsecureHttp = allowInsecureHttp)
        val token = decode<TokenDto>(element)
        if (token.token.isBlank()) throw ApiException("BAD_RESPONSE", "服务器没有返回登录凭证")
        return token
    }

    override suspend fun feed(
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
        val dto = decode<FeedDto>(callJson(server.baseUrl, "/api/v1/prompts", server = server, params = params))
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

    override suspend fun detail(server: ServerProfile, id: Long): PromptDetail {
        val dto = decode<DetailDto>(callJson(server.baseUrl, "/api/v1/prompts/$id", server = server))
        val prompt = dto.prompt ?: throw ApiException("NOT_FOUND", "提示词不存在", httpStatus = 404)
        return prompt.toDetail(server.baseUrl)
    }

    override suspend fun tags(server: ServerProfile): List<TagCount> {
        val dto = decode<TagsDto>(callJson(server.baseUrl, "/api/v1/tags", server = server))
        return dto.items.map { TagCount(it.name, it.count) }
    }

    override suspend fun createPrompt(server: ServerProfile, input: PromptWriteRequest): PromptDetail {
        val body = json.encodeToString(PromptWriteRequest.serializer(), input)
        val dto = decode<DetailDto>(callJson(server.baseUrl, "/api/v1/prompts", server = server, httpMethod = "POST", body = body))
        val prompt = dto.prompt ?: throw ApiException("BAD_RESPONSE", "服务器没有返回新建的提示词")
        return prompt.toDetail(server.baseUrl)
    }

    override suspend fun patchPrompt(server: ServerProfile, id: Long, input: PromptPatchRequest): PromptDetail {
        val body = json.encodeToString(PromptPatchRequest.serializer(), input)
        val dto = decode<DetailDto>(callJson(server.baseUrl, "/api/v1/prompts/$id", server = server, httpMethod = "PATCH", body = body))
        val prompt = dto.prompt ?: throw ApiException("BAD_RESPONSE", "服务器没有返回更新后的提示词")
        return prompt.toDetail(server.baseUrl)
    }

    override suspend fun deletePrompt(server: ServerProfile, id: Long) {
        val dto = decode<DeleteDto>(callJson(server.baseUrl, "/api/v1/prompts/$id", server = server, httpMethod = "DELETE"))
        if (dto.deletedId == null) throw ApiException("BAD_RESPONSE", "服务器没有确认删除")
    }

    override suspend fun uploadImage(
        server: ServerProfile,
        file: File,
        fileName: String,
        mimeType: String,
        role: String,
        onProgress: (Float) -> Unit,
    ): UploadedImage {
        val url = buildUrl(server.baseUrl, "/api/v1/uploads", emptyMap(), server.allowInsecureHttp)
        val progressBody = ProgressRequestBody(file, mimeType.toMediaType(), onProgress)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("role", role)
            .addFormDataPart("file", fileName, progressBody)
            .build()
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        server.token?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
        val raw = executeCancellable(builder.post(body).build())
        val element = parseSuccess(raw)
        val dto = decode<UploadResponseDto>(element)
        val up = dto.upload ?: throw ApiException("BAD_RESPONSE", "服务器没有返回上传结果")
        val resolvedUrl = ServerUrls.resolve(server.baseUrl, up.url) ?: throw ApiException("BAD_RESPONSE", "上传结果缺少图片地址")
        val resolvedThumb = ServerUrls.resolve(server.baseUrl, up.thumbUrl) ?: resolvedUrl
        onProgress(1f)
        return UploadedImage(
            role = up.role.ifBlank { role },
            filePath = up.filePath,
            thumbPath = up.thumbPath,
            url = resolvedUrl,
            thumbUrl = resolvedThumb,
        )
    }

    override suspend fun deleteUpload(server: ServerProfile, filePath: String, thumbPath: String) {
        val body = buildJsonObject {
            put("filePath", filePath)
            put("thumbPath", thumbPath)
        }.toString()
        val dto = decode<DeleteUploadDto>(callJson(server.baseUrl, "/api/v1/uploads", server = server, httpMethod = "DELETE", body = body))
        if (dto.deleted != true) throw ApiException("BAD_RESPONSE", "服务器没有确认删除图片")
    }

    override suspend fun listCollections(server: ServerProfile): List<CollectionSummary> {
        val dto = decode<CollectionListDto>(callJson(server.baseUrl, "/api/v1/collections", server = server))
        return dto.items.map { it.toModel(server.baseUrl) }
    }

    override suspend fun collectionDetail(server: ServerProfile, id: Long): CollectionDetail {
        val dto = decode<CollectionDetailDto>(callJson(server.baseUrl, "/api/v1/collections/$id", server = server))
        val collection = dto.collection?.toModel(server.baseUrl) ?: throw ApiException("NOT_FOUND", "收藏夹不存在", httpStatus = 404)
        return CollectionDetail(collection = collection, promptIds = dto.promptIds)
    }

    override suspend fun createCollection(server: ServerProfile, name: String, description: String?, isPublic: Boolean): CollectionSummary {
        val body = buildJsonObject {
            put("name", name)
            if (!description.isNullOrBlank()) put("description", description)
            put("is_public", isPublic)
        }.toString()
        val dto = decode<CollectionDetailDto>(callJson(server.baseUrl, "/api/v1/collections", server = server, httpMethod = "POST", body = body))
        val collection = dto.collection ?: throw ApiException("BAD_RESPONSE", "服务器没有返回新建的收藏夹")
        return collection.toModel(server.baseUrl)
    }

    override suspend fun updateCollection(
        server: ServerProfile,
        id: Long,
        name: String,
        description: String?,
        isPublic: Boolean,
        coverPath: String?,
        coverThumbPath: String?,
        clearCover: Boolean,
    ): CollectionSummary {
        val body = buildJsonObject {
            put("name", name)
            put("description", description ?: "")
            put("is_public", isPublic)
            if (clearCover) {
                put("cover_path", JsonNull)
                put("cover_thumb_path", JsonNull)
            } else if (coverPath != null && coverThumbPath != null) {
                put("cover_path", coverPath)
                put("cover_thumb_path", coverThumbPath)
            }
        }.toString()
        val dto = decode<CollectionDetailDto>(callJson(server.baseUrl, "/api/v1/collections/$id", server = server, httpMethod = "PATCH", body = body))
        val collection = dto.collection ?: throw ApiException("BAD_RESPONSE", "服务器没有返回更新后的收藏夹")
        return collection.toModel(server.baseUrl)
    }

    override suspend fun deleteCollection(server: ServerProfile, id: Long) {
        val dto = decode<DeleteDto>(callJson(server.baseUrl, "/api/v1/collections/$id", server = server, httpMethod = "DELETE"))
        if (dto.deletedId == null) throw ApiException("BAD_RESPONSE", "服务器没有确认删除收藏夹")
    }

    override suspend fun addPromptToCollection(server: ServerProfile, collectionId: Long, promptId: Long): List<Long> {
        val body = buildJsonObject { put("promptId", promptId) }.toString()
        val dto = decode<PromptIdsDto>(callJson(server.baseUrl, "/api/v1/collections/$collectionId/prompts", server = server, httpMethod = "POST", body = body))
        return dto.promptIds
    }

    override suspend fun removePromptFromCollection(server: ServerProfile, collectionId: Long, promptId: Long): List<Long> {
        val dto = decode<PromptIdsDto>(callJson(server.baseUrl, "/api/v1/collections/$collectionId/prompts/$promptId", server = server, httpMethod = "DELETE"))
        return dto.promptIds
    }

    override suspend fun setCollectionPrompts(server: ServerProfile, collectionId: Long, promptIds: List<Long>): List<Long> {
        val body = buildJsonObject {
            put("promptIds", JsonArray(promptIds.map { JsonPrimitive(it) }))
        }.toString()
        val dto = decode<PromptIdsDto>(callJson(server.baseUrl, "/api/v1/collections/$collectionId/prompts", server = server, httpMethod = "PUT", body = body))
        return dto.promptIds
    }

    private fun PromptDto.toDetail(baseUrl: String): PromptDetail = PromptDetail(
        id = id,
        title = title.ifBlank { "未命名" },
        type = type,
        positive = positivePrompt,
        negative = negativePrompt.orEmpty(),
        model = model,
        sampler = sampler,
        steps = steps,
        cfgScale = cfgScale,
        seed = seed,
        width = width,
        height = height,
        lora = lora,
        sourceUrl = sourceUrl,
        notes = notes,
        visibility = visibility,
        tags = tags,
        updatedAt = updatedAt,
        images = images
            .sortedBy { it.sortOrder }
            .mapNotNull { image ->
                val url = ServerUrls.resolve(baseUrl, image.url) ?: return@mapNotNull null
                PromptImage(
                    id = image.id,
                    url = url,
                    thumbUrl = ServerUrls.resolve(baseUrl, image.thumbUrl),
                    filePath = image.filePath,
                    thumbPath = image.thumbPath,
                    role = image.role,
                    sortOrder = image.sortOrder,
                )
            },
    )

    private fun CollectionDto.toModel(baseUrl: String): CollectionSummary = CollectionSummary(
        id = id,
        name = name,
        slug = slug,
        description = description,
        isPublic = isPublic,
        coverPath = coverPath,
        coverThumbPath = coverThumbPath,
        coverUrl = ServerUrls.resolve(baseUrl, coverUrl),
        coverThumbUrl = ServerUrls.resolve(baseUrl, coverThumbUrl),
        promptCount = promptCount,
        sortOrder = sortOrder,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private inline fun <reified T> decode(element: JsonElement): T =
        try {
            json.decodeFromJsonElement(serializer<T>(), element)
        } catch (e: Exception) {
            throw ApiException("BAD_RESPONSE", "服务器响应格式无法识别")
        }

    private fun buildUrl(baseUrl: String, path: String, params: Map<String, String>, allowInsecureHttp: Boolean): HttpUrl {
        val rawUrl = ServerUrls.join(baseUrl, path)
        val parsed = rawUrl.toHttpUrlOrNull() ?: throw ApiException("BAD_URL", "服务器地址无效")
        if (parsed.scheme == "http" && !allowInsecureHttp) {
            throw ApiException("CLEARTEXT_BLOCKED", "该服务器使用未加密的 HTTP 连接，已按安全策略阻止；请在添加服务器时确认允许明文 HTTP")
        }
        val builder = parsed.newBuilder()
        params.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build()
    }

    private suspend fun callJson(
        baseUrl: String,
        path: String,
        server: ServerProfile? = null,
        params: Map<String, String> = emptyMap(),
        httpMethod: String = "GET",
        body: String? = null,
        allowInsecureHttp: Boolean = server?.allowInsecureHttp == true,
    ): JsonElement {
        val url = buildUrl(baseUrl, path, params, allowInsecureHttp)
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        // 关键：只要本地存有 token 就发送，不拿本地过期时间提前降级为匿名；token 真实有效性以服务端 401 为准。
        server?.token?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
        when (httpMethod) {
            "GET" -> builder.get()
            "DELETE" -> if (body != null) builder.delete(body.toRequestBody(JSON_MEDIA)) else builder.delete()
            else -> builder.method(httpMethod, (body ?: "{}").toRequestBody(JSON_MEDIA))
        }
        val raw = executeBlocking(builder.build())
        return parseSuccess(raw)
    }

    private fun parseSuccess(raw: RawResponse): JsonElement {
        if (raw.code !in 200..299) throw toApiException(raw)
        if (raw.text.isBlank()) throw ApiException("BAD_RESPONSE", "服务器返回了空响应", httpStatus = raw.code)
        val element = runCatching { json.parseToJsonElement(raw.text) }
            .getOrElse { throw ApiException("BAD_RESPONSE", "服务器响应格式无法识别", httpStatus = raw.code) }
        // v1 的所有成功响应都是 JSON 对象；lenient 解析会把 "not-json" 当成字符串，必须在这里拦住。
        if (element !is JsonObject) {
            throw ApiException("BAD_RESPONSE", "服务器响应格式无法识别", httpStatus = raw.code)
        }
        return element
    }

    private fun toApiException(raw: RawResponse): ApiException {
        val error = runCatching { json.decodeFromString(ErrorDto.serializer(), raw.text) }.getOrNull()
        val fields = error?.fields.orEmpty()
        val retryAfter = raw.retryAfter?.trim()?.toLongOrNull()
        return when {
            raw.code == 401 -> ApiException("UNAUTHORIZED", error?.error ?: "未登录或登录已失效", fields, 401)
            raw.code == 403 -> ApiException("FORBIDDEN", error?.error ?: "没有权限执行此操作", fields, 403)
            raw.code == 404 -> ApiException("NOT_FOUND", error?.error ?: "资源不存在", fields, 404)
            raw.code == 409 -> ApiException("CONFLICT", error?.error ?: "操作冲突，请刷新后重试", fields, 409)
            raw.code == 413 -> ApiException("PAYLOAD_TOO_LARGE", error?.error ?: "内容过大", fields, 413)
            raw.code == 429 -> ApiException("RATE_LIMITED", error?.error ?: "操作过于频繁，请稍后再试", fields, 429, retryAfter)
            raw.code >= 500 -> ApiException("SERVER_ERROR", "服务器暂时不可用（HTTP ${raw.code}），请稍后重试", httpStatus = raw.code)
            else -> ApiException(error?.code ?: if (raw.code == 400) "VALIDATION_ERROR" else "HTTP_${raw.code}", error?.error ?: "请求失败（HTTP ${raw.code}）", fields, raw.code)
        }
    }

    private suspend fun executeBlocking(request: Request): RawResponse = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { resp ->
                RawResponse(resp.code, resp.body?.string().orEmpty(), resp.header("Retry-After"))
            }
        } catch (e: IOException) {
            throw ErrorMapper.fromNetwork(e)
        }
    }

    private suspend fun executeCancellable(request: Request): RawResponse = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(ErrorMapper.fromNetwork(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val raw = response.use { RawResponse(it.code, it.body?.string().orEmpty(), it.header("Retry-After")) }
                if (cont.isActive) cont.resume(raw)
            }
        })
    }

    private data class RawResponse(val code: Int, val text: String, val retryAfter: String?)

    /** 带进度回调的流式上传体：8KB 缓冲读文件，不把整张图片读进内存。 */
    private class ProgressRequestBody(
        private val file: File,
        private val mediaType: MediaType,
        private val onProgress: (Float) -> Unit,
    ) : RequestBody() {
        override fun contentType(): MediaType = mediaType
        override fun contentLength(): Long = file.length()
        override fun writeTo(sink: BufferedSink) {
            val total = file.length().coerceAtLeast(1L)
            var written = 0L
            var lastPct = -1
            file.inputStream().use { input ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    sink.write(buffer, 0, read)
                    written += read
                    val pct = ((written * 100) / total).toInt().coerceIn(0, 100)
                    if (pct != lastPct) {
                        lastPct = pct
                        onProgress(written.toFloat() / total)
                    }
                }
            }
            if (lastPct < 100) onProgress(1f)
        }
    }

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
