package xyz.promptvault.app.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.AppSettings
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.SettingsRepository
import xyz.promptvault.app.data.ThemeMode

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val promptRepository: PromptRepository,
) : ViewModel() {

    val settings = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val count = promptRepository.observePrompts(query = "", tag = "")
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
    }

    suspend fun export(uri: Uri): Int = promptRepository.export(uri)

    suspend fun importBackup(uri: Uri): Int = promptRepository.importBackup(uri)
}
