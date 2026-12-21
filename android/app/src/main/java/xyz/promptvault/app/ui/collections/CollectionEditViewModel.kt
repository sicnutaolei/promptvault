package xyz.promptvault.app.ui.collections

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.ErrorMapper
import xyz.promptvault.app.data.ImageRoles
import xyz.promptvault.app.data.ImageStore
import xyz.promptvault.app.data.PromptRepository

data class CollectionEditUiState(
    val loading: Boolean = false,
    val isEdit: Boolean = false,
    val name: String = "",
    val description: String = "",
    val isPublic: Boolean = true,
    /** 服务端原有封面（用于展示与“移除封面”的回退）。 */
    val initialCoverUrl: String? = null,
    val coverUrl: String? = null,
    val coverThumbUrl: String? = null,
    /** 本次会话新上传的封面文件引用（保存时提交）。 */
    val coverPath: String? = null,
    val coverThumbPath: String? = null,
    val coverUploadedLocally: Boolean = false,
    val coverUploading: Boolean = false,
    val coverError: String? = null,
    val coverRemoved: Boolean = false,
    val canWrite: Boolean = false,
    val submitting: Boolean = false,
    val error: String? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
    val notice: String? = null,
    val saved: Boolean = false,
    val savedId: Long? = null,
)

/**
 * 收藏夹创建/编辑：封面通过 v1 上传接口先落成服务端文件，保存收藏夹时再提交引用。
 * 创建接口不接受封面字段，因此新建时不提供封面，创建完成后可在编辑页设置。
 */
class CollectionEditViewModel(
    private val repo: PromptRepository,
    private val imageStore: ImageStore,
    private val serverId: String,
    private val collectionId: Long?,
) : ViewModel() {

    private val _state = MutableStateFlow(
        CollectionEditUiState(loading = collectionId != null, isEdit = collectionId != null),
    )
    val state: StateFlow<CollectionEditUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repo.servers.collect { list ->
                val loggedIn = list.firstOrNull { it.id == serverId }?.isLoggedIn == true
                _state.update { it.copy(canWrite = loggedIn) }
            }
        }
        if (collectionId != null) load(collectionId)
    }

    private fun load(id: Long) {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val collection = repo.collectionDetail(serverId, id).collection
                _state.update {
                    it.copy(
                        loading = false,
                        name = collection.name,
                        description = collection.description.orEmpty(),
                        isPublic = collection.isPublic,
                        initialCoverUrl = collection.coverUrl ?: collection.coverThumbUrl,
                        coverUrl = collection.coverUrl ?: collection.coverThumbUrl,
                        coverThumbUrl = collection.coverThumbUrl,
                        coverPath = null,
                        coverThumbPath = null,
                        coverUploadedLocally = false,
                        coverRemoved = false,
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = ErrorMapper.userMessage(e)) }
            }
        }
    }

    fun retryLoad() {
        collectionId?.let { load(it) }
    }

    fun setName(value: String) {
        _state.update { it.copy(name = value, fieldErrors = it.fieldErrors - "name", error = null) }
    }

    fun setDescription(value: String) {
        _state.update { it.copy(description = value, fieldErrors = it.fieldErrors - "description") }
    }

    fun setPublic(value: Boolean) {
        _state.update { it.copy(isPublic = value) }
    }

    fun consumeNotice() {
        _state.update { it.copy(notice = null) }
    }

    /** 从相册选一张图作为封面：压缩后上传为服务端文件，保存时再绑定到收藏夹。 */
    fun uploadCover(uri: Uri) {
        if (_state.value.coverUploading || _state.value.submitting || !_state.value.isEdit) return
        viewModelScope.launch {
            _state.update { it.copy(coverUploading = true, coverError = null) }
            var compressedPath: String? = null
            try {
                val file = imageStore.compressUri(uri, serverId)
                compressedPath = file.absolutePath
                val uploaded = repo.uploadImage(serverId, file, ImageRoles.EXAMPLE) {}
                // 若上一张新封面尚未保存，顺手清理掉，避免服务端残留未引用文件。
                val old = _state.value
                if (old.coverUploadedLocally && old.coverPath != null && old.coverThumbPath != null &&
                    old.coverPath != uploaded.filePath
                ) {
                    runCatching { repo.deleteUpload(serverId, old.coverPath, old.coverThumbPath) }
                }
                _state.update {
                    it.copy(
                        coverUploading = false,
                        coverUrl = uploaded.url,
                        coverThumbUrl = uploaded.thumbUrl,
                        coverPath = uploaded.filePath,
                        coverThumbPath = uploaded.thumbPath,
                        coverUploadedLocally = true,
                        coverRemoved = false,
                        coverError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(coverUploading = false, coverError = ErrorMapper.userMessage(e)) }
            } finally {
                if (compressedPath != null) imageStore.deleteFile(compressedPath)
            }
        }
    }

    /** 移除封面：新上传的立即尝试清理服务端临时文件并回退到原封面；原封面则标记保存时清除。 */
    fun removeCover() {
        val current = _state.value
        if (current.coverUploading) return
        val newPath = current.coverPath
        val newThumb = current.coverThumbPath
        if (current.coverUploadedLocally && newPath != null && newThumb != null) {
            viewModelScope.launch {
                runCatching { repo.deleteUpload(serverId, newPath, newThumb) }
            }
            val hasInitial = current.initialCoverUrl != null
            _state.update {
                it.copy(
                    coverPath = null,
                    coverThumbPath = null,
                    coverUploadedLocally = false,
                    coverUrl = if (hasInitial) it.initialCoverUrl else null,
                    coverThumbUrl = if (hasInitial) it.initialCoverUrl else null,
                    coverRemoved = false,
                    coverError = null,
                )
            }
            return
        }
        if (current.initialCoverUrl != null) {
            _state.update {
                it.copy(
                    coverUrl = null,
                    coverThumbUrl = null,
                    coverRemoved = true,
                    coverUploadedLocally = false,
                    coverPath = null,
                    coverThumbPath = null,
                    coverError = null,
                )
            }
        }
    }

    /** 用户直接返回放弃编辑时调用：清理本次新上传但尚未保存的封面文件。 */
    fun discard() {
        val current = _state.value
        if (current.coverUploadedLocally && current.coverPath != null && current.coverThumbPath != null) {
            val fp = current.coverPath
            val tp = current.coverThumbPath
            _state.update { it.copy(coverUploadedLocally = false, coverPath = null, coverThumbPath = null) }
            viewModelScope.launch { runCatching { repo.deleteUpload(serverId, fp, tp) } }
        }
    }

    fun save() {
        val current = _state.value
        if (current.submitting || current.saved || current.loading) return
        if (!current.canWrite) {
            _state.update { it.copy(error = "请先登录后再保存") }
            return
        }
        if (current.coverUploading) {
            _state.update { it.copy(error = "封面正在上传，请稍候") }
            return
        }
        val name = current.name.trim()
        val errors = linkedMapOf<String, String>()
        if (name.isEmpty()) errors["name"] = "名称必填"
        else if (name.length > 120) errors["name"] = "名称最多 120 字"
        if (current.description.length > 4000) errors["description"] = "描述最多 4000 字"
        if (errors.isNotEmpty()) {
            _state.update { it.copy(fieldErrors = errors, error = errors.values.first()) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, error = null, fieldErrors = emptyMap(), notice = null) }
            try {
                val result = if (collectionId == null) {
                    repo.createCollection(serverId, name, current.description, current.isPublic)
                } else {
                    val useNewCover = current.coverUploadedLocally && current.coverPath != null && current.coverThumbPath != null
                    repo.updateCollection(
                        serverId = serverId,
                        collectionId = collectionId,
                        name = name,
                        description = current.description,
                        isPublic = current.isPublic,
                        coverPath = if (useNewCover) current.coverPath else null,
                        coverThumbPath = if (useNewCover) current.coverThumbPath else null,
                        clearCover = current.coverRemoved,
                    )
                }
                _state.update {
                    it.copy(submitting = false, saved = true, savedId = result.id, coverUploadedLocally = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update {
                    it.copy(
                        submitting = false,
                        error = ErrorMapper.userMessage(e),
                        fieldErrors = e.fields.mapNotNull { (key, list) -> list.firstOrNull()?.let { key to it } }.toMap(),
                    )
                }
            } catch (e: Exception) {
                _state.update { it.copy(submitting = false, error = ErrorMapper.userMessage(e)) }
            }
        }
    }
}
