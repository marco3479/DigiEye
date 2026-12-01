package com.digieye.accessibility

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/** Private to this Android user. A topic and label identify a fact across corrections. */
internal class PersonalMemory(context: Context) : SQLiteOpenHelper(context, "digi-memory.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE memories(topic TEXT COLLATE NOCASE, label TEXT COLLATE NOCASE, detail TEXT NOT NULL, updated INTEGER NOT NULL, PRIMARY KEY(topic,label))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun perform(args: JSONObject): String {
        val action = args.getString("action")
        val topic = args.optString("topic").trim()
        val label = args.optString("label").trim()
        require(topic.length <= 80 && label.length <= 120)
        if (action == "save" || action == "forget") {
            require(topic.isNotEmpty() && label.isNotEmpty()) { "Give the topic and label of the memory." }
            if (action == "forget") {
                val changed = writableDatabase.delete("memories", "topic=? AND label=?", arrayOf(topic,label))
                return if (changed > 0) "Forgot that memory." else "No matching memory."
            }
            val detail = args.getString("detail").trim()
            require(detail.length in 1..1200) { "Save one concise fact at a time." }
            require(!Regex("\\b(password|passcode|pin code|recovery phrase|api key|verification code)\\b", RegexOption.IGNORE_CASE)
                .containsMatchIn("$label $detail")) { "Keep passwords and verification codes out of personal memory." }
            val values = ContentValues().apply {
                put("topic",topic); put("label",label); put("detail",detail); put("updated",System.currentTimeMillis())
            }
            check(writableDatabase.replaceOrThrow("memories",null,values) != -1L)
            return "Memory saved under $topic, $label."
        }
        require(action == "recall")
        val query = args.optString("query").trim()
        val page = args.optInt("page",1)
        require(query.length <= 160 && page in 1..100000)
        val rows = JSONArray()
        readableDatabase.rawQuery("""SELECT topic,label,detail FROM memories
            WHERE (?='' OR topic=?) AND instr(lower(topic || ' ' || label || ' ' || detail),lower(?))>0
            ORDER BY updated DESC,topic,label LIMIT 9 OFFSET ?""", arrayOf(topic,topic,query,((page-1)*8).toString())).use { c ->
            while (c.moveToNext()) rows.put(JSONObject().put("topic",c.getString(0)).put("label",c.getString(1)).put("detail",c.getString(2)))
        }
        val more = rows.length() > 8
        if (more) rows.remove(8)
        return JSONObject().put("memories",rows).put("more",more).toString()
    }
}
