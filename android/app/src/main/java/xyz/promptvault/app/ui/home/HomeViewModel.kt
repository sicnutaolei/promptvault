package xyz.promptvault.app.ui.home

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
import xyz.promptvault.app.data.ErrorMapper
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.PromptSummary
import xyz.promptvault.app.data.TagCount

data class HomeUiState(
    val serverId: String? = null,
    val serverName: String? = null,
    val hasServer: Boolean = false,
    val canWrite: Boolean = false,
    val query: String = "",
    val selectedTag: String? = null,
    val tags: List<TagCount> = emptyList(),
    val items: List<PromptSummary> = emptyList(),
    val recent: List<PromptSummary> = emptyList(),
    val nextCursor: String? = null,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
)

class HomeViewModel(private val repo: PromptRepository) : ViewModel() {

    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var tagsJob: Job? = null
    private var recentJob: Job? = null
    private var boundServerId: String? = null

    /** 请求代次：任何新查询/刷新/切换服务器都会递增；旧请求返回时代次不一致直接丢弃。 */
    private var generation = 0L

    init {
        viewModelScope.launch {
            repo.activeServer.collect { server ->
                val sameServer = server?.id == boundServerId
                val wasLoggedIn = _state.value.canWrite
                _state.update {
                    it.copy(
                        serverId = server?.id,
                        serverName = server?.name,
                        hasServer = server != null,
                        canWrite = server?.isLoggedIn == true,
                    )
                }
                if (sameServer) {
                    // token 变化（登录/401 失效）不应重置列表；仅在重新登录后需要刷新可写状态。
                    if (!wasLoggedIn && server?.isLoggedIn == true && _state.value.items.isEmpty() && !_state.value.loading) {
                        load(reset = true)
                    }
                    return@collect
                }
                boundServerId = server?.id
                resetForServer(server?.id)
            }
        }
    }

    private fun resetForServer(serverId: String?) {
        generation++
        listOf(loadJob, searchJob, tagsJob, recentJob).forEach { it?.cancel() }
        if (serverId == null) {
            _state.update {
                it.copy(
                    query = "", selectedTag = null, tags = emptyList(), items = emptyList(), recent = emptyList(),
                    nextCursor = null, loading = false, refreshing = false, loadingMore = false, error = null,
                )
            }
            return
        }
        _state.update {
            it.copy(
                query = "", selectedTag = null, tags = emptyList(), items = emptyList(), recent = emptyList(),
                nextCursor = null, loading = true, refreshing = false, loadingMore = false, error = null,
            )
        }
        recentJob = viewModelScope.launch {
            repo.recentFlow(serverId).collect { list ->
                if (_state.value.serverId == serverId) _state.update { it.copy(recent = list) }
            }
        }
        loadTags(serverId)
        load(reset = true)
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
        searchJob?.cancel()
        // 输入变化立即作废进行中的分页/旧查询，避免旧响应在新关键词下追加。
        generation++
        loadJob?.cancel()
        _state.update { it.copy(loadingMore = false, nextCursor = null, refreshing = false) }
        searchJob = viewModelScope.launch {
            delay(320)
            load(reset = true)
        }
    }

    fun onTagSelect(tag: String?) {
        val next = if (_state.value.selectedTag == tag) null else tag
        searchJob?.cancel()
        _state.update { it.copy(selectedTag = next) }
        load(reset = true)
    }

    fun refresh() = load(reset = true, fromRefresh = true)

    /** 只清理当前服务器的最近浏览记录，不影响草稿、登录状态或服务器数据。 */
    fun clearRecent() {
        val serverId = _state.value.serverId ?: return
        viewModelScope.launch {
            runCatching { repo.clearRecent(serverId) }
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.refreshing || current.loadingMore || current.nextCursor == null) return
        load(reset = false)
    }

    private fun loadTags(serverId: String) {
        tagsJob?.cancel()
        tagsJob = viewModelScope.launch {
            runCatching { repo.tagsFor(serverId) }.onSuccess { list ->
                if (_state.value.serverId == serverId) _state.update { it.copy(tags = list.take(16)) }
            }
        }
    }

    private fun load(reset: Boolean, fromRefresh: Boolean = false) {
        val snapshot = _state.value
        val serverId = snapshot.serverId ?: return
        if (!reset && snapshot.loading) return
        loadJob?.cancel()
        val requestGeneration = ++generation
        val query = snapshot.query
        val tag = snapshot.selectedTag
        val cursor = if (reset) null else snapshot.nextCursor
        loadJob = viewModelScope.launch {
            _state.update {
                if (reset) {
                    it.copy(loading = !fromRefresh, refreshing = fromRefresh, loadingMore = false, error = null)
                } else {
                    it.copy(loadingMore = true, error = null)
                }
            }
            try {
                val page = repo.feedFor(serverId, query, tag, cursor)
                if (requestGeneration != generation) return@launch
                _state.update { current ->
                    if (current.serverId != serverId) return@update current
                    current.copy(
                        loading = false,
                        refreshing = false,
                        loadingMore = false,
                        items = if (reset) page.items else (current.items + page.items).distinctBy { p -> p.id },
                        nextCursor = page.nextCursor,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestGeneration == generation) {
                    _state.update {
                        it.copy(
                            loading = false,
                            refreshing = false,
                            loadingMore = false,
                            error = ErrorMapper.userMessage(e),
                        )
                    }
                }
            }
        }
    }
}
