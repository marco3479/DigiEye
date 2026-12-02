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

    fun check(args: JSONObject): String {
        val names = args.getJSONArray("names")
        require(names.length() in 1..30) { "Choose between one and thirty named contacts." }
        val titles = tones().associate { it.second to it.first }
        return JSONArray().apply {
            for (index in 0 until names.length()) {
                val name = names.getString(index).trim()
                require(name.isNotBlank()) { "A contact name is missing." }
                val result = JSONObject().put("name", name)
                resolver.query(Contacts.CONTENT_URI, arrayOf(Contacts.CUSTOM_RINGTONE),
                    "${Contacts.DISPLAY_NAME} = ? COLLATE NOCASE", arrayOf(name), null)?.use { cursor ->
                    when (cursor.count) {
                        0 -> result.put("status", "not_found")
                        1 -> {
                            cursor.moveToFirst()
                            val uri = cursor.getString(0)
                            when {
                                uri == null -> result.put("status", "phone_default")
                                uri.isEmpty() -> result.put("status", "silent")
                                else -> {
                                    val title = titles[uri] ?: titles[uri.substringBefore('?')]
                                    result.put("status", "custom")
                                    if (title != null) result.put("tone", title)
                                }
                            }
                        }
                        else -> result.put("status", "ambiguous")
                    }
                } ?: error("Contacts are unavailable.")
                put(result)
            }
        }.toString()
    }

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

    private fun contactRows(): List<JSONObject> {
        val columns = arrayOf(Contacts._ID, Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME, Contacts.CUSTOM_RINGTONE, Contacts.HAS_PHONE_NUMBER)
        return resolver.query(Contacts.CONTENT_URI, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(JSONObject().put("id", cursor.getLong(0)).put("key", cursor.getString(1))
                    .put("name", cursor.getString(2).orEmpty()).put("previous", cursor.getString(3) ?: JSONObject.NULL)
                    .put("hasPhone", cursor.getInt(4) != 0))
            }
        } ?: error("Contacts are unavailable.")
    }

    fun prepareGroup(args: JSONObject): JSONObject {
        val catalog = tones()
        fun resolveTone(label: String) = catalog.singleOrNull { it.first.equals(label.trim(), true) }
            ?: error("Choose one unambiguous ringtone from the phone's list.")
        val target = resolveTone(args.getString("tone"))
        val keep = args.optString("preserve_tone").takeIf { it.isNotBlank() }?.let { resolveTone(it) }
        require(keep == null || keep.second != target.second) { "Choose a different tone to preserve." }
        val rows = contactRows()
        val members = JSONArray()
        val protected = JSONArray()
        val existing = JSONArray()
        val known = catalog.map { it.second.substringBefore('?') }.toSet()
        val names = rows.groupingBy { it.getString("name").trim().lowercase() }.eachCount()
        var skipped = 0
        for (row in rows) {
            val name = row.getString("name").trim()
            val previous = row.optString("previous").substringBefore('?')
            when {
                !row.getBoolean("hasPhone") || name.none { it.isLetter() } || names[name.lowercase()] != 1 || row.optString("key").isBlank() -> skipped++
                previous == keep?.second?.substringBefore('?') -> protected.put(row)
                previous == target.second.substringBefore('?') -> existing.put(row)
                keep != null && !row.isNull("previous") && previous.isNotEmpty() && previous !in known -> skipped++
                else -> members.put(row)
            }
        }
        return JSONObject().put("tone", target.first).put("uri", target.second).put("members", members)
            .put("protectedTone", keep?.first.orEmpty()).put("protectedCount", protected.length()).put("protected", protected)
            .put("already", existing.length()).put("existing", existing).put("skipped", skipped)
    }

    fun applyGroup(plan: JSONObject): String {
        val tone = plan.getString("uri")
        val members = plan.getJSONArray("members")
        var verifiedWrites = 0
        var conflict = false
        // Stay below Android provider transaction limits. A stale precondition
        // rolls back its chunk; leave the remaining snapshot untouched.
        for (start in 0 until members.length() step 25) {
            val chunk = JSONArray()
            for (i in start until minOf(start + 25, members.length())) chunk.put(members.getJSONObject(i))
            try { applyBatch(chunk, tone) }
            catch (error: android.content.OperationApplicationException) {
                android.util.Log.w("DigiEye", "Contact ringtone batch precondition failed", error)
                conflict = true
                break
            }
            verifiedWrites += chunk.length()
        }
        val final = contactRows().associateBy { it.getLong("id") }
        fun matches(row: JSONObject, expected: String): Boolean {
            val after = final[row.getLong("id")] ?: return false
            return after.optString("key") == row.optString("key") && after.getString("name") == row.getString("name") &&
                after.optString("previous") == expected
        }
        val changed = (0 until verifiedWrites).count { matches(members.getJSONObject(it), tone) }
        fun unchanged(rows: JSONArray) = (0 until rows.length()).count {
            val row = rows.getJSONObject(it)
            matches(row, row.optString("previous"))
        }
        val kept = unchanged(plan.getJSONArray("protected"))
        val already = unchanged(plan.getJSONArray("existing"))
        val skipped = plan.getInt("skipped")
        val total = members.length() + plan.getInt("already") + plan.getInt("protectedCount") + skipped
        val unresolved = total - changed - kept - already - skipped
        return "Verified against $total contacts in the reviewed snapshot: $changed changed to " + plan.getString("tone") +
            ", $kept kept on the protected tone, $already already assigned, $skipped skipped, $unresolved uncompleted or unverified. Phone default untouched." +
            (if (conflict) " Contacts changed during review; stopped applying the batch." else "")
    }

    fun apply(plan: JSONObject): String {
        val members = plan.getJSONArray("members")
        applyBatch(members, plan.getString("uri"))
        return "Verified " + plan.getString("tone") + " for " + members.length() + " contacts."
    }

    private fun applyBatch(members: JSONArray, tone: String) {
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
    }
}
