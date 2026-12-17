package com.yuki.vault.engine

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** 超限 GIF 待用户选择的持久化任务（SharedPreferences 内的独立 JSON），进程重启后仍可继续/保留 MP4/取消。 */
class PendingTaskStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("yuki_vault_engine_tasks", Context.MODE_PRIVATE)

    fun save(task: JSONObject): Int {
        val id = prefs.getInt("next_task_id", 1).coerceAtLeast(1)
        task.put("task_id", id)
        prefs.edit().putInt("next_task_id", id + 1).putString("task_$id", task.toString()).apply()
        return id
    }

    fun update(task: JSONObject) {
        val id = task.optInt("task_id", 0)
        if (id <= 0) return
        prefs.edit().putString("task_$id", task.toString()).apply()
    }

    fun get(id: Int): JSONObject? {
        val raw = prefs.getString("task_$id", null) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    fun remove(id: Int) {
        prefs.edit().remove("task_$id").apply()
    }

    fun count(): Int {
        var n = 0
        for (key in prefs.all.keys) if (key.startsWith("task_")) n++
        return n
    }
}
