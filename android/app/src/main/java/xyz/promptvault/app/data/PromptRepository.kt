package xyz.promptvault.app.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.UUID

/**
 * 服务器管理、认证失效处理、v1 读写与本地草稿/最近浏览的统一入口。
 * - 401 只让“本次请求所用 token 仍匹配”的那台服务器失效，并发 401 去重后只发一次认证事件。
 * - 写/图片/收藏夹操作显式带 serverId，避免编辑过程中切换当前服务器导致串服务器提交。
 */
class PromptRepository(
    private val serverStore: ServerStoreApi,
    private val localStore: LocalDataStoreApi,
    private val api: PromptApi,
) {
    val servers: Flow<List<ServerProfile>> = serverStore.servers
    val activeServer: Flow<ServerProfile?> = serverStore.activeServer

    private val _authEvents = MutableSharedFlow<AuthEvent>(extraBufferCapacity = 16)
    val authEvents = _authEvents.asSharedFlow()

    suspend fun currentSnapshot(): ServerSnapshot = serverStore.current()

    suspend fun activeServerProfile(): ServerProfile? =
        serverStore.current().let { state -> state.servers.firstOrNull { it.id == state.activeId } }

    suspend fun serverFor(id: String): ServerProfile? =
        serverStore.current().servers.firstOrNull { it.id == id }

    private suspend fun requireServer(id: String): ServerProfile =
        serverFor(id) ?: throw ApiException("NO_SERVER", "服务器已不存在")

    private suspend fun requireActive(): ServerProfile =
        activeServerProfile() ?: throw ApiException("NO_SERVER", "还没有选择服务器")

    private suspend fun requireWritable(server: ServerProfile) {
        if (!server.isLoggedIn) throw ApiException("UNAUTHORIZED", "请先登录后再操作", httpStatus = 401)
    }

    /**
     * 统一包裹需要认证语义的请求：只要服务端返回 401 且本次请求确实携带了 token，
     * 就只失效该服务器的该 token（写入层原子比较 + 去重），随后原样抛出 401 给调用方展示。
     * 网络错误、5xx、解析失败绝不会走到这里，不会误清登录状态。
     */
    private suspend fun <T> withAuth(server: ServerProfile, block: suspend (ServerProfile) -> T): T {
        return try {
            block(server)
        } catch (e: ApiException) {
            if (e.code == "UNAUTHORIZED" && server.isLoggedIn) {
                val changed = runCatching { serverStore.invalidateTokenIfMatches(server.id, server.token) }.getOrDefault(false)
                if (changed) {
                    _authEvents.emit(AuthEvent(server.id, server.name))
                }
            }
            throw e
        }
    }

    /** 添加前先探测 /api/v1/meta；HTTP 地址必须由用户显式授权，已存在的 HTTP 服务器沿用旧授权。 */
    suspend fun addServer(rawUrl: String, allowInsecureHttp: Boolean = false, displayName: String? = null): ServerProfile {
        val baseUrl = ServerUrls.normalize(rawUrl)
            ?: throw ApiException("BAD_URL", "请输入有效的服务器地址，例如 https://promptvault.example.com")
        val existing = serverStore.current().servers.firstOrNull { it.baseUrl.equals(baseUrl, true) }
        val isHttp = baseUrl.startsWith("http://", ignoreCase = true)
        val effectiveAllow = isHttp && (allowInsecureHttp || existing?.allowInsecureHttp == true)
        if (isHttp && !effectiveAllow) {
            throw ApiException("CLEARTEXT_BLOCKED", "该地址使用未加密的 HTTP，请先确认允许明文连接，或改用 HTTPS")
        }
        val meta = api.fetchMeta(baseUrl, effectiveAllow)
        val profile = ServerProfile(
            id = existing?.id ?: UUID.randomUUID().toString(),
            baseUrl = baseUrl,
            name = displayName?.trim()?.takeIf { it.isNotBlank() } ?: meta.name,
            token = existing?.token,
            username = existing?.username,
            expiresAt = existing?.expiresAt,
            expiresAtMillis = existing?.expiresAtMillis,
            apiVersion = meta.apiVersion,
            features = meta.features,
            allowInsecureHttp = effectiveAllow,
        )
        serverStore.upsert(profile, makeActive = true)
        return profile
    }

    /** 连接测试：只读 /meta，不改变登录态；同时把能力信息（名称/版本/features）同步到本机记录。 */
    suspend fun testConnection(serverId: String): ServerMeta {
        val server = requireServer(serverId)
        val meta = api.fetchMeta(server.baseUrl, server.allowInsecureHttp)
        runCatching {
            serverStore.update(serverId) {
                it.copy(
                    apiVersion = meta.apiVersion,
                    features = meta.features,
                    name = if (it.name.isBlank()) meta.name else it.name,
                )
            }
        }
        return meta
    }

    suspend fun refreshMeta(id: String) {
        val server = serverFor(id) ?: return
        val meta = runCatching { api.fetchMeta(server.baseUrl, server.allowInsecureHttp) }.getOrNull() ?: return
        runCatching {
            serverStore.update(id) {
                it.copy(apiVersion = meta.apiVersion, features = meta.features, name = if (it.name.isBlank()) meta.name else it.name)
            }
        }
    }

    /** 移除本机服务器配置，并明确清理它的本地草稿、最近浏览与待上传临时文件；不影响服务器数据。 */
    suspend fun removeServer(id: String) {
        serverStore.remove(id)
        runCatching { localStore.clearServer(id) }
    }

    suspend fun setActive(id: String) {
        serverStore.setActive(id)
    }

    suspend fun login(serverId: String, username: String, password: String): ServerProfile {
        val server = requireServer(serverId)
        val token = api.requestToken(server.baseUrl, username.trim(), password, server.allowInsecureHttp)
        val expiresAtMillis = token.expiresIn?.let { System.currentTimeMillis() + it * 1000 }
        val updated = server.copy(
            token = token.token,
            username = token.user?.username?.takeIf { it.isNotBlank() } ?: username.trim(),
            expiresAt = token.expiresAt,
            expiresAtMillis = expiresAtMillis,
        )
        serverStore.update(serverId) { updated }
        return updated
    }

    suspend fun logout(serverId: String) {
        serverStore.update(serverId) {
            it.copy(token = null, expiresAt = null, expiresAtMillis = null)
        }
    }

    // ---------- 读取 ----------

    suspend fun feedFor(serverId: String, query: String, tag: String?, cursor: String?, limit: Int = 24): FeedPage {
        val server = requireServer(serverId)
        return withAuth(server) { api.feed(it, query, tag, cursor, limit) }
    }

    suspend fun feed(query: String, tag: String?, cursor: String?, limit: Int = 24): FeedPage {
        val server = requireActive()
        return withAuth(server) { api.feed(it, query, tag, cursor, limit) }
    }

    suspend fun detailFor(serverId: String, id: Long): PromptDetail {
        val server = requireServer(serverId)
        return withAuth(server) { api.detail(it, id) }
    }

    suspend fun detail(id: Long): PromptDetail {
        val server = requireActive()
        return withAuth(server) { api.detail(it, id) }
    }

    suspend fun tagsFor(serverId: String): List<TagCount> {
        val server = requireServer(serverId)
        return withAuth(server) { api.tags(it) }
    }

    suspend fun tags(): List<TagCount> = tagsFor(requireActive().id)

    suspend fun promptPageUrlFor(serverId: String, id: Long): String =
        ServerUrls.promptPage(requireServer(serverId).baseUrl, id)

    // ---------- 写入 ----------

    private fun EditableImage.toWriteDto(): ImageWriteDto {
        val fp = filePath?.takeIf { it.isNotBlank() }
            ?: throw ApiException("VALIDATION_ERROR", "该图片缺少服务端文件引用，请移除后重试")
        val tp = thumbPath?.takeIf { it.isNotBlank() }
            ?: throw ApiException("VALIDATION_ERROR", "该图片缺少服务端缩略图引用，请移除后重试")
        return ImageWriteDto(role = role, filePath = fp, thumbPath = tp)
    }

    suspend fun createPrompt(serverId: String, draft: PromptDraft, images: List<EditableImage>): PromptDetail {
        val server = requireServer(serverId)
        requireWritable(server)
        val input = PromptWriteRequest(
            title = draft.title.trim(),
            positive_prompt = draft.positive,
            type = draft.type,
            negative_prompt = draft.negative.takeIf { it.isNotBlank() },
            source_url = draft.sourceUrl.trim().takeIf { it.isNotBlank() },
            notes = draft.notes.takeIf { it.isNotBlank() },
            visibility = draft.visibility,
            tags = draft.tags(),
            images = images.map { it.toWriteDto() },
        )
        return withAuth(server) { api.createPrompt(it, input) }
    }

    /**
     * 局部更新：只提交本表单可编辑的字段，服务端保留 model/sampler/steps/seed 等旧字段；
     * images 为 null 表示不改图片，非 null（含空列表或改动后的列表）才重写图片关联。
     */
    suspend fun updatePrompt(serverId: String, id: Long, draft: PromptDraft, images: List<EditableImage>?): PromptDetail {
        val server = requireServer(serverId)
        requireWritable(server)
        val input = PromptPatchRequest(
            title = draft.title.trim(),
            positive_prompt = draft.positive,
            type = draft.type,
            negative_prompt = draft.negative,
            source_url = draft.sourceUrl.trim(),
            notes = draft.notes,
            visibility = draft.visibility,
            tags = draft.tags(),
            images = images?.map { it.toWriteDto() },
        )
        return withAuth(server) { api.patchPrompt(it, id, input) }
    }

    suspend fun deletePrompt(serverId: String, id: Long) {
        val server = requireServer(serverId)
        requireWritable(server)
        withAuth(server) { api.deletePrompt(it, id) }
    }

    // ---------- 图片 ----------

    suspend fun uploadImage(serverId: String, file: java.io.File, role: String, onProgress: (Float) -> Unit): UploadedImage {
        val server = requireServer(serverId)
        requireWritable(server)
        return withAuth(server) {
            api.uploadImage(it, file, file.name, "image/webp", role, onProgress)
        }
    }

    suspend fun deleteUpload(serverId: String, filePath: String, thumbPath: String) {
        val server = requireServer(serverId)
        requireWritable(server)
        withAuth(server) { api.deleteUpload(it, filePath, thumbPath) }
    }

    // ---------- 收藏夹 ----------

    suspend fun collections(serverId: String): List<CollectionSummary> {
        val server = requireServer(serverId)
        requireWritable(server)
        return withAuth(server) { api.listCollections(it) }
    }

    suspend fun collectionDetail(serverId: String, collectionId: Long): CollectionDetail {
        val server = requireServer(serverId)
        requireWritable(server)
        return withAuth(server) { api.collectionDetail(it, collectionId) }
    }

    suspend fun createCollection(serverId: String, name: String, description: String?, isPublic: Boolean): CollectionSummary {
        val server = requireServer(serverId)
        requireWritable(server)
        return withAuth(server) { api.createCollection(it, name.trim(), description?.trim()?.takeIf { d -> d.isNotEmpty() }, isPublic) }
    }

    suspend fun updateCollection(
        serverId: String,
        collectionId: Long,
        name: String,
        description: String?,
        isPublic: Boolean,
        coverPath: String? = null,
        coverThumbPath: String? = null,
        clearCover: Boolean = false,
    ): CollectionSummary {
        val server = requireServer(serverId)
        requireWritable(server)
        return withAuth(server) {
            api.updateCollection(it, collectionId, name.trim(), description?.trim(), isPublic, coverPath, coverThumbPath, clearCover)
        }
    }

    suspend fun deleteCollection(serverId: String, collectionId: Long) {
        val server = requireServer(serverId)
        requireWritable(server)
        withAuth(server) { api.deleteCollection(it, collectionId) }
    }

    suspend fun addPromptToCollection(serverId: String, collectionId: Long, promptId: Long): List<Long> {
        val server = requireServer(serverId)
        requireWritable(server)
        return withAuth(server) { api.addPromptToCollection(it, collectionId, promptId) }
    }

    suspend fun removePromptFromCollection(serverId: String, collectionId: Long, promptId: Long): List<Long> {
        val server = requireServer(serverId)
        requireWritable(server)
        return withAuth(server) { api.removePromptFromCollection(it, collectionId, promptId) }
    }

    // ---------- 本地草稿 / 最近浏览 ----------

    fun recentFlow(serverId: String): Flow<List<PromptSummary>> = localStore.recentFlow(serverId)

    suspend fun addRecent(serverId: String, detail: PromptDetail) {
        val thumb = detail.images
            .sortedWith(compareBy({ roleRank(it.role) }, { it.sortOrder }))
            .firstOrNull()
            ?.let { it.thumbUrl ?: it.url }
        runCatching {
            localStore.addRecent(
                serverId,
                PromptSummary(
                    id = detail.id,
                    title = detail.title,
                    tags = detail.tags,
                    thumbUrl = thumb,
                    updatedAt = detail.updatedAt,
                ),
            )
        }
    }

    private fun roleRank(role: String): Int = when (role) {
        ImageRoles.EXAMPLE -> 0
        ImageRoles.GENERATED -> 1
        else -> 2
    }

    suspend fun loadDraft(serverId: String, key: String): SavedEditorState? = localStore.loadDraft(serverId, key)

    suspend fun saveDraft(serverId: String, key: String, state: SavedEditorState) {
        localStore.saveDraft(serverId, key, state)
    }

    suspend fun deleteDraft(serverId: String, key: String) {
        localStore.deleteDraft(serverId, key)
    }

    suspend fun clearRecent(serverId: String) {
        localStore.clearRecent(serverId)
    }

    fun draftKey(promptId: Long?): String = localStore.draftKey(promptId)
}
