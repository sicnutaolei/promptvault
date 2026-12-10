package xyz.promptvault.app.diag

import android.content.Context
import android.os.Build
import android.util.Log
import xyz.promptvault.app.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃取证：未捕获异常落盘，下次启动由界面弹出。
 * 除堆栈外还记录启动面包屑，便于判断是死在 Application、Activity 还是首次组合。
 */
object CrashReporter {

    private const val TAG = "PromptVault"
    private const val DIR = "crash"
    private const val FILE = "last-crash.txt"
    private const val BREADCRUMBS = "breadcrumbs.txt"

    private val marks = ArrayDeque<String>()

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { record(app, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** 记一个有序的启动痕迹，崩溃时一并上报。 */
    fun mark(context: Context, name: String) {
        val app = context.applicationContext
        val line = "${time()}  $name"
        synchronized(marks) {
            marks.addLast(line)
            while (marks.size > 24) marks.removeFirst()
            runCatching { File(dir(app), BREADCRUMBS).writeText(marks.joinToString("\n")) }
        }
    }

    private fun record(app: Context, thread: Thread, throwable: Throwable) {
        val text = buildString {
            appendLine("time: ${time()}")
            appendLine("version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("thread: ${thread.name}")
            appendLine()
            appendLine("--- breadcrumbs ---")
            val crumbs = synchronized(marks) { marks.toList() }
            if (crumbs.isEmpty()) appendLine("(none)") else crumbs.forEach { appendLine(it) }
            appendLine()
            appendLine("--- stack ---")
            append(Log.getStackTraceString(throwable))
        }
        Log.e(TAG, text)
        runCatching { File(dir(app), FILE).writeText(text) }
        // 外部目录：不用 root 也能被文件管理器取走
        runCatching {
            val external = app.getExternalFilesDir(null) ?: return@runCatching
            val target = File(external, DIR).apply { mkdirs() }
            File(target, FILE).writeText(text)
        }
    }

    fun readLast(context: Context): String? {
        val app = context.applicationContext
        val candidates = listOfNotNull(
            File(dir(app), FILE),
            app.getExternalFilesDir(null)?.let { File(File(it, DIR), FILE) },
        )
        val target = candidates.firstOrNull { it.exists() } ?: return null
        return runCatching { target.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun clear(context: Context) {
        val app = context.applicationContext
        synchronized(marks) { marks.clear() }
        runCatching { File(dir(app), FILE).delete() }
        runCatching { File(dir(app), BREADCRUMBS).delete() }
        runCatching { app.getExternalFilesDir(null)?.let { File(File(it, DIR), FILE).delete() } }
    }

    private fun dir(context: Context): File =
        File(context.filesDir, DIR).apply { mkdirs() }

    private fun time(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
}
