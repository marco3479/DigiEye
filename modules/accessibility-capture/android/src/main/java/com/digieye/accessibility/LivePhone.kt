package com.digieye.accessibility

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.SmsManager
import com.digieye.adapters.CalendarAdapter
import com.digieye.adapters.ContactsAdapter
import com.digieye.adapters.SmsAdapter
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File

@Suppress("DEPRECATION")
private fun submitSms(number: String, message: String) {
    val sms = SmsManager.getDefault()
    sms.sendMultipartTextMessage(number, null, sms.divideMessage(message), null, null)
}

class LivePhone(
    private val context: Context,
    private val dial: (Uri, android.os.Bundle) -> Unit = com.digieye.adapters.carrierDialer(context),
    private val sendSms: (String, String) -> Unit = ::submitSms
) {
    private val memoryStore = lazy { PersonalMemory(context) }
    private val memories by memoryStore
    fun closeMemory() { if (memoryStore.isInitialized()) memories.close() }
    private val home = HomeFiles(File(context.filesDir, "digieye-home"))
    private val settingsPages = SettingsPages(context)
    private val apps = com.digieye.adapters.AppLauncherAdapter(context)
    private val contacts = ContactsAdapter(context)
    private val prefs = context.getSharedPreferences("live_workspace", Context.MODE_PRIVATE)
    private val backend by lazy { PhoneBackend(context) }
    private val directory = File(context.filesDir, "voice-memos")
    private var recorder: SpokenMemo? = null
    private var recording: File? = null

    private fun savedMemo(id: String): File {
        require(id.matches(Regex("memo-[0-9A-Za-z_-]+[.]m4a"))) { "Choose a saved recording." }
        val file = File(directory, id)
        require(file.isFile && file != recording) { "That recording is unavailable." }
        return file
    }

    fun memoForPlayback(id: String): File = savedMemo(id.ifEmpty {
        prefs.getString("newestMemo", null) ?: directory.listFiles().orEmpty()
            .filter { it != recording && it.name.matches(Regex("memo-[0-9A-Za-z_-]+[.]m4a")) && it.isFile }
            .maxByOrNull { it.lastModified() }?.name ?: error("There is no saved recording to play.")
    })

    fun speech(message: String): ByteArray {
        val json = JSONObject(request("speech", JSONObject().put("text", message).toString()))
        return android.util.Base64.decode(json.getString("audio"), android.util.Base64.DEFAULT)
    }

    fun readNotes(): String = prefs.getString("notes", null) ?: "{}"
    fun saveNotes(value: String) { check(prefs.edit().putString("notes", value).commit()) }

    fun paired(): Boolean = File(context.filesDir, "live-device").isFile || File(context.filesDir,"cloud-device").isFile
    fun request(path: String, input: String): String {
        val token = File(context.filesDir,"cloud-device").takeIf {it.isFile}?.readText()?.let {"cloud:"+it.trim()} ?: File(context.filesDir, "live-device").takeIf { it.isFile }?.readText()?.trim()
            ?: error("Pair the phone with your DigiEye computer first.")
        var largeMemo: File? = null
        val body = when (path) {
            "session", "session-after-memo", "session-after-memo-es" -> {
                val locked = context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked
                val entries = if (locked) null else try {
                    JSONObject(memories.perform(JSONObject().put("action","recall"))).getJSONArray("memories")
                } catch (_: android.database.sqlite.SQLiteException) { null }
                if (entries == null || entries.length() == 0) input.toRequestBody("application/sdp".toMediaType())
                else JSONObject().put("sdp",input).put("memories",entries).toString().toRequestBody("application/json".toMediaType())
            }
            "status", "speech", "session-continue", "review-reply", "lookup", "script", "history", "coding", "provider", "connect" -> input.toRequestBody("application/json".toMediaType())
            "transcribe" -> {
                val file = savedMemo(JSONObject(input).getString("id"))
                require(file.length() <= 24L * 1024 * 1024) { "This memo exceeds the transcription size limit." }
                require(hasAudibleSignal(file)) { "No audible signal in this recording. Your memo is saved." }
                if (backend.online && file.length()>4_000_000L) largeMemo=file
                file.asRequestBody("audio/mp4".toMediaType())
            }
            else -> error("Unknown backend operation.")
        }
        return (largeMemo?.let { backend.uploadMemo(it,token) } ?: backend.execute(path, body, token, OfflineWake.name(context))).use { response ->
            if (!response.isSuccessful) {
                val reason = runCatching { JSONObject(response.body?.string() ?: "{}").optString("error") }.getOrNull()
                error(reason?.takeIf { it.isNotBlank() } ?: "DigiEye backend returned ${response.code}.")
            }
            response.body?.string() ?: error("Empty response from the DigiEye backend.")
        }
    }

    @Synchronized fun startMemo(onFinish: () -> Unit = {}): String {
        check(recorder == null) { "Already recording." }
        check(directory.isDirectory || directory.mkdirs())
        val file = File.createTempFile("memo-", ".m4a", directory)
        try {
            val english = OfflineWake.load(context)
            val spanish = try { OfflineWake.load(context,true) } catch (error:Exception) { english.close(); throw error }
            val next = SpokenMemo(file,english,spanish,onFinish,OfflineWake.name(context))
            next.start {
                val attrs = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                val cue = android.media.MediaPlayer.create(context, R.raw.memo_ready, attrs, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE)
                if (cue != null) {
                    val played = java.util.concurrent.CountDownLatch(1)
                    try {
                        cue.setOnCompletionListener { played.countDown() }
                        cue.setOnErrorListener { _, _, _ -> played.countDown(); true }
                        if (android.os.Build.VERSION.SDK_INT >= 28) DigiEyeOutput.device(context)?.let { cue.setPreferredDevice(it) }
                        cue.start()
                        played.await((cue.duration + 350).toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
                    } finally { cue.release() }
                }
            }
            recorder = next
            recording = file
            runCatching { com.digieye.voice.AudioCues().apply { this.context = this@LivePhone.context }.playListeningTone() }
            return "Recording. Say “Stop recording” to save."
        } catch (e: Exception) { file.delete(); throw e }
    }

    @Synchronized fun finishMemo(): String {
        val id = checkNotNull(recording) { "There is no active recording to save." }.name
        val active = checkNotNull(recorder)
        return JSONObject().put("id", id).put("message", stopMemo()).put("endedInSpanish", active.endedInSpanish).toString()
    }

    @Synchronized fun stopMemo(): String {
        val current = recorder ?: return "No recording is active."
        val file = checkNotNull(recording)
        try {
            current.stop()
            check(file.length() > 0)
            check(prefs.edit().putString("lastMemo", file.name).putString("newestMemo", file.name).commit())
            return if (runCatching { storeTranscript(file, current.text) }.isSuccess) "Recording saved on this phone."
                else "Recording saved. The transcript could not be stored."
        } catch (e: Exception) {
            if (file.length() == 0L) file.delete()
            throw e
        } finally { recorder = null; recording = null }
    }

    private fun storeTranscript(file: File, text: String, cloud: Boolean = false) {
        val folder = File(context.filesDir, "memo-transcripts")
        check(folder.isDirectory || folder.mkdirs())
        val target = android.util.AtomicFile(File(folder, file.nameWithoutExtension + (if (cloud) ".cloud.txt" else ".txt")))
        val stream = target.startWrite()
        try { stream.write(text.toByteArray()); target.finishWrite(stream) }
        catch (e: Exception) { target.failWrite(stream); throw e }
    }

    private fun open(intent: Intent) { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    fun tool(name: String, args: JSONObject): String {
        val who = args.optString("name").trim()
        fun matches() = contacts.searchByName(who)
        fun exact() = matches().let { list -> list.filter { it.displayName.equals(who, true) }.ifEmpty { list } }
        return when (name) {
            "battery" -> DeviceFacts(context).read("battery").toString()
            "device_api" -> DeviceFacts(context).read(args.optString("source","list")).toString()
            "ringtone_group_prepare" -> ContactRingtones(context).prepareGroup(args).toString()
            "ringtone_group_apply" -> ContactRingtones(context).applyGroup(args)
            "ringtone_list" -> ContactRingtones(context).list()
            "ringtone_check" -> ContactRingtones(context).check(args)
            "ringtone_prepare" -> ContactRingtones(context).prepare(args).toString()
            "ringtone_apply" -> ContactRingtones(context).apply(args)
            "memory" -> memories.perform(args)
            "installed_social" -> JSONObject().apply {
                for ((app,packages) in DigiEyeNotificationListener.apps) put(app,packages.any { context.packageManager.getLaunchIntentForPackage(it) != null })
            }.toString()
            "app_notifications" -> DigiEyeNotificationListener.previews(args.getString("app"))
            "recent_calls" -> {
                val rows = org.json.JSONArray()
                context.contentResolver.query(android.provider.CallLog.Calls.CONTENT_URI,
                    arrayOf("name","number","date","type"), null,null,"date DESC")?.use { c ->
                    while (rows.length() < 10 && c.moveToNext()) rows.put(JSONObject()
                        .put("name",c.getString(0).orEmpty()).put("number",c.getString(1).orEmpty())
                        .put("time",java.text.DateFormat.getDateTimeInstance().format(java.util.Date(c.getLong(2))))
                        .put("type",c.getInt(3)))
                }
                rows.toString()
            }
            "settings" -> settingsPages.run(args)
            "home_files" -> home.perform(args)
            "apps" -> when (args.getString("action")) {
                "list" -> apps.listApps()
                "open" -> {
                    require(who.isNotBlank()) { "Which app would you like to open?" }
                    apps.launchApp(who)
                }
                "android_home" -> {
                    open(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
                    "Opened the Android Home screen."
                }
                else -> error("Unknown app action.")
            }
            "list_memos" -> {
                val date = java.text.DateFormat.getDateTimeInstance()
                val files = directory.listFiles().orEmpty()
                    .filter { it.isFile && it.name.startsWith("memo-") && it.extension == "m4a" && it != recording }
                    .sortedByDescending { it.lastModified() }
                org.json.JSONArray().apply { files.take(30).forEach {
                    put(JSONObject().put("id", it.name).put("recorded", date.format(java.util.Date(it.lastModified()))))
                } }.toString()
            }
            "select_memo" -> {
                val id = savedMemo(args.getString("id")).name
                check(prefs.edit().putString("lastMemo", id).commit())
                "Recording selected for transcription."
            }
            "store_memo_transcript" -> {
                storeTranscript(savedMemo(args.getString("id")), args.getString("text"), true)
                "Transcript saved with this recording."
            }
            "memo_transcript", "memo_offline_draft" -> {
                val id = if (args.has("id")) args.getString("id") else prefs.getString("lastMemo", null)
                val file = savedMemo(id ?: error("Record and save a memo first."))
                val folder = File(context.filesDir,"memo-transcripts")
                val text = File(folder,file.nameWithoutExtension+".cloud.txt").takeIf { name != "memo_offline_draft" && it.length()>0 }
                    ?: File(folder,file.nameWithoutExtension+".txt")
                when {
                    !text.isFile -> "This recording has no stored transcript. You can request cloud transcription."
                    else -> text.readText().ifBlank { "No speech was recognized in this recording." }
                }
            }
            "selected_memo" -> {
                val file = savedMemo(args.optString("id").ifEmpty { prefs.getString("lastMemo", null) ?: error("Record and save a memo first.") })
                val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(file.lastModified()))
                val transcript = File(File(context.filesDir, "memo-transcripts"), file.nameWithoutExtension + ".txt")
                JSONObject().put("id", file.name).put("recorded", date).put("hasCloudTranscript", File(transcript.parentFile,file.nameWithoutExtension+".cloud.txt").length()>0).put("hasTranscript", transcript.length() > 0).toString()
            }
            "agenda" -> CalendarAdapter(context).getEventsToday()
            "inbox" -> SmsAdapter(context, contacts).readInbox()
            "whatsapp_notifications" -> DigiEyeNotificationListener.whatsAppPreviews()
            "resolve" -> {
                val recipient = args.getString("recipient").trim()
                val number = if (recipient.matches(Regex("[+0-9() .-]+"))) recipient
                    else contacts.searchByName(recipient).let { found ->
                        val selected = found.filter { it.displayName.equals(recipient, true) }.ifEmpty { found }
                        require(selected.size == 1) { "Give one unique contact name or a phone number." }
                        contacts.phoneNumbersFor(selected)
                    }.distinctBy { android.telephony.PhoneNumberUtils.normalizeNumber(it.number) }.let { numbers ->
                        require(numbers.size == 1) { if (numbers.isEmpty()) "No matching number. Give the full number." else "Several numbers match. Specify the exact number: " + numbers.joinToString { "${it.label} ${it.number}" } }
                        numbers.single().number
                    }
                normalize(number)
            }
            "create_contact" -> {
                val number = args.optString("number").trim()
                val email = args.optString("email").trim()
                require(who.isNotBlank() && (number.isNotBlank() || email.isNotBlank())) { "Give a name and a phone number or email." }
                if (number.isNotBlank()) normalize(number)
                require(email.isBlank() || android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) { "Give a valid email address." }
                val duplicate = context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                    arrayOf("_id"), "display_name = ? COLLATE NOCASE", arrayOf(who), null)?.use { it.moveToFirst() } ?: error("Contacts are unavailable.")
                require(!duplicate) { "A contact with this name already exists. Ask to edit it." }
                val operations = arrayListOf(android.content.ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue("account_name", null).withValue("account_type", null).build())
                fun field(mime: String, value: String) {
                    operations.add(android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference("raw_contact_id", 0).withValue("mimetype", mime).withValue("data1", value).build())
                }
                field(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, who)
                if (number.isNotBlank()) field(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, number)
                if (email.isNotBlank()) field(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, email)
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                "Saved $who to this phone's contacts."
            }
            "prepare_contact_change" -> {
                require(who.isNotEmpty())
                val person = exact().singleOrNull() ?: error("Specify one unique contact.")
                val field = args.getString("field")
                val mime = when (field) {
                    "phone" -> ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
                    "email" -> ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE
                    else -> error("Choose a phone number or email address.")
                }
                val next = args.getString("value").trim()
                require(if (field == "phone") android.util.Patterns.PHONE.matcher(next).matches()
                    else android.util.Patterns.EMAIL_ADDRESS.matcher(next).matches()) { "Give a valid replacement value." }
                val data = ContactsContract.Data.CONTENT_URI
                val entries = mutableListOf<Pair<Long, String>>()
                context.contentResolver.query(data, arrayOf("_id", "data1"), "contact_id=? AND mimetype=?",
                    arrayOf(person.id.toString(), mime), null)?.use { cursor ->
                    while (cursor.moveToNext()) entries.add(cursor.getLong(0) to (cursor.getString(1) ?: ""))
                }
                val old = args.optString("old_value").trim()
                val entry = entries.filter { old.isEmpty() || it.second == old }.singleOrNull()
                    ?: error("Specify one existing $field value, or open the contact editor to add a field.")
                JSONObject().put("id", entry.first).put("contact", person.id).put("name", person.displayName)
                    .put("mime", mime).put("before", entry.second).put("after", next).toString()
            }
            "apply_contact_change" -> {
                val count = context.contentResolver.update(ContactsContract.Data.CONTENT_URI,
                    android.content.ContentValues().apply { put("data1", args.getString("after")) },
                    "_id=? AND contact_id=? AND mimetype=? AND data1=?", arrayOf(args.getLong("id").toString(),
                        args.getLong("contact").toString(), args.getString("mime"), args.getString("before")))
                if (count == 1) "Updated " + args.getString("name") + " to " + args.getString("after")
                else "The contact changed before confirmation. Read it again."
            }
            "contact" -> when (args.getString("action")) {
                "list" -> {
                    val page = args.optInt("page", 1)
                    val columns = arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                    val order = "display_name COLLATE LOCALIZED ASC, _id ASC"
                    context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, columns, null, null, order)?.use { rows ->
                        if (rows.count == 0) return "There are no saved contacts."
                        val pages = (rows.count + 4) / 5
                        require(page in 1..pages) { "Choose a page from 1 to $pages." }
                        rows.moveToPosition((page - 1) * 5 - 1)
                        val names = buildList { while (size < 5 && rows.moveToNext()) add(rows.getString(0) ?: "Unnamed") }
                        "Page $page of $pages. " + names.joinToString(". ")
                    } ?: error("Could not read the contacts.")
                }
                "read" -> { require(who.isNotEmpty()); contacts.getContactDetails(who) }
                "find" -> { require(who.isNotEmpty()); matches().joinToString { it.displayName }.ifEmpty { "No matching contacts." } }
                "add" -> {
                    require(who.isNotEmpty())
                    open(Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
                        .putExtra(ContactsContract.Intents.Insert.NAME, who)
                        .putExtra(ContactsContract.Intents.Insert.PHONE, args.optString("number"))
                        .putExtra(ContactsContract.Intents.Insert.EMAIL, args.optString("email")))
                    "Contact draft opened. Review and save in Contacts."
                }
                "edit" -> {
                    require(who.isNotEmpty())
                    val selected = exact()
                    require(selected.size == 1) { "Please specify one unique contact." }
                    val contact = selected.single()
                    val uri = ContactsContract.Contacts.getLookupUri(contact.id, contact.lookupKey)
                    open(Intent(Intent.ACTION_EDIT, uri))
                    "Editing ${contact.displayName} in Contacts. Review the fields and save there."
                }
                else -> error("Unknown contact operation.")
            }
            "communicate" -> {
                val number = normalize(args.getString("number"))
                val message = args.optString("message")
                when (args.getString("channel")) {
                    "call" -> {
                        val speaker = com.digieye.adapters.placeOutgoingCall(number, args.optString("route","auto"), dial)
                        HandsFreeService.instance?.outgoingCallDispatched()
                        if (speaker)
                            "Call requested for $number with speakerphone." else "Call requested for $number with private audio."
                    }
                    "sms" -> {
                        require(message.isNotBlank())
                        sendSms(number, message)
                        "Submitted to Android SMS for $number. Delivery is unverified."
                    }
                    "whatsapp" -> {
                        require(number.startsWith("+")) { "WhatsApp needs a number including its country code." }
                        val target = Uri.Builder().scheme("https").authority("wa.me").appendPath(number.drop(1)).appendQueryParameter("text", message).build()
                        open(Intent(Intent.ACTION_VIEW, target).setPackage("com.whatsapp"))
                        "WhatsApp conversation opened for $number. Its Send button completes the draft."
                    }
                    else -> error("Unknown communication channel.")
                }
            }
            "open_x" -> {
                val uri = if (args.optString("text").isBlank()) Uri.parse("https://x.com/home") else Uri.parse("https://x.com/intent/post").buildUpon().appendQueryParameter("text", args.getString("text")).build()
                val replyId = args.optString("reply_to")
                val target = if (replyId.matches(Regex("[0-9]{1,24}"))) Uri.parse("https://x.com/intent/post").buildUpon()
                    .appendQueryParameter("in_reply_to", replyId).appendQueryParameter("text", args.optString("text")).build() else uri
                open(Intent(Intent.ACTION_VIEW, target)); "Opened X for review."
            }
            else -> error("Unknown device action.")
        }
    }
    private fun normalize(number: String): String {
        val result = number.replace(Regex("[() .-]"), "")
        require(result.matches(Regex("\\+?[0-9]{3,15}"))) { "Provide a phone number with digits and an optional country code." }
        return result
    }
}
