package com.digieye.accessibility

import com.digieye.adapters.CallSpeakerStep
import com.digieye.adapters.callSpeakerStep
import android.Manifest
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.provider.ContactsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LivePhoneTest {
    @Test fun errorJournalSurvivesReopenAndRetainsTheLatest512Records() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.io.File(base.cacheDir, "error-test-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getNoBackupFilesDir() = dir }
        try {
            DebugErrors(context).use { db -> repeat(514) { db.append("session","fixture-$it") } }
            DebugErrors(context).use { db ->
                var before = 0L
                val found = mutableListOf<String>()
                do {
                    val page = org.json.JSONArray(db.recent(before))
                    for (i in 0 until page.length()) {
                        val row = page.getJSONObject(i)
                        found += row.getString("detail")
                        before = row.getLong("id")
                    }
                } while (page.length() == 25)
                assertEquals((513 downTo 2).map { "fixture-$it" },found)
            }
        } finally { dir.deleteRecursively() }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun pauseExpiresAndDoesNotEnablePreviouslyDisabledAlerts() {
        val prefs = context.getSharedPreferences("digieye_config", android.content.Context.MODE_PRIVATE)
        fun state(action: String) = JSONObject(MessageAnnouncements.control(context, action, 60)).getString("messageAnnouncements")
        try {
            assertEquals("off", state("off"))
            assertEquals("off", state("pause"))
            assertEquals("on", state("on"))
            assertEquals("paused", state("pause"))
            assertTrue(MessageAnnouncements.pausedUntil(context) > System.currentTimeMillis())
            assertEquals("paused", state("status"))
            prefs.edit().putLong("message_alerts_pause_until", System.currentTimeMillis()-1).commit()
            assertEquals("on", state("status"))
            assertEquals("paused", state("pause"))
            assertEquals("on", state("resume"))
            assertEquals(0L, MessageAnnouncements.pausedUntil(context))
        } finally { MessageAnnouncements.setEnabled(context,false) }
    }

    @Test fun ringCommandsWaitForStableSpeechAndIgnoreNegations() {
        val command = RingingCommand()
        assertNull(command.observe("answer", false, 100))
        assertNull(command.observe("don't answer", false, 400))
        assertNull(command.observe("don't answer", true, 1200))
        assertNull(command.observe("incoming call", true, 2000))
        assertNull(command.observe("answer", false, 2100))
        assertNull(command.observe("answer", false, 2500))
        assertEquals(CallDecision.ANSWER, command.observe("answer", false, 2800))
        assertNull(command.observe("answer", true, 3000))
        assertEquals(CallDecision.DECLINE, command.observe("decline", true, 3500))
    }

    @Test fun answeredCallsDefaultToSpeakerIncludingWithAHeadset() {
        val ear=android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        val speaker=android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val headset=android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        assertEquals(CallSpeakerStep.WAIT_FOR_CALL_AUDIO,callSpeakerStep(false,ear))
        assertEquals(CallSpeakerStep.WAIT_FOR_CALL_AUDIO,callSpeakerStep(true,null))
        assertEquals(CallSpeakerStep.SELECT_SPEAKER,callSpeakerStep(true,ear))
        assertEquals(CallSpeakerStep.FINISHED,callSpeakerStep(true,speaker))

        assertEquals(CallSpeakerStep.SELECT_SPEAKER,callSpeakerStep(true,headset))
    }

    @Test fun recognizeSpokenMemoEndingsWithoutMistakingDictationForACommand() {
        // Synthetic 16 kHz mono PCM with two seconds of silence between the three sentences.
        val model = OfflineWake.load(context)
        val recognizer = org.vosk.Recognizer(model, 16000f)
        val decisions = mutableListOf<Pair<String, Boolean>>()
        fun endpoint(json: String) {
            val text = JSONObject(json).optString("text")
            if (text.isNotBlank()) decisions.add(text to (SpokenMemo.finishSample(json, true) != null))
        }
        try {
            recognizer.setWords(true)
            instrumentation.context.assets.open("memo_finish_phrases.wav").use { input ->
                java.io.DataInputStream(input).readFully(ByteArray(44))
                val block = ByteArray(3200)
                while (true) {
                    val count = input.read(block)
                    if (count < 0) break
                    if (recognizer.acceptWaveForm(block, count)) endpoint(recognizer.result)
                }
                endpoint(recognizer.finalResult)
            }
            assertEquals(decisions.toString(), listOf(false, true, true), decisions.map { it.second })
        } finally { recognizer.close(); model.close() }
    }

    @Test fun spanishMemoStopsOnACommandAfterDictation() {
        OfflineWake.load(context,true).use { model ->
            org.vosk.Recognizer(model,16000f).use { decoder ->
                decoder.setWords(true)
                val decisions = mutableListOf<Boolean>()
                fun checkSegment(result:String) {
                    if (JSONObject(result).optString("text").isNotBlank()) decisions.add(SpokenMemo.spanishFinish(result)!=null)
                }
                instrumentation.context.assets.open("memo-finish-es.wav").use { input ->
                    val data = input.readBytes()
                    val start = (0 until data.size-4).first { data[it]=='d'.code.toByte() && String(data,it,4)=="data" }+8
                    for (i in start until data.size step 3200) {
                        val block = data.copyOfRange(i,minOf(i+3200,data.size))
                        if (decoder.acceptWaveForm(block,block.size)) checkSegment(decoder.result)
                    }
                    checkSegment(decoder.finalResult)
                }
                assertEquals(listOf(false,true), decisions)
            }
        }
    }

    @Test fun finishMemoOnlyOnACommand() {
        fun cut(text: String, open: Boolean): Long? {
            val words = org.json.JSONArray()
            text.split(" ").forEachIndexed { i, word -> words.put(JSONObject().put("word", word)
                .put("start", 1.0 + i * 0.3).put("end", 1.25 + i * 0.3)) }
            return SpokenMemo.finishSample(JSONObject().put("result", words).toString(), open)
        }
        for (command in listOf("stop recording", "stop the recording", "okay i'm all done recording", "finish recording")) {
            assertEquals(48000L, cut(command, true))
        }
        assertNull(cut("he told me to stop recording", true))
        assertNull(cut("don't stop recording", true))
        assertNull(cut("i'm done", true))
        assertEquals(48000L, cut("okay digi i'm done", false))
    }

    @Test fun privateHomeListsReadsAndMovesWithoutOverwriting() {
        val root = java.io.File(context.cacheDir, "home-" + System.nanoTime())
        fun act(action: String, path: String, text: String = "", folder: String = "") =
            HomeFiles(root).perform(JSONObject().put("action", action).put("path", path)
                .put("text", text).put("destination_folder", folder))
        try {
            assertTrue(act("list", "").contains("empty"))
            act("create_folder", "Trips")
            act("create_file", "Packing", "Bring a charger")
            assertTrue(act("list", "").contains("Folder Trips"))
            act("move", "packing", folder = "trips")
            assertEquals("Trips/Packing. Bring a charger", act("read", "Trips/Packing"))
            act("create_file", "Packing", "Original")
            assertTrue(runCatching { act("move", "Packing", folder = "Trips") }.isFailure)
            assertEquals("Packing. Original", act("read", "Packing"))
            assertTrue(runCatching { act("create_file", "../outside", "oops") }.isFailure)
            assertTrue(runCatching { act("move", "Trips", folder = "Trips") }.isFailure)
            assertTrue(runCatching { act("create_file", "PACKING", "overwrite") }.isFailure)
            act("delete", "Trips")
            assertFalse(act("list","").contains("Trips"))
            assertTrue(act("trash","").contains("Trips"))
            assertEquals("Packing. Original", act("read","Packing"))
            act("restore", "Trips")
            assertEquals("Trips/Packing. Bring a charger",act("read","Trips/Packing"))
            assertTrue(runCatching { act("delete","") }.isFailure)
            assertTrue(runCatching { act("delete",".trash") }.isFailure)
        } finally { root.deleteRecursively() }
    }

    @Test fun localScriptReadsRealBatteryAndResumesOnDevice() {
        val script = LocalScript(context)
        try {
            val start = JSONObject(script.run(JSONObject().put("action","start").put("code",
                "const b=yield phone('device_api',{source:'battery'}); return {percent:b.percent,charging:b.charging};")))
            val call = start.getJSONObject("call")
            assertEquals("device_api",call.getString("name"))
            val actual = DeviceFacts(context).read(call.getJSONObject("args").getString("source"))
            val end = JSONObject(script.run(JSONObject().put("action","next").put("id",start.getString("id"))
                .put("step",start.getInt("step")).put("receipt",actual)))
            assertTrue(end.getBoolean("done"))
            assertEquals(actual.getInt("percent"),end.getJSONObject("result").getInt("percent"))
            assertEquals(actual.getBoolean("charging"),end.getJSONObject("result").getBoolean("charging"))
        } finally { script.close() }
    }

    @Test fun playbackUsesTheNewestAudioAndCloudTranscriptStaysWithItsRecording() {
        val root = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "memo-test").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir() = root
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences(root.name + name, mode)
        }
        try {
            val phone = LivePhone(isolated)
            val folder = java.io.File(root, "voice-memos").apply { mkdirs() }
            val older = java.io.File(folder, "memo-old.m4a").apply { writeText("old"); setLastModified(1000) }
            val newer = java.io.File(folder, "memo-new.m4a").apply { writeText("new"); setLastModified(2000) }
            phone.tool("select_memo", JSONObject().put("id", older.name))
            assertEquals(newer, phone.memoForPlayback(""))
            assertEquals(older, phone.memoForPlayback(older.name))
            phone.tool("store_memo_transcript", JSONObject().put("id", newer.name).put("text","Blue folder"))
            assertEquals("Blue folder", phone.tool("memo_transcript", JSONObject().put("id", newer.name)))
            assertFalse(JSONObject(phone.tool("selected_memo", JSONObject())).getBoolean("hasTranscript"))
            assertTrue(runCatching { phone.finishMemo() }.isFailure)
            assertTrue(runCatching { phone.memoForPlayback("memo-missing.m4a") }.isFailure)
        } finally {
            context.deleteSharedPreferences(root.name + "live_workspace")
            root.deleteRecursively()
        }
    }

    @Test fun memoSignalCheckRejectsNearSilenceAndAcceptsQuietAudio() {
        // AAC fixtures contain a 420 Hz tone at 4 and 200 PCM16 peak amplitude.
        for ((name, expected) in listOf("near-silent" to false, "quiet-signal" to true)) {
            val file = java.io.File.createTempFile("memo-fixture-", ".m4a", context.cacheDir)
            try {
                instrumentation.context.assets.open("$name.m4a").use { source ->
                    file.outputStream().use { source.copyTo(it) }
                }
                assertEquals(expected, hasAudibleSignal(file))
            } finally { file.delete() }
        }
    }

    @Test fun newContactIsSavedWithItsReviewedPhoneAndEmail() {
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        val resolver = context.contentResolver
        val name = "DigiEye Create " + System.nanoTime()
        val args = JSONObject().put("name", name).put("number", "+12025550127").put("email", "sample@example.org")
        try {
            val phone = LivePhone(context)
            assertTrue(phone.tool("create_contact", args).startsWith("Saved"))
            assertEquals(args.getString("number"), phone.tool("resolve", JSONObject().put("recipient", name)))
            val edit = JSONObject(phone.tool("prepare_contact_change", JSONObject().put("name", name)
                .put("field", "email").put("value", "edited@example.org")))
            assertEquals(args.getString("email"), edit.getString("before"))
            assertTrue(runCatching { phone.tool("create_contact", args) }.isFailure)
        } finally {
            try {
                val rawId = resolver.query(ContactsContract.Data.CONTENT_URI, arrayOf("raw_contact_id"),
                    "mimetype=? AND data1=?", arrayOf(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, name),
                    null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                if (rawId != null) resolver.delete(ContactsContract.RawContacts.CONTENT_URI, "_id=?", arrayOf(rawId))
            } finally { automation.dropShellPermissionIdentity() }
        }
    }

    @Test fun contactUpdateChecksTheReviewedValue() {
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        val resolver = context.contentResolver
        val raw = resolver.insert(ContactsContract.RawContacts.CONTENT_URI, ContentValues().apply {
            putNull("account_name"); putNull("account_type")
        })!!
        val rawId = raw.lastPathSegment!!
        try {
            fun insert(mime: String, value: String) = resolver.insert(ContactsContract.Data.CONTENT_URI, ContentValues().apply {
                put("raw_contact_id", rawId); put("mimetype", mime); put("data1", value)
            })!!
            val name = "DigiEye Fixture " + System.nanoTime()
            insert(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, name)
            val row = insert(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, "+12025550123")
            val args = JSONObject().put("name", name).put("field", "phone").put("value", "+12025550124")
            val phone = LivePhone(context)
            val listing = phone.tool("contact", JSONObject().put("action", "list").put("page", 1))
            assertTrue(listing.contains("Page 1"))
            assertTrue(phone.tool("contact", JSONObject().put("action","read").put("name",name)).contains("+12025550123"))
            val reviewed = JSONObject(phone.tool("prepare_contact_change", args))
            resolver.update(row, ContentValues().apply { put("data1", "+12025550125") }, null, null)
            assertTrue(phone.tool("apply_contact_change", reviewed).contains("changed before"))
            val fresh = JSONObject(phone.tool("prepare_contact_change", args))
            assertTrue(phone.tool("apply_contact_change", fresh).startsWith("Updated"))
            assertEquals("+12025550124", phone.tool("resolve", JSONObject().put("recipient", name)))
        } finally {
            resolver.delete(raw, null, null)
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun contactRingtonesApplyAsOneReviewedBatch() {
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.READ_CONTACTS,Manifest.permission.WRITE_CONTACTS)
        val resolver = context.contentResolver
        val fixture = ContactRingtones(context)
        val raws = mutableListOf<android.net.Uri>()
        try {
            val names = org.json.JSONArray()
            for (i in 1..2) {
                val raw = resolver.insert(ContactsContract.RawContacts.CONTENT_URI,ContentValues().apply {
                    putNull("account_name"); putNull("account_type")
                })!!
                raws.add(raw)
                val name = "Ringtone Fixture $i " + System.nanoTime()
                names.put(name)
                resolver.insert(ContactsContract.Data.CONTENT_URI,ContentValues().apply {
                    put("raw_contact_id",raw.lastPathSegment)
                    put("mimetype",ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    put("data1",name)
                })
            }
            // Group fixtures only have phone numbers on the throwaway emulator.
            for (raw in raws) resolver.insert(ContactsContract.Data.CONTENT_URI,ContentValues().apply {
                put("raw_contact_id",raw.lastPathSegment)
                put("mimetype",ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                put("data1","202555" + raw.lastPathSegment!!.padStart(4,'0'))
            })
            val toneList = org.json.JSONArray(fixture.list())
            val tone = toneList.getString(0)
            val args = JSONObject().put("tone",tone).put("names",names)
            val plan = fixture.prepare(args)
            val outdated = JSONObject(plan.toString())
            outdated.getJSONArray("members").getJSONObject(1).put("key","changed")
            assertTrue(runCatching { fixture.apply(outdated) }.isFailure)
            assertEquals(plan.toString(),fixture.prepare(args).toString())
            assertTrue(fixture.apply(plan).contains("2 contacts"))
            val members = fixture.prepare(args).getJSONArray("members")
            for (i in 0 until members.length()) assertEquals(plan.getString("uri"),members.getJSONObject(i).getString("previous"))
            val secondTone = (0 until toneList.length()).map { toneList.getString(it) }.first { it != tone }
            val groupArgs = JSONObject().put("tone",secondTone).put("preserve_tone",tone)
            // Limit all writes to the two owned rows, even when this test runs
            // on an emulator containing other contacts.
            val all = fixture.prepareGroup(groupArgs)
            val keys = (0 until members.length()).map { members.getJSONObject(it).getString("key") }.toSet()
            fun owned(rows: org.json.JSONArray) = org.json.JSONArray((0 until rows.length())
                .map { rows.getJSONObject(it) }.filter { it.getString("key") in keys })
            val protected = owned(all.getJSONArray("protected"))
            assertEquals(2, protected.length())
            val target = android.content.ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, members.getJSONObject(0).getLong("id"))
            resolver.update(target,ContentValues().apply { putNull(ContactsContract.Contacts.CUSTOM_RINGTONE) }, null, null)
            val approved = fixture.prepareGroup(groupArgs)
            for (field in listOf("members","protected","existing")) approved.put(field,owned(approved.getJSONArray(field)))
            approved.put("protectedCount",1).put("already",0).put("skipped",0)
            assertEquals(1, approved.getJSONArray("members").length())
            assertTrue(fixture.applyGroup(approved).contains("1 changed to $secondTone, 1 kept on the protected tone, 0 already assigned, 0 skipped, 0 uncompleted"))
            assertTrue(fixture.applyGroup(approved).contains("1 uncompleted or unverified"))
            val retry = fixture.prepareGroup(groupArgs)
            assertEquals(0,owned(retry.getJSONArray("members")).length())
            assertEquals(1,owned(retry.getJSONArray("existing")).length())
        } finally {
            raws.forEach { resolver.delete(it,null,null) }
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun personalMemoryPersistsAndCorrectionsReplaceOneFact() {
        val key = "test-" + java.util.UUID.randomUUID()
        val args = JSONObject().put("topic",key).put("label","news")
        val memory = PersonalMemory(context)
        try {
            memory.perform(args.put("action","save").put("detail","three headlines"))
            memory.perform(args.put("label","News").put("detail","two headlines"))
        } finally { memory.close() }
        PersonalMemory(context).use { reopened ->
            val found = JSONObject(reopened.perform(args.put("action","recall").put("query","headlines"))).getJSONArray("memories")
            assertEquals(1,found.length())
            assertEquals("two headlines",found.getJSONObject(0).getString("detail"))
            reopened.perform(args.put("action","forget"))
            assertEquals(0,JSONObject(reopened.perform(args.put("action","recall"))).getJSONArray("memories").length())
        }
    }

    @Test fun callsAndWhatsAppUseTheReviewedNumber() {
        var opened: Intent? = null
        val submitted = mutableListOf<Pair<String, String>>()
        val calls = mutableListOf<Pair<android.net.Uri, Boolean>>()
        val phone = LivePhone(object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { opened = intent }
        }, dial = { uri, extras ->
            assertTrue(extras.containsKey(android.telecom.TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE))
            calls.add(uri to extras.getBoolean(android.telecom.TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE))
        }) { number, message -> submitted.add(number to message) }
        val args = JSONObject().put("number", "+12025550123").put("channel", "call")
        phone.tool("communicate", args)
        args.put("route","speaker")
        phone.tool("communicate",args)
        args.put("route","earpiece")
        phone.tool("communicate",args)
        assertNull("Carrier calls must never launch Android's activity chooser", opened)
        assertEquals(listOf(true, true, false), calls.map { it.second })
        assertTrue(calls.all { it.first.scheme == "tel" && it.first.schemeSpecificPart == "+12025550123" })
        args.put("channel", "whatsapp").put("message", "Arriving at four & bringing tea.")
        assertTrue(phone.tool("communicate", args).contains("draft"))
        assertEquals("com.whatsapp", opened?.`package`)
        assertEquals("12025550123", opened?.data?.lastPathSegment)
        assertEquals(args.getString("message"), opened?.data?.getQueryParameter("text"))
        args.put("channel", "sms")
        assertTrue(phone.tool("communicate", args).contains("Delivery is unverified"))
        assertEquals(listOf("+12025550123" to args.getString("message")), submitted)
    }
}
