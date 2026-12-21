package xyz.promptvault.app.testutil

import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.setMain
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.CollectionDetail
import xyz.promptvault.app.data.CollectionSummary
import xyz.promptvault.app.data.FeedPage
import xyz.promptvault.app.data.ImageStore
import xyz.promptvault.app.data.LocalDataStoreApi
import xyz.promptvault.app.data.PromptApi
import xyz.promptvault.app.data.PromptDetail
import xyz.promptvault.app.data.PromptImage
import xyz.promptvault.app.data.PromptPatchRequest
import xyz.promptvault.app.data.PromptSummary
import xyz.promptvault.app.data.PromptWriteRequest
import xyz.promptvault.app.data.SavedEditorState
import xyz.promptvault.app.data.ServerMeta
import xyz.promptvault.app.data.ServerProfile
import xyz.promptvault.app.data.ServerSnapshot
import xyz.promptvault.app.data.ServerStoreApi
import xyz.promptvault.app.data.TagCount
import xyz.promptvault.app.data.TokenCipher
import xyz.promptvault.app.data.TokenDto
import xyz.promptvault.app.data.UploadedImage
import xyz.promptvault.app.data.UserDto
import java.io.File
import java.nio.file.Files

/** JVM 单测用的可逆假加密（只验证“密文不含明文 + 可逆”，不代表生产算法）。 */
class FakeTokenCipher(private val prefix: String = "v1:") : TokenCipher {
    var failDecrypt = false
    var encryptCalls = 0
    override fun encrypt(plain: String): String {
        encryptCalls++
        return prefix + plain.reversed()
    }

    override fun decrypt(stored: String): String? {
        if (failDecrypt) return null
        if (!stored.startsWith(prefix)) return null
        return stored.removePrefix(prefix).reversed()
    }
}

class InMemoryServerStore(initial: ServerSnapshot = ServerSnapshot()) : ServerStoreApi {
    private val state = MutableStateFlow(initial)
    private val mutex = Mutex()
    var invalidateCalls = 0

    override val servers: Flow<List<ServerProfile>> = state.map { it.servers }
    override val activeServer: Flow<ServerProfile?> = state.map { s -> s.servers.firstOrNull { it.id == s.activeId } }

    override suspend fun current(): ServerSnapshot = state.value

    override suspend fun upsert(profile: ServerProfile, makeActive: Boolean) {
        mutex.withLock {
            val s = state.value
            val list = s.servers.toMutableList()
            val index = list.indexOfFirst { it.id == profile.id }
            if (index >= 0) list[index] = profile else list += profile
            state.value = s.copy(servers = list, activeId = if (makeActive) profile.id else s.activeId)
        }
    }

    override suspend fun remove(id: String) {
        mutex.withLock {
            val s = state.value
            val list = s.servers.filterNot { it.id == id }
            state.value = ServerSnapshot(list, s.activeId?.takeIf { it != id } ?: list.firstOrNull()?.id)
        }
    }

    override suspend fun setActive(id: String) {
        mutex.withLock {
            val s = state.value
            if (s.servers.any { it.id == id }) state.value = s.copy(activeId = id)
        }
    }

    override suspend fun update(id: String, transform: (ServerProfile) -> ServerProfile) {
        mutex.withLock {
            val s = state.value
            state.value = s.copy(servers = s.servers.map { if (it.id == id) transform(it) else it })
        }
    }

    override suspend fun invalidateTokenIfMatches(id: String, tokenUsed: String?): Boolean = mutex.withLock {
        invalidateCalls++
        if (tokenUsed.isNullOrBlank()) return@withLock false
        val s = state.value
        val target = s.servers.firstOrNull { it.id == id } ?: return@withLock false
        if (target.token != tokenUsed) return@withLock false
        state.value = s.copy(
            servers = s.servers.map {
                if (it.id == id) it.copy(token = null, expiresAt = null, expiresAtMillis = null) else it
            },
        )
        true
    }
}

class InMemoryLocalStore(root: File = Files.createTempDirectory("pv-local").toFile()) : LocalDataStoreApi {
    val drafts = mutableMapOf<String, SavedEditorState>()
    val recents = mutableMapOf<String, MutableStateFlow<List<PromptSummary>>>()
    val clearedServers = mutableListOf<String>()
    val deletedFiles = mutableListOf<String>()
    val deletedDrafts = mutableListOf<Pair<String, String>>()
    private val rootDir = root
    private var counter = 0

    private fun draftMapKey(serverId: String, key: String) = "$serverId|$key"

    override fun draftKey(promptId: Long?): String = promptId?.let { "prompt-$it" } ?: "new"

    override suspend fun loadDraft(serverId: String, key: String): SavedEditorState? =
        drafts[draftMapKey(serverId, key)]

    override suspend fun saveDraft(serverId: String, key: String, state: SavedEditorState) {
        drafts[draftMapKey(serverId, key)] = state.copy(dirty = true)
    }

    override suspend fun deleteDraft(serverId: String, key: String) {
        drafts.remove(draftMapKey(serverId, key))
        deletedDrafts += serverId to key
    }

    private fun recentFlowOf(serverId: String): MutableStateFlow<List<PromptSummary>> =
        recents.getOrPut(serverId) { MutableStateFlow(emptyList()) }

    override fun recentFlow(serverId: String): Flow<List<PromptSummary>> = recentFlowOf(serverId)

    override suspend fun addRecent(serverId: String, item: PromptSummary, limit: Int) {
        val flow = recentFlowOf(serverId)
        flow.value = (listOf(item) + flow.value.filterNot { it.id == item.id }).take(limit)
    }

    override suspend fun clearRecent(serverId: String) {
        recentFlowOf(serverId).value = emptyList()
    }

    override suspend fun clearServer(serverId: String) {
        clearedServers += serverId
        drafts.keys.filter { it.startsWith("$serverId|") }.forEach { drafts.remove(it) }
        recents.remove(serverId)
    }

    override fun deleteLocalFile(path: String?) {
        if (path.isNullOrBlank()) return
        deletedFiles += path
        runCatching { File(path).delete() }
    }

    override fun newUploadFile(serverId: String, suffix: String): File {
        val dir = File(rootDir, "upload_queue/$serverId").apply { mkdirs() }
        return File(dir, "local-${++counter}$suffix")
    }
}

/** 不触碰 Android 框架的图片压缩假实现：返回测试用本地文件，记录删除。 */
class FakeImageStore(private val root: File = Files.createTempDirectory("pv-img").toFile()) : ImageStore {
    val deletedPaths = mutableListOf<String?>()
    var compressError: Exception? = null
    var compressCalls = 0

    override suspend fun compressUri(uri: Uri, serverId: String): File {
        compressError?.let { throw it }
        compressCalls++
        return newPendingFile(serverId).apply { writeBytes(byteArrayOf(1, 2, 3)) }
    }

    override fun newPendingFile(serverId: String): File {
        val dir = File(root, "queue/$serverId").apply { mkdirs() }
        return File(dir, "img-${System.nanoTime()}-${compressCalls}.webp")
    }

    override fun deleteFile(path: String?) {
        deletedPaths += path
        if (path != null) runCatching { File(path).delete() }
    }
}

/** 可配置的假网络层：各接口默认返回合理数据，可由单测替换 handler 或让 handler 抛错。 */
class FakePromptApi : PromptApi {
    var meta = ServerMeta(
        name = "Test Vault",
        apiVersion = "1",
        siteUrl = null,
        features = listOf("promptPatch", "imagePaths", "v1Uploads", "v1Collections"),
        authModes = listOf("bearer"),
        pageSize = 24,
        uploadMaxMb = 10,
    )
    var metaError: ApiException? = null
    val metaCalls = mutableListOf<Pair<String, Boolean>>()

    var token = TokenDto(
        ok = true,
        token = "tok-login",
        tokenType = "Bearer",
        expiresIn = 3600,
        expiresAt = "2030-01-01T00:00:00Z",
        user = UserDto(1, "admin"),
    )
    var tokenError: ApiException? = null
    val tokenCalls = mutableListOf<Triple<String, String, Boolean>>()

    var feedHandler: suspend (ServerProfile, String, String?, String?, Int) -> Pair<List<PromptSummary>, String?> =
        { _, _, _, _, _ -> emptyList<PromptSummary>() to null }
    var detailHandler: suspend (ServerProfile, Long) -> PromptDetail = { _, id -> sampleDetail(id) }
    var tagsHandler: suspend (ServerProfile) -> List<TagCount> = { emptyList() }

    var createHandler: suspend (ServerProfile, PromptWriteRequest) -> PromptDetail = { _, req -> sampleDetail(101, title = req.title) }
    var patchHandler: suspend (ServerProfile, Long, PromptPatchRequest) -> PromptDetail = { _, id, req -> sampleDetail(id, title = req.title ?: "Prompt $id") }
    var deletePromptHandler: suspend (ServerProfile, Long) -> Unit = { _, _ -> }
    var uploadHandler: suspend (ServerProfile, File, String, String, String, (Float) -> Unit) -> UploadedImage =
        { _, file, _, _, role, onProgress ->
            onProgress(0.5f)
            onProgress(1f)
            val base = file.nameWithoutExtension
            UploadedImage(
                role = role,
                filePath = "original/$base.webp",
                thumbPath = "thumb/$base.webp",
                url = "https://srv.test/media/original/$base.webp",
                thumbUrl = "https://srv.test/media/thumb/$base.webp",
            )
        }
    var deleteUploadHandler: suspend (ServerProfile, String, String) -> Unit = { _, _, _ -> }

    var listCollectionsHandler: suspend (ServerProfile) -> List<CollectionSummary> = { emptyList() }
    var collectionDetailHandler: suspend (ServerProfile, Long) -> CollectionDetail = { _, id -> CollectionDetail(sampleCollection(id), emptyList()) }
    var createCollectionHandler: suspend (ServerProfile, String, String?, Boolean) -> CollectionSummary =
        { _, name, desc, isPublic -> sampleCollection(9, name = name, description = desc, isPublic = isPublic) }
    var updateCollectionHandler: suspend (ServerProfile, Long, String, String?, Boolean, String?, String?, Boolean) -> CollectionSummary =
        { _, id, name, desc, isPublic, _, _, _ -> sampleCollection(id, name = name, description = desc, isPublic = isPublic) }
    var deleteCollectionHandler: suspend (ServerProfile, Long) -> Unit = { _, _ -> }
    var addToCollectionHandler: suspend (ServerProfile, Long, Long) -> List<Long> = { _, _, _ -> emptyList() }
    var removeFromCollectionHandler: suspend (ServerProfile, Long, Long) -> List<Long> = { _, _, _ -> emptyList() }
    var setCollectionPromptsHandler: suspend (ServerProfile, Long, List<Long>) -> List<Long> = { _, _, ids -> ids }

    val feedCalls = mutableListOf<Triple<String, String, String?>>()
    val created = mutableListOf<Pair<String, PromptWriteRequest>>()
    val patched = mutableListOf<Triple<String, Long, PromptPatchRequest>>()
    val deletedPrompts = mutableListOf<Pair<String, Long>>()
    val uploadCalls = mutableListOf<Triple<String, String, String>>()
    val deleteUploadCalls = mutableListOf<Triple<String, String, String>>()
    val createdCollections = mutableListOf<Triple<String, String, Boolean>>()
    val updatedCollections = mutableListOf<UpdateCollectionCall>()
    val deletedCollections = mutableListOf<Pair<String, Long>>()
    val addedToCollection = mutableListOf<Triple<String, Long, Long>>()
    val removedFromCollection = mutableListOf<Triple<String, Long, Long>>()

    data class UpdateCollectionCall(
        val serverId: String,
        val id: Long,
        val name: String,
        val description: String?,
        val isPublic: Boolean,
        val coverPath: String?,
        val coverThumbPath: String?,
        val clearCover: Boolean,
    )

    override suspend fun fetchMeta(baseUrl: String, allowInsecureHttp: Boolean): ServerMeta {
        metaCalls += baseUrl to allowInsecureHttp
        metaError?.let { throw it }
        return meta
    }

    override suspend fun requestToken(baseUrl: String, username: String, password: String, allowInsecureHttp: Boolean): TokenDto {
        tokenCalls += Triple(username, password, allowInsecureHttp)
        tokenError?.let { throw it }
        return token
    }

    override suspend fun feed(server: ServerProfile, query: String, tag: String?, cursor: String?, limit: Int): FeedPage {
        feedCalls += Triple(server.id, query, cursor)
        val (items, next) = feedHandler(server, query, tag, cursor, limit)
        return FeedPage(items, next)
    }

    override suspend fun detail(server: ServerProfile, id: Long): PromptDetail = detailHandler(server, id)

    override suspend fun tags(server: ServerProfile): List<TagCount> = tagsHandler(server)

    override suspend fun createPrompt(server: ServerProfile, input: PromptWriteRequest): PromptDetail {
        created += server.id to input
        return createHandler(server, input)
    }

    override suspend fun patchPrompt(server: ServerProfile, id: Long, input: PromptPatchRequest): PromptDetail {
        patched += Triple(server.id, id, input)
        return patchHandler(server, id, input)
    }

    override suspend fun deletePrompt(server: ServerProfile, id: Long) {
        deletedPrompts += server.id to id
        deletePromptHandler(server, id)
    }

    override suspend fun uploadImage(
        server: ServerProfile,
        file: File,
        fileName: String,
        mimeType: String,
        role: String,
        onProgress: (Float) -> Unit,
    ): UploadedImage {
        uploadCalls += Triple(server.id, role, file.name)
        return uploadHandler(server, file, fileName, mimeType, role, onProgress)
    }

    override suspend fun deleteUpload(server: ServerProfile, filePath: String, thumbPath: String) {
        deleteUploadCalls += Triple(server.id, filePath, thumbPath)
        deleteUploadHandler(server, filePath, thumbPath)
    }

    override suspend fun listCollections(server: ServerProfile): List<CollectionSummary> = listCollectionsHandler(server)

    override suspend fun collectionDetail(server: ServerProfile, id: Long): CollectionDetail = collectionDetailHandler(server, id)

    override suspend fun createCollection(server: ServerProfile, name: String, description: String?, isPublic: Boolean): CollectionSummary {
        createdCollections += Triple(name, description.orEmpty(), isPublic)
        return createCollectionHandler(server, name, description, isPublic)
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
        updatedCollections += UpdateCollectionCall(server.id, id, name, description, isPublic, coverPath, coverThumbPath, clearCover)
        return updateCollectionHandler(server, id, name, description, isPublic, coverPath, coverThumbPath, clearCover)
    }

    override suspend fun deleteCollection(server: ServerProfile, id: Long) {
        deletedCollections += server.id to id
        deleteCollectionHandler(server, id)
    }

    override suspend fun addPromptToCollection(server: ServerProfile, collectionId: Long, promptId: Long): List<Long> {
        addedToCollection += Triple(server.id, collectionId, promptId)
        return addToCollectionHandler(server, collectionId, promptId)
    }

    override suspend fun removePromptFromCollection(server: ServerProfile, collectionId: Long, promptId: Long): List<Long> {
        removedFromCollection += Triple(server.id, collectionId, promptId)
        return removeFromCollectionHandler(server, collectionId, promptId)
    }

    override suspend fun setCollectionPrompts(server: ServerProfile, collectionId: Long, promptIds: List<Long>): List<Long> =
        setCollectionPromptsHandler(server, collectionId, promptIds)
}

fun sampleServer(
    id: String,
    baseUrl: String = "https://$id.example.test",
    token: String? = "tok-$id",
    allowInsecureHttp: Boolean = false,
    name: String = "Server $id",
) = ServerProfile(
    id = id,
    baseUrl = baseUrl,
    name = name,
    token = token,
    username = if (token != null) "admin" else null,
    apiVersion = "1",
    allowInsecureHttp = allowInsecureHttp,
)

fun sampleDetail(
    id: Long,
    title: String = "Prompt $id",
    positive: String = "a cat",
    visibility: String = "public",
    images: List<PromptImage> = emptyList(),
) = PromptDetail(
    id = id,
    title = title,
    type = "text2img",
    positive = positive,
    negative = "",
    model = "sd-xl",
    sampler = "euler",
    steps = 28,
    cfgScale = 7.0,
    seed = "42",
    width = 1024,
    height = 1024,
    lora = null,
    sourceUrl = null,
    notes = null,
    visibility = visibility,
    tags = emptyList(),
    updatedAt = "2026-01-01T00:00:00Z",
    images = images,
)

fun sampleCollection(
    id: Long,
    name: String = "Collection $id",
    description: String? = null,
    isPublic: Boolean = true,
    coverUrl: String? = null,
    coverThumbUrl: String? = null,
    promptCount: Int = 0,
) = CollectionSummary(
    id = id,
    name = name,
    slug = "collection-$id",
    description = description,
    isPublic = isPublic,
    coverUrl = coverUrl,
    coverThumbUrl = coverThumbUrl,
    promptCount = promptCount,
)

/** 在 JVM 上把 Dispatchers.Main 替换成测试调度器，并让 runTest 与 ViewModel 共享同一虚拟时钟。 */
fun runVmTest(block: suspend TestScope.() -> Unit) = kotlinx.coroutines.test.runTest {
    Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
    try {
        block()
    } finally {
        Dispatchers.resetMain()
    }
}
