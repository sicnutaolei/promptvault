package xyz.promptvault.app.di

import android.content.Context
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.RemoteApi
import xyz.promptvault.app.data.ServerStore
import xyz.promptvault.app.data.SettingsRepository

/**
 * 手动依赖注入：应用规模小，一个容器就够，避免为 Hilt 增加一层注解处理与构建风险。
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val serverStore = ServerStore(appContext)
    val settingsRepository = SettingsRepository(appContext)
    val remoteApi = RemoteApi()
    val promptRepository = PromptRepository(serverStore, remoteApi)
}
