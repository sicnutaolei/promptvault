package xyz.promptvault.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import xyz.promptvault.app.data.AppSettings
import xyz.promptvault.app.data.ThemeMode
import xyz.promptvault.app.diag.CrashReporter
import xyz.promptvault.app.ui.PromptVaultRoot
import xyz.promptvault.app.ui.diag.CrashDialog
import xyz.promptvault.app.ui.theme.PromptVaultTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        CrashReporter.mark(this, "activity:onCreate")
        val container = (application as PromptVaultApp).container
        // 冷启动也可能带着系统分享/App Link 进来；IntentRouter 会立即收敛为应用内事件。
        container.intentRouter.handle(intent)
        CrashReporter.mark(this, "activity:setContent")
        setContent {
            val settings by container.settingsRepository.settings
                .collectAsStateWithLifecycle(initialValue = AppSettings())
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (settings.themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> systemDark
            }
            var crash by remember { mutableStateOf(CrashReporter.readLast(this)) }
            PromptVaultTheme(darkTheme = darkTheme, dynamicColor = settings.dynamicColor) {
                PromptVaultRoot(container)
            }
            crash?.let { text ->
                CrashDialog(text = text, onDismiss = {
                    CrashReporter.clear(this)
                    crash = null
                })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        (application as PromptVaultApp).container.intentRouter.handle(intent)
    }
}
