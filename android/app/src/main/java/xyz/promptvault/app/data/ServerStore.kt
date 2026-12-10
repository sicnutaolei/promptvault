package xyz.promptvault.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.serverDataStore by preferencesDataStore(name = "servers")

/**
 * 服务器列表 + 当前选中服务器 + 各自 token 的持久化。
 * 用 DataStore 存一段 JSON（应用私有目录、已关闭云备份），不再引入 Room。
 */
class ServerStore(context: Context) {

    private val dataStore = context.serverDataStore
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private val snapshot: Flow<ServerSnapshot> = dataStore.data
        .catch { error -> if (error is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw error }
        .map { prefs ->
            val raw = prefs[KEY_SNAPSHOT]
            if (raw.isNullOrBlank()) ServerSnapshot()
            else runCatching { json.decodeFromString(ServerSnapshot.serializer(), raw) }
                .getOrDefault(ServerSnapshot())
        }

    val servers: Flow<List<ServerProfile>> = snapshot.map { it.servers }

    val activeServer: Flow<ServerProfile?> = snapshot.map { state ->
        state.servers.firstOrNull { it.id == state.activeId }
    }

    val hasServers: Flow<Boolean> = combine(servers, activeServer) { list, active -> active != null && list.isNotEmpty() }

    suspend fun current(): ServerSnapshot = snapshot.first()

    suspend fun save(state: ServerSnapshot) {
        dataStore.edit { prefs ->
            prefs[KEY_SNAPSHOT] = json.encodeToString(ServerSnapshot.serializer(), state)
        }
    }

    suspend fun upsert(profile: ServerProfile, makeActive: Boolean = true) {
        val state = current()
        val list = state.servers.toMutableList()
        val index = list.indexOfFirst { it.id == profile.id }
        if (index >= 0) list[index] = profile else list += profile
        save(
            state.copy(
                servers = list,
                activeId = if (makeActive) profile.id else state.activeId,
            ),
        )
    }

    suspend fun remove(id: String) {
        val state = current()
        val list = state.servers.filterNot { it.id == id }
        save(
            ServerSnapshot(
                servers = list,
                activeId = state.activeId?.takeIf { id != it } ?: list.firstOrNull()?.id,
            ),
        )
    }

    suspend fun setActive(id: String) {
        val state = current()
        if (state.servers.none { it.id == id }) return
        save(state.copy(activeId = id))
    }

    suspend fun update(id: String, transform: (ServerProfile) -> ServerProfile) {
        val state = current()
        val list = state.servers.map { if (it.id == id) transform(it) else it }
        save(state.copy(servers = list))
    }

    private companion object {
        val KEY_SNAPSHOT = stringPreferencesKey("snapshot")
    }
}
