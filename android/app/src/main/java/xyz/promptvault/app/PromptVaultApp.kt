package xyz.promptvault.app

import android.app.Application
import xyz.promptvault.app.di.AppContainer

class PromptVaultApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
