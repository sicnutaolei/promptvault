package xyz.promptvault.app.data

import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * 服务器管理与 v1 数据读取的统一入口。
 * 提示词本身不落地：列表/详情都实时从当前服务器取，切换服务器即换数据源。
 */
class PromptRepository(
    private val serverStore: ServerStore,
    private val api: RemoteApi,
) {

    val servers: Flow<List<ServerProfile>> = serverStore.servers
    val activeServer: Flow<ServerProfile?> = serverStore.activeServer

    /** 添加前先探测 /api/v1/meta，能解析出版本号才收下这台服务器。 */
    suspend fun addServer(rawUrl: String, displayName: String? = null): ServerProfile {
        val baseUrl = ServerUrls.normalize(rawUrl)
            ?: throw ApiException("BAD_URL", "请输入有效的服务器地址，例如 https://promptvault.example.com")
        val existing = serverStore.current().servers.firstOrNull { it.baseUrl.equals(baseUrl, true) }
        val meta = try {
            api.fetchMeta(baseUrl)
        } catch (e: ApiException) {
            if (e.code == "NETWORK") throw ApiException(e.code, "无法连接该地址：${e.message}")
            throw e
        }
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
        )
        serverStore.upsert(profile, makeActive = true)
        return profile
    }

    suspend fun refreshMeta(id: String) {
        val server = serverStore.current().servers.firstOrNull { it.id == id } ?: return
        val meta = runCatching { api.fetchMeta(server.baseUrl) }.getOrNull() ?: return
        serverStore.update(id) {
            it.copy(
                apiVersion = meta.apiVersion,
                features = meta.features,
                name = if (it.name.isBlank()) meta.name else it.name,
            )
        }
    }

    suspend fun removeServer(id: String) {
        serverStore.remove(id)
    }

    suspend fun setActive(id: String) {
        serverStore.setActive(id)
    }

    suspend fun login(serverId: String, username: String, password: String): ServerProfile {
        val server = serverStore.current().servers.firstOrNull { it.id == serverId }
            ?: throw ApiException("NO_SERVER", "服务器已不存在")
        val token = api.requestToken(server.baseUrl, username.trim(), password)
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
            it.copy(token = null, username = null, expiresAt = null, expiresAtMillis = null)
        }
    }

    /** 取当前服务器；没有就抛出可读错误，UI 据此引导去添加服务器。 */
    private suspend fun requireActive(): ServerProfile =
        serverStore.current().let { state ->
            state.servers.firstOrNull { it.id == state.activeId }
                ?: throw ApiException("NO_SERVER", "还没有选择服务器")
        }

    suspend fun feed(query: String, tag: String?, cursor: String?, limit: Int = 24): FeedPage =
        api.feed(requireActive(), query, tag, cursor, limit)

    suspend fun detail(id: Long): PromptDetail = api.detail(requireActive(), id)

    suspend fun tags(): List<TagCount> = api.tags(requireActive())

    suspend fun promptPageUrl(id: Long): String {
        val server = requireActive()
        return ServerUrls.promptPage(server.baseUrl, id)
    }

    /** 写操作必须登录：匿名只能读。 */
    private suspend fun requireWritable(): ServerProfile {
        val server = requireActive()
        if (!server.hasValidToken) throw ApiException("UNAUTHORIZED", "请先在服务器页面登录，登录后才能编辑")
        return server
    }

    suspend fun createPrompt(draft: PromptDraft): Long = api.createPrompt(requireWritable(), draft.toRequest())

    suspend fun updatePrompt(id: Long, draft: PromptDraft) {
        api.updatePrompt(requireWritable(), id, draft.toRequest())
    }

    suspend fun deletePrompt(id: Long) {
        api.deletePrompt(requireWritable(), id)
    }

    private fun PromptDraft.toRequest(): PromptWriteRequest = PromptWriteRequest(
        title = title.trim(),
        positive_prompt = positive,
        type = type,
        negative_prompt = negative.takeIf { it.isNotBlank() },
        model = model,
        sampler = sampler,
        steps = steps,
        cfg_scale = cfgScale,
        seed = seed,
        width = width,
        height = height,
        lora = lora,
        source_url = sourceUrl.trim().takeIf { it.isNotBlank() },
        notes = notes.takeIf { it.isNotBlank() },
        visibility = visibility,
        tags = tags(),
    )
}
