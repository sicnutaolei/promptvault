package xyz.promptvault.app.ui.collections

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
import xyz.promptvault.app.data.PromptRepository

data class CollectionsUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val canWrite: Boolean = false,
    val items: List<CollectionSummary> = emptyList(),
    val error: String? = null,
)

/** 收藏夹列表：可见性与权限完全以服务端返回为准；未登录时不猜测任何收藏夹。 */
class CollectionsViewModel(
    private val repo: PromptRepository,
    private val serverId: String,
) : ViewModel() {

    private val _state = MutableStateFlow(CollectionsUiState())
    val state: StateFlow<CollectionsUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            repo.servers.collect { list ->
                val loggedIn = list.firstOrNull { it.id == serverId }?.isLoggedIn == true
                val was = _state.value.canWrite
                _state.update {
                    if (!loggedIn) it.copy(canWrite = false, loading = false, items = emptyList(), error = null)
                    else it.copy(canWrite = true)
                }
                if (loggedIn && !was) load()
            }
        }
    }

    fun refresh() = load(fromRefresh = true)

    fun load(fromRefresh: Boolean = false) {
        if (_state.value.refreshing && fromRefresh) return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update {
                if (fromRefresh) it.copy(refreshing = true, error = null)
                else it.copy(loading = it.items.isEmpty(), error = null)
            }
            try {
                val items = repo.collections(serverId)
                _state.update { it.copy(loading = false, refreshing = false, items = items, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, refreshing = false, error = ErrorMapper.userMessage(e))
                }
            }
        }
    }
}
