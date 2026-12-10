package xyz.promptvault.app.util

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.UUID

/**
 * 图片只存本地 filesDir/images，数据库里记录文件名而不是绝对路径，
 * 这样系统备份/换设备恢复后路径仍然有效。
 */
class ImageStore(private val context: Context) {

    private val dir: File = File(context.filesDir, "images").apply { mkdirs() }

    fun file(name: String): File = File(dir, name)

    fun importImage(uri: Uri): String? = runCatching {
        val mime = context.contentResolver.getType(uri)
        val ext = when (mime?.substringAfterLast('/')) {
            "jpeg" -> "jpg"
            "png" -> "png"
            "webp" -> "webp"
            "gif" -> "gif"
            "heic", "heif" -> "heic"
            else -> "jpg"
        }
        val name = "${UUID.randomUUID()}.$ext"
        val input = context.contentResolver.openInputStream(uri) ?: return null
        input.use { source ->
            file(name).outputStream().use { target -> source.copyTo(target) }
        }
        name
    }.getOrNull()

    fun delete(name: String) {
        runCatching { file(name).delete() }
    }

    /** 清理 1 小时前、数据库里已无引用的图片（放弃编辑、导入失败留下的残留）。 */
    fun sweep(referenced: Set<String>, olderThanMs: Long = 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - olderThanMs
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in referenced && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    /** 导入备份里的图片；同名文件已存在时直接复用，避免重复占空间。 */
    fun storeBytes(name: String, bytes: ByteArray): String {
        val fileName = name.substringAfterLast('/')
        val target = file(fileName)
        if (!target.exists()) target.writeBytes(bytes)
        return fileName
    }
}
