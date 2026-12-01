package com.digieye.accessibility

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A bounded, app-private error journal that can be read without a working backend. */
internal class DebugErrors(context: Context) : SQLiteOpenHelper(
    context, File(context.noBackupFilesDir,"diagnostic-errors.db").absolutePath,null,1
) {
    @Volatile var currentSession = ""
        private set
    @Synchronized fun track(session: String, active: Boolean) {
        if (active) currentSession = session else if (currentSession == session) currentSession = ""
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE errors (id INTEGER PRIMARY KEY, at INTEGER, session TEXT, detail TEXT)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    fun append(session: String, detail: String) {
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val row = db.insertOrThrow("errors", null, ContentValues().apply {
                    put("at", System.currentTimeMillis())
                    put("session", session.take(100))
                    put("detail", detail.take(16000))
                })
                db.delete("errors","id <= ?",arrayOf((row - 512).toString()))
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        } catch (e: android.database.sqlite.SQLiteException) {
            // Reporting an unavailable journal must not interrupt the phone operation.
            Log.e("DigiEyeDiagnostics","Could not save error record: " + e.javaClass.simpleName)
        }
    }

    fun recent(before: Long): String {
        val rows = JSONArray()
        readableDatabase.rawQuery("SELECT id,at,session,detail FROM errors WHERE id < ? ORDER BY id DESC LIMIT 25",
            arrayOf((if (before > 0) before else Long.MAX_VALUE).toString())).use { c ->
            while (c.moveToNext()) rows.put(JSONObject().put("id",c.getLong(0)).put("at",c.getLong(1))
                .put("session",c.getString(2)).put("detail",c.getString(3)))
        }
        return rows.toString()
    }

    companion object {
        private var instance: DebugErrors? = null
        @Synchronized fun get(context: Context): DebugErrors =
            instance ?: DebugErrors(context.applicationContext).also { instance = it }
    }
}
