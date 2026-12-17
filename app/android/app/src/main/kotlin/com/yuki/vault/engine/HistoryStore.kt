package com.yuki.vault.engine

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ExportRow(
    val id: Long,
    val statusId: String,
    val originalIndex: Int,
    val fmt: String,
    val quality: String,
    val targetMaxBytes: Long,
    val sizeBytes: Long,
    val filePath: String,
    val sha256: String,
    val createdAt: Long,
    val lastReadbackStatus: String,
    val fileState: String,
    val author: String,
    val mediaType: String,
    val sourcePath: String,
)

/** 端侧三类记录的首版实现：以 exports（导出文件）为主，同时保留来源字段与临时源视频位置，供复用/重新生成。 */
class HistoryStore(context: Context) : SQLiteOpenHelper(context, "yuki_vault_engine.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS exports (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                status_id TEXT NOT NULL,
                original_index INTEGER NOT NULL,
                fmt TEXT NOT NULL,
                quality TEXT NOT NULL,
                target_max_bytes INTEGER NOT NULL,
                size_bytes INTEGER NOT NULL,
                file_path TEXT NOT NULL,
                sha256 TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                last_readback_status TEXT NOT NULL,
                file_state TEXT NOT NULL,
                author TEXT NOT NULL,
                media_type TEXT NOT NULL,
                source_path TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_exports_lookup ON exports(status_id, original_index, fmt, target_max_bytes, file_state)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun insert(
        statusId: String,
        originalIndex: Int,
        fmt: String,
        quality: String,
        targetMaxBytes: Long,
        sizeBytes: Long,
        filePath: String,
        sha256: String,
        author: String,
        mediaType: String,
        sourcePath: String,
    ): Long {
        val values = ContentValues().apply {
            put("status_id", statusId)
            put("original_index", originalIndex)
            put("fmt", fmt)
            put("quality", quality)
            put("target_max_bytes", targetMaxBytes)
            put("size_bytes", sizeBytes)
            put("file_path", filePath)
            put("sha256", sha256)
            put("created_at", System.currentTimeMillis())
            put("last_readback_status", "ok")
            put("file_state", "ok")
            put("author", author)
            put("media_type", mediaType)
            put("source_path", sourcePath)
        }
        return writableDatabase.insert("exports", null, values)
    }

    fun findReusable(statusId: String, originalIndex: Int, fmt: String, maxBytes: Long): ExportRow? {
        if (statusId.isEmpty() || originalIndex <= 0) return null
        readableDatabase.query(
            "exports",
            null,
            "status_id=? AND original_index=? AND fmt=? AND target_max_bytes=? AND file_state='ok'",
            arrayOf(statusId, originalIndex.toString(), fmt, maxBytes.toString()),
            null,
            null,
            "id DESC",
            "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            return row(c)
        }
    }

    fun list(): List<ExportRow> {
        val out = ArrayList<ExportRow>()
        readableDatabase.query("exports", null, null, null, null, null, "id DESC").use { c ->
            while (c.moveToNext()) out.add(row(c))
        }
        return out
    }

    fun markMissing(id: Long) {
        val v = ContentValues().apply {
            put("file_state", "file_removed")
            put("last_readback_status", "missing")
        }
        writableDatabase.update("exports", v, "id=?", arrayOf(id.toString()))
    }

    fun clear() {
        writableDatabase.delete("exports", null, null)
    }

    private fun row(c: android.database.Cursor): ExportRow = ExportRow(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        statusId = c.getString(c.getColumnIndexOrThrow("status_id")),
        originalIndex = c.getInt(c.getColumnIndexOrThrow("original_index")),
        fmt = c.getString(c.getColumnIndexOrThrow("fmt")),
        quality = c.getString(c.getColumnIndexOrThrow("quality")),
        targetMaxBytes = c.getLong(c.getColumnIndexOrThrow("target_max_bytes")),
        sizeBytes = c.getLong(c.getColumnIndexOrThrow("size_bytes")),
        filePath = c.getString(c.getColumnIndexOrThrow("file_path")),
        sha256 = c.getString(c.getColumnIndexOrThrow("sha256")),
        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
        lastReadbackStatus = c.getString(c.getColumnIndexOrThrow("last_readback_status")),
        fileState = c.getString(c.getColumnIndexOrThrow("file_state")),
        author = c.getString(c.getColumnIndexOrThrow("author")),
        mediaType = c.getString(c.getColumnIndexOrThrow("media_type")),
        sourcePath = c.getString(c.getColumnIndexOrThrow("source_path")),
    )
}
