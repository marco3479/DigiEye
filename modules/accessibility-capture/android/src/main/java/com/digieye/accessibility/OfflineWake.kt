package com.digieye.accessibility

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.util.zip.ZipInputStream

/** Wake audio and hypotheses stay on the device. Live gets the microphone only after a match. */
internal class OfflineWake(private val model: Model, private val context: Context) : AutoCloseable {
    private var ringingMic: RingingMicrophone? = null
    private var speech: SpeechService? = null
    private var recognizer: Recognizer? = null

    fun start(name: String, onMatch: (String) -> Unit, onFailure: (String) -> Unit) {
        close()
        val aliases = names(name)
        val phrases = aliases.flatMap { listOf("hey $it", "hi $it") }.toSet()
        val grammar = grammar(phrases + listOf("hey", "hi"))
        val decoder = if (aliases.first() == "moto") {
            val profile=runCatching { WakeProfileStore.read(context).optJSONObject("profile")?.let { WakeProfile(it) } }
                .onFailure { DebugErrors.get(context).append("","Wake profile load failed · "+it.javaClass.simpleName) }.getOrNull()
            MotoWakeRecognizer(model,grammar,phrases,profile)
        }
            else Recognizer(model, 16000f, grammar)
        listen(decoder, phrases, { _, result ->
            val count = result.optInt("earlierSegments", -1)
            val rejected = result.optInt("rejectedCandidates")
            onMatch(if (count >= 0) "Wake detection · $count earlier speech segments in the last 30 seconds. " +
                "$rejected address candidates rejected since listening started." else "")
        }, onFailure)
    }

    fun listenForCall(onCommand: (CallDecision) -> Unit, onFailure: (String) -> Unit) {
        close()
        val phrases = CallDecision.byPhrase
        // Competing phrases keep the ringtone, our own announcement and negated requests
        // from being forced into the nearest command by the small on-device grammar.
        val vocabulary = phrases.keys + setOf("incoming call", "incoming call from", "incoming whatsapp call",
            "do not answer", "don't answer", "do not pick up", "i don't know", "hello", "phone", "call")
        fun decoder() = Recognizer(model, 16000f, grammar(vocabulary)).apply { setEndpointerMode(1) }
        fun fallback(reason: String) {
            close()
            android.util.Log.w("DigiEyeCall", "Using speech recognition microphone: $reason")
            DebugErrors.get(context).append("", "Call microphone fallback · $reason")
            try {
                listen(decoder(), phrases.keys, { words, _ -> onCommand(phrases.getValue(words)) }, onFailure)
            } catch (e: Exception) { onFailure(e.javaClass.simpleName) }
        }
        val callDecoder = decoder()
        recognizer = callDecoder
        val mic = RingingMicrophone(callDecoder, onCommand, { DebugErrors.get(context).append("", it) }, ::fallback)
        ringingMic = mic
        try { mic.start() } catch (e: Exception) { fallback(e.message ?: e.javaClass.simpleName) }
    }

    private fun grammar(phrases: Set<String>) = JSONArray((phrases + "[unk]").toList()).toString()

    private fun listen(decoder: Recognizer, phrases: Set<String>, match: (String, JSONObject) -> Unit, onFailure: (String) -> Unit) {
        recognizer = decoder
        val service = SpeechService(decoder, 16000f)
        speech = service
        fun heard(json: String) {
            if (speech !== service) return
            val result = JSONObject(json)
            val words = result.optString("text")
            if (words in phrases) match(words, result)
        }
        check(service.startListening(object : RecognitionListener {
            override fun onResult(result: String) = heard(result)
            override fun onPartialResult(result: String) = Unit
            override fun onFinalResult(result: String) = heard(result)
            override fun onTimeout() { if (speech === service) onFailure("Recognition timed out") }
            override fun onError(error: Exception) { if (speech === service) onFailure(error.javaClass.simpleName) }
        })) { "Could not start the wake microphone." }
    }

    override fun close() {
        ringingMic?.close()
        ringingMic = null
        val old = speech
        speech = null
        old?.cancel()
        old?.shutdown()
        recognizer?.close()
        recognizer = null
    }

    companion object {
        fun name(context: Context): String = context.getSharedPreferences("live_workspace", Context.MODE_PRIVATE)
            .getString("assistantName","Digi") ?: "Digi"

        fun names(name: String): List<String> {
            val word = java.text.Normalizer.normalize(name,java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "").lowercase(java.util.Locale.ROOT)
            return when (word) {
                "digi" -> listOf("digi","digit","did gee")
                "moto" -> listOf("moto","mow toe")
                else -> listOf(word)
            }
        }

        fun supports(context: Context, name: String): Boolean {
            val lookup=com.sun.jna.NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word")
            return load(context).use { model -> names(name).any { words ->
                words.split(" ").all { lookup.invokeInt(arrayOf(model.pointer,it)) >= 0 }
            } }
        }

        @Synchronized fun load(context: Context, spanish: Boolean = false): Model {
            val folder = File(context.noBackupFilesDir, if (spanish) "vosk-model-small-es-0.42" else "vosk-model-small-en-us-0.15")
            if (!folder.isDirectory) {
                val staging = File(context.noBackupFilesDir, "installing-"+folder.name)
                staging.mkdirs()
                ZipInputStream(context.assets.open(if (spanish) "memo-es-0.42.zip" else "hey-digi-en-0.15.zip")).use { zip ->
                    while (true) {
                        val item = zip.nextEntry ?: break
                        val relative = item.name.substringAfter('/')
                        if (relative.isEmpty() || item.isDirectory) continue
                        val out = File(staging, relative)
                        require(out.canonicalPath.startsWith(staging.canonicalPath + File.separator))
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                    }
                }
                check(staging.renameTo(folder)) { "Could not install the wake model." }
            }
            return Model(folder.absolutePath)
        }
    }
}
