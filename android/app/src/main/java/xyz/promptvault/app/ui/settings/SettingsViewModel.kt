package xyz.promptvault.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    promptRepository: PromptRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(settingsRepository.settings, promptRepository.activeServer) { settings, server ->
                SettingsUiState(settings = settings, activeServer = server)
            }.collect { snapshot -> _state.update { snapshot } }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
    }
}
