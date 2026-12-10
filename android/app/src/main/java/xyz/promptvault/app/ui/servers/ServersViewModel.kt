package xyz.promptvault.app.ui.servers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.ServerProfile

data class ServersUiState(
    val servers: List<ServerProfile> = emptyList(),
    val activeId: String? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

class ServersViewModel(private val repo: PromptRepository) : ViewModel() {

    private val _state = MutableStateFlow(ServersUiState())
    val state: StateFlow<ServersUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(repo.servers, repo.activeServer) { list, active ->
                list to active?.id
            }.collect { (list, activeId) ->
                _state.update { it.copy(servers = list, activeId = activeId) }
            }
        }
    }

    fun addServer(url: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                val profile = repo.addServer(url)
                _state.update {
                    it.copy(busy = false, message = "已添加 ${profile.name}，并切换为当前服务器")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message ?: "添加失败") }
            }
        }
    }

    fun activate(id: String) {
        viewModelScope.launch {
            repo.setActive(id)
            _state.update { it.copy(message = "已切换服务器") }
        }
    }

    fun remove(id: String) {
        viewModelScope.launch {
            repo.removeServer(id)
            _state.update { it.copy(message = "已移除服务器") }
        }
    }

    fun login(serverId: String, username: String, password: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                val profile = repo.login(serverId, username, password)
                _state.update { it.copy(busy = false, message = "已登录 ${profile.username ?: ""}".trim()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message ?: "登录失败") }
            }
        }
    }

    fun logout(serverId: String) {
        viewModelScope.launch {
            repo.logout(serverId)
            _state.update { it.copy(message = "已退出登录") }
        }
    }

    fun consumeNotice() {
        _state.update { it.copy(message = null, error = null) }
    }
}
