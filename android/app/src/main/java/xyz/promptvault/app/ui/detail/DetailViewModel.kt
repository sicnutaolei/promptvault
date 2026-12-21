package xyz.promptvault.app.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.CollectionSummary
import xyz.promptvault.app.data.ErrorMapper
import xyz.promptvault.app.data.PromptDetail
import xyz.promptvault.app.data.PromptRepository

data class DetailUiState(
    val loading: Boolean = true,
    val detail: PromptDetail? = null,
    val pageUrl: String? = null,
    val canWrite: Boolean = false,
    val error: String? = null,
    val pickerVisible: Boolean = false,
    val collections: List<CollectionSummary> = emptyList(),
    val collectionsLoading: Boolean = false,
    val collectionsError: String? = null,
    val addingTo: Long? = null,
    val notice: String? = null,
)

/**
 * 详情页：按固定 serverId 读取，加载成功记一条本地“最近浏览”（按服务器隔离，不存提示词正文）。
 * 收藏夹的可见性/权限完全以服务端返回为准，客户端不推断。
 */
class DetailViewModel(
    private val repo: PromptRepository,
    private val serverId: String,
    private val promptId: Long,
) : ViewModel() {

    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            repo.servers.collect { list ->
                val server = list.firstOrNull { it.id == serverId }
                _state.update { it.copy(canWrite = server?.isLoggedIn == true) }
            }
        }
        load()
    }

    fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val detail = repo.detailFor(serverId, promptId)
                val pageUrl = runCatching { repo.promptPageUrlFor(serverId, promptId) }.getOrNull()
                _state.update { it.copy(loading = false, detail = detail, pageUrl = pageUrl, error = null) }
                repo.addRecent(serverId, detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, error = ErrorMapper.userMessage(e))
                }
            }
        }
    }

    fun openCollectionPicker() {
        if (!_state.value.canWrite) {
            _state.update { it.copy(notice = "请先登录后再使用收藏夹") }
            return
        }
        _state.update { it.copy(pickerVisible = true) }
        loadCollections()
    }

    fun closeCollectionPicker() {
        _state.update { it.copy(pickerVisible = false, addingTo = null, collectionsError = null) }
    }

    fun retryCollections() = loadCollections()

    fun addToCollection(collectionId: Long) {
        if (_state.value.addingTo != null) return
        viewModelScope.launch {
            _state.update { it.copy(addingTo = collectionId, collectionsError = null) }
            try {
                repo.addPromptToCollection(serverId, collectionId, promptId)
                val name = _state.value.collections.firstOrNull { it.id == collectionId }?.name ?: "收藏夹"
                _state.update {
                    it.copy(
                        addingTo = null,
                        notice = "已加入「$name」",
                        collections = it.collections.map { c ->
                            if (c.id == collectionId) c.copy(promptCount = c.promptCount) else c
                        },
                    )
                }
                // 计数以服务端为准，重新拉一次列表。
                loadCollections(silent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(addingTo = null, collectionsError = ErrorMapper.userMessage(e))
                }
            }
        }
    }

    fun consumeNotice() {
        _state.update { it.copy(notice = null) }
    }

    private fun loadCollections(silent: Boolean = false) = launchCollections(silent)

    private fun launchCollections(silent: Boolean) {
        if (!silent) {
            _state.update { it.copy(collectionsLoading = true, collectionsError = null) }
        }
        viewModelScope.launch {
            try {
                val list = repo.collections(serverId)
                _state.update {
                    it.copy(collections = list, collectionsLoading = false, collectionsError = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(collectionsLoading = false, collectionsError = ErrorMapper.userMessage(e))
                }
            }
        }
    }
}
