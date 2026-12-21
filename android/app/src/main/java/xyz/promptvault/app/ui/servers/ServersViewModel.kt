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
import xyz.promptvault.app.data.ErrorMapper
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.ServerProfile

data class ServersUiState(
    val servers: List<ServerProfile> = emptyList(),
    val activeId: String? = null,
    val busy: Boolean = false,
    val testingId: String? = null,
    /** 每台服务器最近一次连接测试的结果（成功/失败文案）。 */
    val checks: Map<String, String> = emptyMap(),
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

    fun addServer(url: String, allowInsecureHttp: Boolean) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            try {
                val profile = repo.addServer(url, allowInsecureHttp)
                _state.update {
                    it.copy(busy = false, message = "已添加 ${profile.name}，并切换为当前服务器")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = ErrorMapper.userMessage(e)) }
            }
        }
    }

    /** 连接测试：只读 /api/v1/meta，不改登录状态；结果按服务器记录并展示。 */
    fun testConnection(id: String) {
        if (_state.value.testingId != null) return
        viewModelScope.launch {
            _state.update { it.copy(testingId = id, error = null, message = null) }
            try {
                val meta = repo.testConnection(id)
                val summary = buildString {
                    append("连接正常：")
                    append(meta.name)
                    append(" · API v")
                    append(meta.apiVersion)
                    append(" · 单图上限 ")
                    append(meta.uploadMaxMb)
                    append("MB")
                }
                _state.update {
                    it.copy(testingId = null, checks = it.checks + (id to summary))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        testingId = null,
                        checks = it.checks + (id to "连接失败：${ErrorMapper.userMessage(e)}"),
                    )
                }
            }
        }
    }

    fun activate(id: String) {
        viewModelScope.launch {
            try {
                repo.setActive(id)
                _state.update { it.copy(message = "已切换服务器") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = ErrorMapper.userMessage(e)) }
            }
        }
    }

    fun remove(id: String) {
        viewModelScope.launch {
            try {
                repo.removeServer(id)
                _state.update {
                    it.copy(
                        message = "已移除服务器及其本地草稿、最近浏览和待上传文件",
                        checks = it.checks - id,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = ErrorMapper.userMessage(e)) }
            }
        }
    }

    fun login(serverId: String, username: String, password: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            try {
                val profile = repo.login(serverId, username, password)
                _state.update {
                    it.copy(busy = false, message = "已登录 ${profile.username ?: ""}".trim())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = ErrorMapper.userMessage(e)) }
            }
        }
    }

    fun logout(serverId: String) {
        viewModelScope.launch {
            try {
                repo.logout(serverId)
                _state.update { it.copy(message = "已退出登录，本地草稿与最近浏览仍保留") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = ErrorMapper.userMessage(e)) }
            }
        }
    }

    fun consumeNotice() {
        _state.update { it.copy(message = null, error = null) }
    }
}
