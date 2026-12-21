package xyz.promptvault.app.di

import android.content.Context
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import xyz.promptvault.app.data.AndroidImageStore
import xyz.promptvault.app.data.ImageStore
import xyz.promptvault.app.data.IntentRouter
import xyz.promptvault.app.data.LocalDataStore
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.RemoteApi
import xyz.promptvault.app.data.ServerStore
import xyz.promptvault.app.data.SettingsRepository
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 手动依赖注入：应用规模小，一个容器就够，避免为 Hilt 增加一层注解处理与构建风险。
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val serverStore = ServerStore(appContext)
    val settingsRepository = SettingsRepository(appContext)
    val localStorage = LocalDataStore(appContext)
    val remoteApi = RemoteApi()
    val promptRepository = PromptRepository(serverStore, localStorage, remoteApi)
    val imageStore: ImageStore = AndroidImageStore(appContext, localStorage)
    val intentRouter = IntentRouter(appContext, localStorage, applicationScope)

    /** 显式配置图片缓存：内存 25%、磁盘上限 100MB，可在设置页手动清理。 */
    val imageLoader: ImageLoader = ImageLoader.Builder(appContext)
        .memoryCache {
            MemoryCache.Builder(appContext)
                .maxSizePercent(0.25)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(appContext.cacheDir, "image_cache"))
                .maxSizeBytes(100L * 1024 * 1024)
                .build()
        }
        .okHttpClient {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        }
        .crossfade(true)
        .build()

    init {
        Coil.setImageLoader(imageLoader)
        // 分享收件箱只用于临时中转：启动时清掉 24 小时前的残留文件。
        applicationScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
                    localStorage.shareInboxDir().listFiles()?.forEach { file ->
                        if (file.isFile && file.lastModified() < cutoff) file.delete()
                    }
                }
            }
        }
    }

    /** 清理 Coil 内存 + 磁盘图片缓存；不影响服务器数据、草稿、最近浏览与登录状态。 */
    suspend fun clearImageCache() {
        withContext(Dispatchers.IO) {
            imageLoader.memoryCache?.clear()
            imageLoader.diskCache?.clear()
        }
    }
}
