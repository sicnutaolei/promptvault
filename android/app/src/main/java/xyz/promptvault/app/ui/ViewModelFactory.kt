package xyz.promptvault.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import xyz.promptvault.app.PromptVaultApp
import xyz.promptvault.app.di.AppContainer

/** 从 Application 里取 AppContainer 的 ViewModel 工厂，省掉一套注解注入。 */
fun containerViewModelFactory(create: (AppContainer) -> ViewModel): ViewModelProvider.Factory =
    viewModelFactory {
        initializer {
            val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PromptVaultApp
            create(app.container)
        }
    }
