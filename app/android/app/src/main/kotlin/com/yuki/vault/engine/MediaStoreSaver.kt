package com.yuki.vault.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream

/** 通过 MediaStore 写入相册：先 IS_PENDING=1 隔离，写完回读校验字节后再公开；失败时删除待完成条目。 */
class MediaStoreSaver(private val context: Context) {
    data class Saved(val uri: String, val sizeBytes: Long)

    fun saveFile(file: File, displayName: String, mimeType: String, isGif: Boolean, publish: Boolean = true): Saved {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw EngineException("Android 10 以下系统需要旧版存储权限路径，当前端侧引擎暂未支持；请升级系统或在 Android 10 及以上设备使用。")
        }
        val resolver = context.contentResolver
        val collection = if (isGif) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val relative = if (isGif) {
            "${Environment.DIRECTORY_PICTURES}/Yuki Vault"
        } else {
            "${Environment.DIRECTORY_MOVIES}/Yuki Vault"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw EngineException("无法在相册中创建条目（存储空间不足或系统拒绝）。")
        try {
            resolver.openOutputStream(uri, "w")?.use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
                out.flush()
            } ?: throw EngineException("无法打开新建条目的写入流。")

            val readBack = countBytes(uri)
            if (readBack != file.length()) {
                throw EngineException("写入后回读字节数不一致：期望 ${file.length()}，实际 $readBack。")
            }
            if (publish) {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            return Saved(uri.toString(), file.length())
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            if (e is EngineException) throw e
            throw EngineException("写入相册失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 把此前以 IS_PENDING=1 写入的条目公开到相册（超限任务用户选择“保留 MP4”时调用）。 */
    fun publish(uriString: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw EngineException("当前系统不支持分区存储发布。")
        val uri = Uri.parse(uriString)
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        context.contentResolver.update(uri, done, null, null)
        if (!exists(uriString)) throw EngineException("公开待完成条目后回读失败。")
    }

    fun exists(uriString: String): Boolean {
        if (uriString.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            context.contentResolver.openInputStream(Uri.parse(uriString))?.use { it.read() >= 0 } ?: false
        } catch (e: Exception) {
            false
        }
    }

    fun delete(uriString: String): Boolean {
        if (uriString.isEmpty()) return false
        return try {
            context.contentResolver.delete(Uri.parse(uriString), null, null) > 0
        } catch (e: Exception) {
            false
        }
    }

    fun copyToFile(uriString: String, dest: File): Long {
        dest.parentFile?.mkdirs()
        val input = context.contentResolver.openInputStream(Uri.parse(uriString))
            ?: throw EngineException("无法读取所选文件（URI 无权限或文件已移除）。")
        input.use { src -> FileOutputStream(dest).use { out -> return src.copyTo(out) } }
    }

    private fun countBytes(uri: Uri): Long {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw EngineException("回读时无法打开已写入条目。")
        input.use { stream ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
            }
            return total
        }
    }
}
