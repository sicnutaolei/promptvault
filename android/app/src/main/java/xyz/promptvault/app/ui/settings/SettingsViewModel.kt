package xyz.promptvault.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.AppSettings
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.ServerProfile
import xyz.promptvault.app.data.SettingsRepository
import xyz.promptvault.app.data.ThemeMode

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val activeServer: ServerProfile? = null,
    val clearingCache: Boolean = false,
    val cacheMessage: String? = null,
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    promptRepository: PromptRepository,
    private val clearImageCache: suspend () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(settingsRepository.settings, promptRepository.activeServer) { settings, server ->
                SettingsUiState(settings = settings, activeServer = server)
            }.collect { snapshot ->
                _state.update {
                    it.copy(settings = snapshot.settings, activeServer = snapshot.activeServer)
                }
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
    }

    /** 只清理图片内存/磁盘缓存，不触碰草稿、最近浏览、登录状态或服务器数据。 */
    fun clearCache() {
        if (_state.value.clearingCache) return
        viewModelScope.launch {
            _state.update { it.copy(clearingCache = true, cacheMessage = null) }
            try {
                clearImageCache()
                _state.update {
                    it.copy(clearingCache = false, cacheMessage = "图片缓存已清理；草稿、最近浏览与登录状态不受影响")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(clearingCache = false, cacheMessage = "清理失败：${e.message ?: "请稍后重试"}")
                }
            }
        }
    }
}
