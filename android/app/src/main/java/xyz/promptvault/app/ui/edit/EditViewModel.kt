package xyz.promptvault.app.ui.edit

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.util.ImageStore

data class EditUiState(
    val id: Long = 0L,
    val title: String = "",
    val positive: String = "",
    val negative: String = "",
    val tagsText: String = "",
    val images: List<String> = emptyList(),
    val loading: Boolean = false,
    val saving: Boolean = false,
    val saved: Boolean = false,
    val error: String? = null,
)

class EditViewModel(
    private val repository: PromptRepository,
    private val imageStore: ImageStore,
    private val promptId: Long,
) : ViewModel() {

    private val _state = MutableStateFlow(EditUiState(loading = promptId != 0L))
    val state: StateFlow<EditUiState> = _state.asStateFlow()

    init {
        if (promptId != 0L) {
            viewModelScope.launch {
                val prompt = repository.observePrompt(promptId).first()
                _state.update { current ->
                    if (prompt == null) {
                        current.copy(loading = false, error = "提示词不存在")
                    } else {
                        current.copy(
                            id = prompt.id,
                            title = prompt.title,
                            positive = prompt.positive,
                            negative = prompt.negative,
                            tagsText = prompt.tags.joinToString(", "),
                            images = prompt.images,
                            loading = false,
                        )
                    }
                }
            }
        }
    }

    fun onTitleChange(value: String) = _state.update { it.copy(title = value, error = null) }
    fun onPositiveChange(value: String) = _state.update { it.copy(positive = value) }
    fun onNegativeChange(value: String) = _state.update { it.copy(negative = value) }
    fun onTagsChange(value: String) = _state.update { it.copy(tagsText = value) }

    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) { uris.mapNotNull(imageStore::importImage) }
            if (added.isNotEmpty()) {
                _state.update { it.copy(images = it.images + added, error = null) }
            }
        }
    }

    /** 只从草稿里移除；真正的文件删除放在保存成功后，取消编辑不会丢已有图片。 */
    fun removeImage(name: String) = _state.update { it.copy(images = it.images - name) }

    fun save() {
        val current = _state.value
        if (current.title.isBlank()) {
            _state.update { it.copy(error = "标题不能为空") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(saving = true, error = null) }
            runCatching {
                repository.save(
                    PromptDraft(
                        id = current.id,
                        title = current.title,
                        positive = current.positive,
                        negative = current.negative,
                        tags = parseTags(current.tagsText),
                        images = current.images,
                    ),
                )
            }.onSuccess {
                _state.update { it.copy(saving = false, saved = true) }
            }.onFailure { error ->
                _state.update { it.copy(saving = false, error = error.message ?: "保存失败") }
            }
        }
    }

    private fun parseTags(text: String): List<String> =
        text.split(',', '，', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
}
