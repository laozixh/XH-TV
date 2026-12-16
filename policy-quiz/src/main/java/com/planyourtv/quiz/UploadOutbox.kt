package com.planyourtv.quiz

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import androidx.annotation.VisibleForTesting

/**
 * Durable, transport-only upload queue.
 *
 * Every row is an opaque payload plus a `(kind, dedupe_key)` identity. The
 * queue knows nothing about what is being uploaded: it never parses business
 * fields, never inspects the JSON, and never decides retry outcomes. Writers
 * enqueue first (ready = 0) and only flip a row to ready = 1 once the payload
 * is complete, so a crash between "we have a result" and "the payload is
 * finished" cannot upload a half row.
 *
 * This module is part of the open-source PlanYourTV tree, so the schema is
 * deliberately generic: kind names and payload contents live in closed-source
 * product code, while this table is just a durable outbox any feature may use.
 * Rows are removed by the writer after a successful upload, or when the
 * upload is rejected permanently. A row that never becomes ready (writer crash
 * mid-finalize) is released by [sweepOrphans] after a grace period so a lost
 * finalize cannot strand the queue forever.
 */
object UploadOutbox {
    private const val TAG = "UploadOutbox"
    private const val TABLE = "upload_outbox"
    private const val DB_NAME = "upload_outbox.db"
    private const val DB_VERSION = 1

    private val lock = Any()
    @Volatile private var helper: Helper? = null

    /** One durable row. [payload] stays opaque to this class. */
    data class Entry(
        val id: Long,
        val kind: String,
        val dedupeKey: String,
        val payload: String,
        val ready: Boolean,
        val createdAtMs: Long,
        val nextAttemptAtMs: Long,
        val attempts: Int,
        val lastError: String?,
    )

    fun init(context: Context): Boolean = initDb(context, DB_NAME)

    @VisibleForTesting
    fun initForTest(context: Context, dbName: String): Boolean = initDb(context, dbName)

    private fun initDb(context: Context, dbName: String): Boolean = synchronized(lock) {
        if (helper?.dbName == dbName) return true
        helper?.close()
        helper = null
        return runCatching {
            helper = Helper(context.applicationContext, dbName)
            helper!!.writableDatabase
            true
        }.getOrElse { error ->
            Log.e(TAG, "outbox init failed", error)
            helper = null
            false
        }
    }

    @VisibleForTesting
    fun closeForTest() = synchronized(lock) {
        helper?.close()
        helper = null
    }

    fun isReady(): Boolean = helper != null

    /**
     * First phase: remember that [dedupeKey] exists before the payload is final.
     * Re-enqueuing the same key is idempotent and never downgrades a ready row.
     */
    fun enqueue(
        kind: String,
        dedupeKey: String,
        payload: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(lock) {
        if (kind.isBlank() || dedupeKey.isBlank()) return false
        val db = database() ?: return false
        return runCatching {
            val values = ContentValues().apply {
                put("kind", kind)
                put("dedupe_key", dedupeKey)
                put("payload", payload)
                put("ready", 0)
                put("created_at_ms", nowMs)
                put("next_attempt_at_ms", 0L)
                put("attempts", 0)
                putNull("last_error")
            }
            db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE) >= 0
        }.onFailure { Log.e(TAG, "enqueue failed", it) }.getOrDefault(false)
    }

    /**
     * Second phase: replace the placeholder with the final payload and mark the
     * row uploadable. Safe to call again on retry: the payload is expected to be
     * identical, and attempts/backoff are preserved so a crash right after a
     * failed attempt does not reset the retry budget.
     */
    fun finalize(
        kind: String,
        dedupeKey: String,
        payload: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(lock) {
        if (kind.isBlank() || dedupeKey.isBlank()) return false
        val db = database() ?: return false
        return runCatching {
            val updated = db.update(
                TABLE,
                ContentValues().apply {
                    put("payload", payload)
                    put("ready", 1)
                },
                "kind = ? AND dedupe_key = ?",
                arrayOf(kind, dedupeKey),
            )
            if (updated > 0) return@runCatching true
            val values = ContentValues().apply {
                put("kind", kind)
                put("dedupe_key", dedupeKey)
                put("payload", payload)
                put("ready", 1)
                put("created_at_ms", nowMs)
                put("next_attempt_at_ms", 0L)
                put("attempts", 0)
                putNull("last_error")
            }
            db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE) >= 0
        }.onFailure { Log.e(TAG, "finalize failed", it) }.getOrDefault(false)
    }

    /** Rows of [kind] whose retry time has come, oldest first. */
    fun due(
        kind: String,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 20,
    ): List<Entry> = synchronized(lock) {
        val db = database() ?: return emptyList()
        runCatching {
            val rows = mutableListOf<Entry>()
            db.rawQuery(
                "SELECT id, kind, dedupe_key, payload, ready, created_at_ms, " +
                    "next_attempt_at_ms, attempts, last_error FROM $TABLE " +
                    "WHERE kind = ? AND ready = 1 AND next_attempt_at_ms <= ? " +
                    "ORDER BY id ASC LIMIT ?",
                arrayOf(kind, nowMs.toString(), limit.coerceIn(1, 100).toString()),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    rows += Entry(
                        id = cursor.getLong(0),
                        kind = cursor.getString(1),
                        dedupeKey = cursor.getString(2),
                        payload = cursor.getString(3),
                        ready = cursor.getInt(4) != 0,
                        createdAtMs = cursor.getLong(5),
                        nextAttemptAtMs = cursor.getLong(6),
                        attempts = cursor.getInt(7),
                        lastError = if (cursor.isNull(8)) null else cursor.getString(8),
                    )
                }
            }
            rows
        }.onFailure { Log.e(TAG, "query due failed", it) }.getOrDefault(emptyList())
    }

    /** Records one failed attempt and schedules the next one. */
    fun markAttempt(
        id: Long,
        nextAttemptAtMs: Long,
        error: String?,
    ): Boolean = synchronized(lock) {
        val db = database() ?: return false
        runCatching {
            db.update(
                TABLE,
                ContentValues().apply {
                    put("attempts", 1 + attemptsOf(db, id))
                    put("next_attempt_at_ms", nextAttemptAtMs)
                    put("last_error", error?.take(500))
                },
                "id = ?",
                arrayOf(id.toString()),
            ) > 0
        }.onFailure { Log.e(TAG, "mark attempt failed", it) }.getOrDefault(false)
    }

    private fun attemptsOf(db: SQLiteDatabase, id: Long): Int =
        db.rawQuery("SELECT attempts FROM $TABLE WHERE id = ?", arrayOf(id.toString()))
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Removes one row after a successful or permanently rejected upload. */
    fun remove(id: Long): Boolean = synchronized(lock) {
        val db = database() ?: return false
        runCatching {
            db.delete(TABLE, "id = ?", arrayOf(id.toString())) > 0
        }.onFailure { Log.e(TAG, "remove failed", it) }.getOrDefault(false)
    }

    /**
     * Releases rows whose finalize never happened. The payload placeholder is
     * kept as-is: the writer is gone, and uploading the placeholder is the only
     * chance to tell the server "this round finished" at all. A null-grant body
     * still mirrors the round; the server treats granted seconds as 0.
     */
    fun sweepOrphans(nowMs: Long, graceMs: Long): Int = synchronized(lock) {
        val db = database() ?: return 0
        runCatching {
            db.update(
                TABLE,
                ContentValues().apply { put("ready", 1) },
                "ready = 0 AND created_at_ms <= ?",
                arrayOf((nowMs - graceMs).toString()),
            )
        }.onFailure { Log.e(TAG, "sweep orphans failed", it) }.getOrDefault(0)
    }

    /**
     * Drops rows, ready or not. Used when the owner unbinds the device.
     * [kind] limits the delete to one feature's rows; null clears everything.
     */
    fun clear(kind: String? = null): Boolean = synchronized(lock) {
        val db = database() ?: return false
        runCatching {
            if (kind == null) {
                db.delete(TABLE, null, null) >= 0
            } else {
                db.delete(TABLE, "kind = ?", arrayOf(kind)) >= 0
            }
        }.onFailure { Log.e(TAG, "clear failed", it) }
            .getOrDefault(false)
    }

    fun pendingCount(kind: String? = null): Int = synchronized(lock) {
        val db = database() ?: return 0
        runCatching {
            val where = if (kind == null) "" else " WHERE kind = ?"
            val args = if (kind == null) emptyArray() else arrayOf(kind)
            db.rawQuery("SELECT COUNT(*) FROM $TABLE$where", args)
                .use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }.onFailure { Log.e(TAG, "pending count failed", it) }.getOrDefault(0)
    }

    private fun database(): SQLiteDatabase? = helper?.let {
        runCatching { it.writableDatabase }
            .onFailure { error -> Log.e(TAG, "open outbox failed", error) }
            .getOrNull()
    }

    private class Helper(context: Context, val dbName: String) :
        SQLiteOpenHelper(context, dbName, null, DB_VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE $TABLE (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "kind TEXT NOT NULL, " +
                    "dedupe_key TEXT NOT NULL, " +
                    "payload TEXT NOT NULL, " +
                    "ready INTEGER NOT NULL DEFAULT 0, " +
                    "created_at_ms INTEGER NOT NULL, " +
                    "next_attempt_at_ms INTEGER NOT NULL DEFAULT 0, " +
                    "attempts INTEGER NOT NULL DEFAULT 0, " +
                    "last_error TEXT, " +
                    "UNIQUE(kind, dedupe_key))",
            )
            db.execSQL(
                "CREATE INDEX idx_upload_outbox_due ON $TABLE " +
                    "(kind, ready, next_attempt_at_ms)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Version 1 is the only schema so far; a future change must migrate
            // rows instead of dropping them (an outbox drop loses uploads).
        }
    }
}