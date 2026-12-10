package xyz.promptvault.app.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.Prompt
import xyz.promptvault.app.data.PromptRepository

class DetailViewModel(
    private val repository: PromptRepository,
    private val promptId: Long,
) : ViewModel() {

    val prompt: StateFlow<Prompt?> = repository.observePrompt(promptId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _deleted = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val deleted: SharedFlow<Unit> = _deleted.asSharedFlow()

    fun delete() {
        viewModelScope.launch {
            repository.delete(promptId)
            _deleted.emit(Unit)
        }
    }
}
