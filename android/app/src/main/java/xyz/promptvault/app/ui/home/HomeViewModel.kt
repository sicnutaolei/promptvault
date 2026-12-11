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
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.PromptSummary
import xyz.promptvault.app.data.TagCount

data class HomeUiState(
    val serverName: String? = null,
    val hasServer: Boolean = false,
    val canWrite: Boolean = false,
    val query: String = "",
    val selectedTag: String? = null,
    val tags: List<TagCount> = emptyList(),
    val items: List<PromptSummary> = emptyList(),
    val nextCursor: String? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
)

class HomeViewModel(private val repo: PromptRepository) : ViewModel() {

    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            repo.activeServer.collect { server ->
                _state.update {
                    it.copy(serverName = server?.name, hasServer = server != null, canWrite = server?.hasValidToken == true)
                }
                if (server == null) {
                    loadJob?.cancel()
                    _state.update {
                        it.copy(items = emptyList(), tags = emptyList(), nextCursor = null, loading = false, loadingMore = false)
                    }
                } else {
                    _state.update { it.copy(tags = emptyList(), selectedTag = null) }
                    loadTags()
                    load(reset = true)
                }
            }
        }
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(320)
            load(reset = true)
        }
    }

    fun onTagSelect(tag: String?) {
        val next = if (_state.value.selectedTag == tag) null else tag
        _state.update { it.copy(selectedTag = next) }
        load(reset = true)
    }

    fun refresh() = load(reset = true)

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.loadingMore || current.nextCursor == null) return
        load(reset = false)
    }

    private fun loadTags() {
        viewModelScope.launch {
            runCatching { repo.tags() }.onSuccess { list ->
                _state.update { it.copy(tags = list.take(16)) }
            }
        }
    }

    private fun load(reset: Boolean) {
        if (!_state.value.hasServer) return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val snapshot = _state.value
            _state.update {
                if (reset) it.copy(loading = true, error = null) else it.copy(loadingMore = true, error = null)
            }
            try {
                val page = repo.feed(
                    query = snapshot.query,
                    tag = snapshot.selectedTag,
                    cursor = if (reset) null else snapshot.nextCursor,
                )
                _state.update {
                    it.copy(
                        loading = false,
                        loadingMore = false,
                        items = if (reset) page.items else (it.items + page.items).distinctBy { p -> p.id },
                        nextCursor = page.nextCursor,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, loadingMore = false, error = e.message ?: "加载失败")
                }
            }
        }
    }
}
