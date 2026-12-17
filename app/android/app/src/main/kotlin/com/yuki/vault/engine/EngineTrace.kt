package com.yuki.vault.engine

import java.util.ArrayDeque

/**
 * 纯 Kotlin 的诊断环形缓冲（不依赖 Android，便于单元测试）。
 *
 * 背景：GIF 失败时只看一句报错无法定位（系统取帧 / 自带解复用 / MediaCodec 三条通路都可能断）。
 * 这里按时间顺序保留最近若干条「阶段 + 细节」，供失败时随错误一起导出。
 */
class TraceBuffer(private val maxLines: Int = 400) {
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun add(line: String) {
        if (maxLines <= 0) return
        while (lines.size >= maxLines) lines.removeFirst()
        lines.addLast(line)
    }

    @Synchronized
    fun clear() {
        lines.clear()
    }

    @Synchronized
    fun size(): Int = lines.size

    @Synchronized
    fun dump(): String = lines.joinToString("\n")
}

/**
 * 引擎级诊断日志：每次 [begin] 清空并开始新一轮，过程中 [line] 追加，
 * 同时落盘到应用外部私有目录（无需任何权限，可用文件管理器或 adb 读取）。
 *
 * 落盘路径：`<Android/data/com.yuki.vault/files>/yuki_vault/diagnostics/engine_trace.log`
 */
object EngineTrace {
    private val buffer = TraceBuffer()

    @Volatile
    private var logFile: java.io.File? = null

    @Volatile
    private var device: String = "（未知设备）"

    /** 应用启动时安装落盘位置；失败时仍保留内存日志。 */
    fun install(context: android.content.Context) {
        runCatching {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val dir = java.io.File(base, "yuki_vault/diagnostics")
            dir.mkdirs()
            logFile = java.io.File(dir, "engine_trace.log")
        }
        runCatching {
            device = "Android ${android.os.Build.VERSION.RELEASE}（API ${android.os.Build.VERSION.SDK_INT}），" +
                "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        }
    }

    fun begin(title: String) {
        buffer.clear()
        line("开始", title)
        // 新一轮覆盖旧文件，避免越积越大
        runCatching { logFile?.let { if (it.exists()) it.delete() } }
    }

    fun line(stage: String, detail: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        val text = "[$stamp] $stage：$detail"
        buffer.add(text)
        runCatching {
            val f = logFile ?: return@runCatching
            f.parentFile?.mkdirs()
            java.io.FileOutputStream(f, true).use { it.write((text + "\n").toByteArray()) }
        }
    }

    /** 异常时记录类名与消息（保留 cause 链首层）。 */
    fun fail(stage: String, e: Throwable) {
        val cause = e.cause?.let { " ← ${it.javaClass.simpleName}: ${it.message ?: ""}" } ?: ""
        line(stage, "失败 ${e.javaClass.name}: ${e.message ?: "（无消息）"}$cause")
    }

    fun path(): String = logFile?.absolutePath ?: "（未落盘，仅内存）"

    fun hint(): String = "诊断日志：设置与诊断 → 复制诊断日志（文件在 ${path()}）"

    fun dump(): String = buildString {
        append("Yuki Vault 引擎诊断日志\n")
        append("落盘位置：${path()}\n")
        append("设备：$device\n")
        append("----\n")
        val body = buffer.dump()
        append(if (body.isEmpty()) "（暂无记录）" else body)
    }
}
