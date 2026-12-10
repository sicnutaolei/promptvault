package xyz.promptvault.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.Prompt
import xyz.promptvault.app.data.PromptRepository

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class HomeViewModel(private val repository: PromptRepository) : ViewModel() {

    private val query = MutableStateFlow("")
    private val selectedTag = MutableStateFlow("")

    val queryText: StateFlow<String> = query.asStateFlow()
    val activeTag: StateFlow<String> = selectedTag.asStateFlow()

    val tags: StateFlow<List<String>> = repository.observeTags()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val prompts: StateFlow<List<Prompt>> = combine(
        query.debounce(200).distinctUntilChanged(),
        selectedTag,
    ) { text, tag -> text to tag }
        .flatMapLatest { (text, tag) -> repository.observePrompts(text, tag) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch { repository.cleanupOrphans() }
    }

    fun onQueryChange(value: String) {
        query.value = value
    }

    fun onTagClick(value: String) {
        selectedTag.value = if (selectedTag.value == value) "" else value
    }

    fun clearTag() {
        selectedTag.value = ""
    }
}
