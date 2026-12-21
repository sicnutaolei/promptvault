package xyz.promptvault.app.ui.collections

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.CollectionSummary
import xyz.promptvault.app.data.ErrorMapper
import xyz.promptvault.app.data.PromptDetail
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.PromptSummary
import xyz.promptvault.app.data.toSummary

data class CollectionDetailUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val collection: CollectionSummary? = null,
    val promptIds: List<Long> = emptyList(),
    val prompts: List<PromptSummary> = emptyList(),
    val loadingPrompts: Boolean = false,
    val canWrite: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val removingPromptId: Long? = null,
    val deleting: Boolean = false,
    val deleted: Boolean = false,
    val pickerVisible: Boolean = false,
    val searchQuery: String = "",
    val searching: Boolean = false,
    val searchResults: List<PromptSummary> = emptyList(),
    val searchError: String? = null,
    val addingPromptId: Long? = null,
)

/**
 * 收藏夹详情：成员与封面都以服务端为准；移出只解除关联，不会删除提示词本身。
 * 提示词摘要通过 v1 详情接口逐条获取（收藏夹详情接口只返回 promptIds）。
 */
class CollectionDetailViewModel(
    private val repo: PromptRepository,
    private val serverId: String,
    private val collectionId: Long,
) : ViewModel() {

    private val _state = MutableStateFlow(CollectionDetailUiState())
    val state: StateFlow<CollectionDetailUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            repo.servers.collect { list ->
                val loggedIn = list.firstOrNull { it.id == serverId }?.isLoggedIn == true
                val was = _state.value.canWrite
                _state.update { it.copy(canWrite = loggedIn) }
                if (loggedIn && !was && _state.value.collection == null) load()
            }
        }
    }

    fun load(fromRefresh: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update {
                if (fromRefresh) it.copy(refreshing = true, error = null)
                else it.copy(loading = it.collection == null, error = null)
            }
            try {
                val detail = repo.collectionDetail(serverId, collectionId)
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        collection = detail.collection,
                        promptIds = detail.promptIds,
                        error = null,
                    )
                }
                loadPrompts(detail.promptIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, refreshing = false, error = ErrorMapper.userMessage(e))
                }
            }
        }
    }

    private fun loadPrompts(ids: List<Long>) {
        if (ids.isEmpty()) {
            _state.update { it.copy(prompts = emptyList(), loadingPrompts = false) }
            return
        }
        _state.update { it.copy(loadingPrompts = true) }
        viewModelScope.launch {
            val details: List<PromptDetail?> = ids.map { id ->
                runCatching { repo.detailFor(serverId, id) }.getOrNull()
            }
            val summaries = details.mapNotNull { it?.toSummary() }
            _state.update { current ->
                if (current.promptIds != ids) current
                else current.copy(prompts = summaries, loadingPrompts = false)
            }
        }
    }

    fun openPicker() {
        _state.update { it.copy(pickerVisible = true, searchQuery = "", searchError = null) }
        search()
    }

    fun closePicker() {
        searchJob?.cancel()
        _state.update { it.copy(pickerVisible = false, searching = false, addingPromptId = null) }
    }

    fun onSearchChange(query: String) {
        _state.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(320)
            search()
        }
    }

    private fun search() {
        val query = _state.value.searchQuery
        _state.update { it.copy(searching = true, searchError = null) }
        viewModelScope.launch {
            try {
                val page = repo.feedFor(serverId, query, null, null, 30)
                _state.update { it.copy(searching = false, searchResults = page.items, searchError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(searching = false, searchError = ErrorMapper.userMessage(e)) }
            }
        }
    }

    fun addPrompt(promptId: Long) {
        if (_state.value.addingPromptId != null) return
        viewModelScope.launch {
            _state.update { it.copy(addingPromptId = promptId, searchError = null) }
            try {
                val ids = repo.addPromptToCollection(serverId, collectionId, promptId)
                val added = _state.value.searchResults.firstOrNull { it.id == promptId && it !in _state.value.prompts }
                _state.update { current ->
                    current.copy(
                        addingPromptId = null,
                        promptIds = ids,
                        prompts = current.prompts + listOfNotNull(added),
                        collection = current.collection?.copy(promptCount = ids.size),
                        notice = "已加入收藏夹",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(addingPromptId = null, searchError = ErrorMapper.userMessage(e)) }
            }
        }
    }

    fun removePrompt(promptId: Long) {
        if (_state.value.removingPromptId != null) return
        viewModelScope.launch {
            _state.update { it.copy(removingPromptId = promptId) }
            try {
                val ids = repo.removePromptFromCollection(serverId, collectionId, promptId)
                _state.update { current ->
                    current.copy(
                        removingPromptId = null,
                        promptIds = ids,
                        prompts = current.prompts.filterNot { it.id == promptId },
                        collection = current.collection?.copy(promptCount = ids.size),
                        notice = "已移出收藏夹（提示词本身仍保留）",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(removingPromptId = null, notice = ErrorMapper.userMessage(e)) }
            }
        }
    }

    fun deleteCollection() {
        if (_state.value.deleting) return
        viewModelScope.launch {
            _state.update { it.copy(deleting = true, notice = null) }
            try {
                repo.deleteCollection(serverId, collectionId)
                _state.update { it.copy(deleting = false, deleted = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(deleting = false, notice = "删除失败：${ErrorMapper.userMessage(e)}") }
            } catch (e: Exception) {
                _state.update { it.copy(deleting = false, notice = "删除失败：${ErrorMapper.userMessage(e)}") }
            }
        }
    }

    fun consumeNotice() {
        _state.update { it.copy(notice = null) }
    }
}
