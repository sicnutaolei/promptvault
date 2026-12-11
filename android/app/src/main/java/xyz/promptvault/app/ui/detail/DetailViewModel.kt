package xyz.promptvault.app.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.PromptDetail
import xyz.promptvault.app.data.PromptRepository

data class DetailUiState(
    val loading: Boolean = true,
    val detail: PromptDetail? = null,
    val pageUrl: String? = null,
    val canWrite: Boolean = false,
    val error: String? = null,
)

class DetailViewModel(
    private val repo: PromptRepository,
    private val promptId: Long,
) : ViewModel() {

    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repo.activeServer.collect { server ->
                _state.update { it.copy(canWrite = server?.hasValidToken == true) }
            }
        }
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val detail = repo.detail(promptId)
                val pageUrl = runCatching { repo.promptPageUrl(promptId) }.getOrNull()
                _state.update { it.copy(loading = false, detail = detail, pageUrl = pageUrl) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: "加载失败") }
            }
        }
    }
}
