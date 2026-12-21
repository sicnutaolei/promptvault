package xyz.promptvault.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.serverDataStore by preferencesDataStore(name = "servers")

/** 服务器快照存储抽象：生产实现为 [ServerStore]，JVM 单测可替换为内存实现。 */
interface ServerStoreApi {
    val servers: Flow<List<ServerProfile>>
    val activeServer: Flow<ServerProfile?>
    suspend fun current(): ServerSnapshot
    suspend fun upsert(profile: ServerProfile, makeActive: Boolean = true)
    suspend fun remove(id: String)
    suspend fun setActive(id: String)
    suspend fun update(id: String, transform: (ServerProfile) -> ServerProfile)
    suspend fun invalidateTokenIfMatches(id: String, tokenUsed: String?): Boolean
}

/**
 * 服务器列表 + 当前选中服务器 + 各自 token 的持久化。
 * 沿用原有 DataStore 文件与 `snapshot` Key；token 在写入前由 [ServerSnapshotCodec] 用 Keystore 加密，
 * 旧版明文 token 在首次启动/首次写入时迁移为密文。所有读改写经 Mutex 串行化，避免并发丢更新。
 */
class ServerStore(
    context: Context,
    cipher: TokenCipher = AndroidKeystoreTokenCipher(),
) : ServerStoreApi {
    private val dataStore = context.serverDataStore
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    private val codec = ServerSnapshotCodec(json, cipher)
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val snapshot: Flow<ServerSnapshot> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs ->
            val raw = prefs[KEY_SNAPSHOT]
            runCatching { codec.decode(raw).snapshot }.getOrDefault(ServerSnapshot())
        }

    override val servers: Flow<List<ServerProfile>> = snapshot.map { it.servers }

    override val activeServer: Flow<ServerProfile?> = snapshot.map { state ->
        state.servers.firstOrNull { it.id == state.activeId }
    }

    val hasServers: Flow<Boolean> = combine(servers, activeServer) { list, active -> active != null && list.isNotEmpty() }

    init {
        scope.launch { migrateIfNeeded() }
    }

    override suspend fun current(): ServerSnapshot = snapshot.first()

    suspend fun save(state: ServerSnapshot) {
        mutex.withLock { writeLocked(state) }
    }

    private suspend fun writeLocked(state: ServerSnapshot) {
        try {
            val encoded = codec.encode(state)
            dataStore.edit { prefs -> prefs[KEY_SNAPSHOT] = encoded }
        } catch (e: Exception) {
            // 写失败时不要留下“看起来成功”的内存状态；调用方据此提示登录凭证保存失败。
            throw ApiException("TOKEN_STORAGE", "无法安全保存本机数据，请重试")
        }
    }

    override suspend fun upsert(profile: ServerProfile, makeActive: Boolean) {
        mutex.withLock {
            val state = current()
            val list = state.servers.toMutableList()
            val index = list.indexOfFirst { it.id == profile.id }
            if (index >= 0) list[index] = profile else list += profile
            writeLocked(
                state.copy(
                    servers = list,
                    activeId = if (makeActive) profile.id else state.activeId,
                ),
            )
        }
    }

    override suspend fun remove(id: String) {
        mutex.withLock {
            val state = current()
            val list = state.servers.filterNot { it.id == id }
            writeLocked(
                ServerSnapshot(
                    servers = list,
                    activeId = state.activeId?.takeIf { id != it } ?: list.firstOrNull()?.id,
                ),
            )
        }
    }

    override suspend fun setActive(id: String) {
        mutex.withLock {
            val state = current()
            if (state.servers.none { it.id == id }) return@withLock
            writeLocked(state.copy(activeId = id))
        }
    }

    override suspend fun update(id: String, transform: (ServerProfile) -> ServerProfile) {
        mutex.withLock {
            val state = current()
            val list = state.servers.map { if (it.id == id) transform(it) else it }
            writeLocked(state.copy(servers = list))
        }
    }

    /**
     * 仅当该服务器当前保存的 token 仍等于 [tokenUsed] 时清空它。
     * 用于并发 401 去重：同一旧 token 的多个失败请求只有第一个真正改动并触发上层事件。
     * 返回是否发生了变更。
     */
    override suspend fun invalidateTokenIfMatches(id: String, tokenUsed: String?): Boolean = mutex.withLock {
        if (tokenUsed.isNullOrBlank()) return@withLock false
        val state = current()
        val target = state.servers.firstOrNull { it.id == id } ?: return@withLock false
        if (target.token != tokenUsed) return@withLock false
        val list = state.servers.map {
            if (it.id == id) it.copy(token = null, expiresAt = null, expiresAtMillis = null) else it
        }
        writeLocked(state.copy(servers = list))
        true
    }

    /** 启动迁移：明文 token -> 密文；旧 http 服务器补 allowInsecureHttp；解密失败清 token。 */
    private suspend fun migrateIfNeeded() {
        mutex.withLock {
            val prefs = try { dataStore.data.first() } catch (e: IOException) { return }
            val raw = prefs[KEY_SNAPSHOT] ?: return
            val decoded = runCatching { codec.decode(raw) }.getOrNull() ?: return
            if (!decoded.needsMigration) return

            val encoded = runCatching { codec.encode(decoded.snapshot) }.getOrNull()
            if (encoded != null) {
                runCatching { dataStore.edit { it[KEY_SNAPSHOT] = encoded } }
                return
            }
            // 加密密钥不可用：不保留明文，去掉全部 token 后写回（用户重新登录即可）。
            val stripped = decoded.snapshot.copy(servers = decoded.snapshot.servers.map {
                it.copy(token = null, expiresAt = null, expiresAtMillis = null)
            })
            val fallback = runCatching { codec.encode(stripped) }.getOrNull() ?: return
            runCatching { dataStore.edit { it[KEY_SNAPSHOT] = fallback } }
        }
    }

    private companion object {
        val KEY_SNAPSHOT = stringPreferencesKey("snapshot")
    }
}
