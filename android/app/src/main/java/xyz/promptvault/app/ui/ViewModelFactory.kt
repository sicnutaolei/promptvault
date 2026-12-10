package xyz.promptvault.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import xyz.promptvault.app.di.AppContainer

/**
 * ViewModel 工厂：闭包直接持有 AppContainer，不依赖 CreationExtras 里的 APPLICATION_KEY，
 * 任何 owner（Activity / NavBackStackEntry）下都能创建，少一类启动期崩溃。
 */
fun containerViewModelFactory(
    container: AppContainer,
    create: (AppContainer) -> ViewModel,
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = create(container) as T
}
