package com.yuki.vault

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import com.yuki.vault.engine.AndroidEngine
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

class MainActivity : FlutterActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var engine: AndroidEngine? = null
    private var channel: MethodChannel? = null
    private var pendingPickResult: MethodChannel.Result? = null
    private var pendingSharedText: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureShare(intent, notify = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureShare(intent, notify = true)
    }

    private fun captureShare(intent: Intent?, notify: Boolean) {
        if (intent?.action != Intent.ACTION_SEND) return
        if (intent.type?.startsWith("text/") != true) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isEmpty()) return
        if (notify) {
            channel?.invokeMethod("onSharedText", text)
        } else {
            pendingSharedText = text
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        if (engine == null) engine = AndroidEngine(applicationContext)
        val methodChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL)
        channel = methodChannel
        methodChannel.setMethodCallHandler { call, result ->
            when (call.method) {
                "consumeSharedText" -> {
                    val text = pendingSharedText.orEmpty()
                    pendingSharedText = null
                    result.success(text)
                }
                "pickFile" -> runOnUiThread { openVideoPicker(result) }
                else -> {
                    @Suppress("UNCHECKED_CAST")
                    val args = (call.arguments as? Map<String, Any?>) ?: emptyMap()
                    executor.execute {
                        try {
                            val out = when (call.method) {
                                "fetch" -> engine!!.fetch(args)
                                "convert" -> engine!!.convert(args)
                                "resolveTask" -> engine!!.resolveTask(args)
                                "history" -> engine!!.historyJson()
                                "doctor" -> engine!!.doctorJson()
                                "networkCheck" -> engine!!.networkCheck()
                                "diagnosticLog" -> engine!!.diagnosticLog()
                                "clearHistory" -> engine!!.clearHistory()
                                "deleteFiles" -> engine!!.deleteFiles()
                                else -> throw IllegalArgumentException("未知方法：${call.method}")
                            }
                            runOnUiThread { result.success(out) }
                        } catch (e: Throwable) {
                            val msg = e.message ?: e.javaClass.simpleName
                            runOnUiThread { result.error("ENGINE_ERROR", msg, null) }
                        }
                    }
                }
            }
        }
    }

    private fun openVideoPicker(result: MethodChannel.Result) {
        if (pendingPickResult != null) {
            result.error("PICK_BUSY", "文件选择器已经打开。", null)
            return
        }
        pendingPickResult = result
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                type = "video/*"
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_PICK_VIDEO)
        } catch (e: Exception) {
            pendingPickResult = null
            result.error("PICK_FAILED", "无法打开系统文件选择器：${e.message ?: "未知错误"}", null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PICK_VIDEO) return
        val result = pendingPickResult ?: return
        pendingPickResult = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            result.success(null)
            return
        }
        result.success(describeUri(uri))
    }

    private fun describeUri(uri: Uri): Map<String, Any?> {
        var name: String? = null
        var size: Long? = null
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        return mapOf(
            "uri" to uri.toString(),
            "name" to (name ?: uri.lastPathSegment ?: "video.mp4"),
            "size" to size,
        )
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "com.yuki.vault/engine"
        private const val REQUEST_PICK_VIDEO = 4107
    }
}
