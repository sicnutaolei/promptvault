package xyz.promptvault.app

import android.app.Application
import xyz.promptvault.app.di.AppContainer
import xyz.promptvault.app.diag.CrashReporter

class PromptVaultApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        CrashReporter.mark(this, "app:onCreate")
        container = AppContainer(this)
        CrashReporter.mark(this, "app:container ready")
    }
}
