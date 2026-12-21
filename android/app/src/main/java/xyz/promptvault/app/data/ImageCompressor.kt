package xyz.promptvault.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/** 图片导入抽象：生产实现压成 WebP 落到应用私有目录，单测可替换为不依赖 Android 的假实现。 */
interface ImageStore {
    suspend fun compressUri(uri: Uri, serverId: String): File
    fun newPendingFile(serverId: String): File
    fun deleteFile(path: String?)
}

class AndroidImageStore(
    private val context: Context,
    private val localStore: LocalDataStoreApi,
) : ImageStore {
    override suspend fun compressUri(uri: Uri, serverId: String): File = withContext(Dispatchers.IO) {
        val output = localStore.newUploadFile(serverId)
        ImageCompressor.compress(context, uri, output)
    }

    override fun newPendingFile(serverId: String): File = localStore.newUploadFile(serverId)

    override fun deleteFile(path: String?) = localStore.deleteLocalFile(path)
}

/**
 * 客户端压缩：解码时直接按目标尺寸采样，避免把数千万像素原图整张读进内存；
 * 输出最长边 ≤2048 的 WebP（质量 85），服务端仍会再做真实格式/像素/体积校验。
 */
object ImageCompressor {

    suspend fun compress(
        context: Context,
        uri: Uri,
        output: File,
        maxDimension: Int = 2048,
        quality: Int = 85,
    ): File = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var bitmap: Bitmap? = null
        try {
            bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                decodeModern(resolver, uri, maxDimension)
            } else {
                decodeLegacy(resolver, uri, maxDimension)
            }
            output.parentFile?.mkdirs()
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            output.outputStream().use { stream ->
                if (!bitmap.compress(format, quality, stream)) throw IOException("compress failed")
            }
            output
        } catch (e: Exception) {
            runCatching { output.delete() }
            throw ApiException("IMAGE_ERROR", "无法读取或压缩所选图片")
        } finally {
            runCatching { bitmap?.recycle() }
        }
    }

    private fun decodeModern(
        resolver: android.content.ContentResolver,
        uri: Uri,
        maxDimension: Int,
    ): Bitmap {
        val source = ImageDecoder.createSource(resolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val longest = max(width, height)
            if (longest > maxDimension && longest > 0) {
                val scale = maxDimension.toFloat() / longest
                decoder.setTargetSize(
                    (width * scale).roundToInt().coerceAtLeast(1),
                    (height * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun decodeLegacy(
        resolver: android.content.ContentResolver,
        uri: Uri,
        maxDimension: Int,
    ): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("bad image bounds")

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("decode failed")
        val longest = max(decoded.width, decoded.height)
        if (longest <= maxDimension) return decoded
        val scale = maxDimension.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).roundToInt().coerceAtLeast(1),
            (decoded.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }
}
