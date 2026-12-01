package com.digieye.accessibility

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.media.RingtoneManager
import android.provider.ContactsContract
import android.provider.ContactsContract.Contacts
import org.json.JSONArray
import org.json.JSONObject

internal class ContactRingtones(private val context: Context) {
    private val resolver get() = context.contentResolver

    private fun tones(): List<Pair<String,String>> {
        val manager = RingtoneManager(context)
        manager.setType(RingtoneManager.TYPE_RINGTONE)
        return manager.cursor.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX) ?: continue
                    val uri = manager.getRingtoneUri(cursor.position) ?: continue
                    add(title to uri.toString())
                }
            }
        }
    }

    fun list() = JSONArray(tones().map { it.first }.distinct()).toString()

    fun prepare(args: JSONObject): JSONObject {
        val requested = args.getJSONArray("names")
        require(requested.length() in 1..30) { "Choose between one and thirty named contacts." }
        val tone = tones().singleOrNull { it.first.equals(args.getString("tone"),true) }
            ?: error("Choose one unambiguous ringtone from the phone's ringtone list.")
        val members = JSONArray()
        val seen = mutableSetOf<String>()
        for (index in 0 until requested.length()) {
            val name = requested.getString(index).trim()
            require(name.isNotBlank())
            resolver.query(Contacts.CONTENT_URI, arrayOf(Contacts._ID, Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME, Contacts.CUSTOM_RINGTONE),
                "${Contacts.DISPLAY_NAME} = ? COLLATE NOCASE", arrayOf(name), null)?.use { cursor ->
                check(cursor.count == 1 && cursor.moveToFirst()) { "Could not uniquely match $name. No ringtones changed." }
                if (seen.add(cursor.getString(1))) members.put(JSONObject().put("id",cursor.getLong(0)).put("key",cursor.getString(1))
                    .put("name",cursor.getString(2)).put("previous",cursor.getString(3) ?: JSONObject.NULL))
            } ?: error("Contacts are unavailable.")
        }
        return JSONObject().put("tone",tone.first).put("uri",tone.second).put("members",members)
    }

    fun apply(plan: JSONObject): String {
        val members = plan.getJSONArray("members")
        val tone = plan.getString("uri")
        val ops = arrayListOf<ContentProviderOperation>()
        for (index in 0 until members.length()) {
            val m = members.getJSONObject(index)
            val target = ContentUris.withAppendedId(Contacts.CONTENT_URI,m.getLong("id"))
            ops.add(ContentProviderOperation.newAssertQuery(target).withValue(Contacts.LOOKUP_KEY,m.getString("key"))
                .withValue(Contacts.DISPLAY_NAME,m.getString("name"))
                .withValue(Contacts.CUSTOM_RINGTONE,if (m.isNull("previous")) null else m.getString("previous")).withExpectedCount(1).build())
            ops.add(ContentProviderOperation.newUpdate(target).withValue(Contacts.CUSTOM_RINGTONE,tone).withExpectedCount(1).build())
            ops.add(ContentProviderOperation.newAssertQuery(target).withValue(Contacts.CUSTOM_RINGTONE,tone).withExpectedCount(1).build())
        }
        resolver.applyBatch(ContactsContract.AUTHORITY,ops)
        return "Verified " + plan.getString("tone") + " for " + members.length() + " contacts."
    }
}
