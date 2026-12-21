package xyz.promptvault.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

private val Context.localDataStore by preferencesDataStore(name = "local_data")

/** 本地数据抽象：生产实现为 [LocalDataStore]，JVM 单测可替换为内存实现。 */
interface LocalDataStoreApi {
    fun draftKey(promptId: Long?): String
    suspend fun loadDraft(serverId: String, key: String): SavedEditorState?
    suspend fun saveDraft(serverId: String, key: String, state: SavedEditorState)
    suspend fun deleteDraft(serverId: String, key: String)
    fun recentFlow(serverId: String): Flow<List<PromptSummary>>
    suspend fun addRecent(serverId: String, item: PromptSummary, limit: Int = 30)
    suspend fun clearRecent(serverId: String)
    suspend fun clearServer(serverId: String)
    fun deleteLocalFile(path: String?)
    fun newUploadFile(serverId: String, suffix: String = ".webp"): File
}

/**
 * 轻量本地数据：草稿与最近浏览，全部按 serverId 命名空间隔离。
 * 只承载这类小型结构化数据，DataStore 足够，因此不引入 Room。
 */
class LocalDataStore(context: Context) : LocalDataStoreApi {

    private val appContext = context.applicationContext
    private val dataStore = appContext.localDataStore
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    private val recentSerializer = ListSerializer(PromptSummary.serializer())

    override fun draftKey(promptId: Long?): String = promptId?.let { "prompt-$it" } ?: "new"

    private fun draftPrefKey(serverId: String, key: String) = stringPreferencesKey("draft:$serverId:$key")
    private fun recentPrefKey(serverId: String) = stringPreferencesKey("recent:$serverId")

    override suspend fun loadDraft(serverId: String, key: String): SavedEditorState? {
        val prefs = dataStore.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.first()
        val raw = prefs[draftPrefKey(serverId, key)] ?: return null
        return runCatching { json.decodeFromString(SavedEditorState.serializer(), raw) }.getOrNull()
    }

    override suspend fun saveDraft(serverId: String, key: String, state: SavedEditorState) {
        val encoded = json.encodeToString(SavedEditorState.serializer(), state.copy(updatedAt = System.currentTimeMillis(), dirty = true))
        dataStore.edit { prefs -> prefs[draftPrefKey(serverId, key)] = encoded }
    }

    override suspend fun deleteDraft(serverId: String, key: String) {
        dataStore.edit { prefs -> prefs.remove(draftPrefKey(serverId, key)) }
    }

    override fun recentFlow(serverId: String): Flow<List<PromptSummary>> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { prefs -> decodeRecent(prefs[recentPrefKey(serverId)]) }

    override suspend fun addRecent(serverId: String, item: PromptSummary, limit: Int) {
        dataStore.edit { prefs ->
            val current = decodeRecent(prefs[recentPrefKey(serverId)])
            val next = (listOf(item) + current.filterNot { it.id == item.id }).take(limit)
            prefs[recentPrefKey(serverId)] = json.encodeToString(recentSerializer, next)
        }
    }

    override suspend fun clearRecent(serverId: String) {
        dataStore.edit { prefs -> prefs.remove(recentPrefKey(serverId)) }
    }

    /** 上传队列临时目录，按服务器隔离；删除服务器时整目录删除。 */
    fun uploadDir(serverId: String): File = File(File(appContext.filesDir, "upload_queue"), serverId).apply { mkdirs() }

    fun shareInboxDir(): File = File(appContext.filesDir, "share_inbox").apply { mkdirs() }

    override fun newUploadFile(serverId: String, suffix: String): File {
        val dir = uploadDir(serverId)
        return File(dir, "${java.util.UUID.randomUUID()}$suffix")
    }

    fun newShareFile(suffix: String = ".webp"): File =
        File(shareInboxDir(), "${java.util.UUID.randomUUID()}$suffix")

    override fun deleteLocalFile(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
    }

    /**
     * 删除某服务器的全部本地数据：草稿、最近浏览、待上传临时文件。
     * 先收集草稿中引用的临时文件路径，删除记录后再删文件，避免留下孤儿。
     */
    override suspend fun clearServer(serverId: String) {
        val draftPrefix = "draft:$serverId:"
        val files = mutableListOf<String>()
        dataStore.edit { prefs ->
            val draftEntries = prefs.asMap().entries.filter {
                it.key.name.startsWith(draftPrefix) && it.value is String
            }
            for ((key, value) in draftEntries) {
                runCatching { json.decodeFromString(SavedEditorState.serializer(), value as String) }
                    .getOrNull()
                    ?.pending
                    ?.forEach { files += it.localPath }
                @Suppress("UNCHECKED_CAST")
                prefs.remove(key as androidx.datastore.preferences.core.Preferences.Key<String>)
            }
            prefs.remove(recentPrefKey(serverId))
        }
        files.forEach { deleteLocalFile(it) }
        runCatching { File(File(appContext.filesDir, "upload_queue"), serverId).deleteRecursively() }
    }

    private fun decodeRecent(raw: String?): List<PromptSummary> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(recentSerializer, raw) }.getOrDefault(emptyList())
    }
}
