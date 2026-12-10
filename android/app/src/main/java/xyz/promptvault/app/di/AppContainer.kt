package xyz.promptvault.app.di

import android.content.Context
import xyz.promptvault.app.data.AppDatabase
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.SettingsRepository
import xyz.promptvault.app.util.ImageStore

/**
 * 手动依赖注入：应用规模小，一个容器就够，避免为 Hilt 增加一层注解处理与构建风险。
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext
    private val database = AppDatabase.build(appContext)

    val imageStore = ImageStore(appContext)
    val promptRepository = PromptRepository(appContext, database.promptDao(), imageStore)
    val settingsRepository = SettingsRepository(appContext)
}
