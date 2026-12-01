package com.digieye.accessibility

import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The small wake grammar can interpret even "hey mom" as a confident match.
 * On a completed candidate only, replay the recent microphone audio against
 * ordinary speech. Both decoders run on SpeechService's audio worker.
 */
internal class MotoWakeRecognizer(
    private val model: Model, grammar: String, private val candidates: Set<String>,
    private val profile: WakeProfile? = null
) : Recognizer(model, 16000f, grammar) {
    // Reuse the same bounded buffer for the entire time the microphone is armed.
    private val recent = ShortArray(4 * 16000)
    private var writeAt = 0
    private var samples = 0

    private var received = 0L
    private var unverified = 0
    private val recentSpeech = ArrayDeque<Long>()
    private var lastNearMatch = -160000L
    private var nearMatch = false

    init { setWords(true) }

    override fun acceptWaveForm(buffer: ShortArray, length: Int): Boolean {
        received += length
        val count = minOf(length, recent.size)
        val start = length - count
        val first = minOf(count, recent.size - writeAt)
        buffer.copyInto(recent, writeAt, start, start + first)
        buffer.copyInto(recent, 0, start + first, length)
        writeAt = (writeAt + count) % recent.size
        samples = minOf(samples + count, recent.size)
        return super.acceptWaveForm(buffer, length)
    }

    // A provisional guess must never start a conversation.
    override fun getPartialResult() = "{}"
    override fun getResult() = verify(super.getResult())
    override fun getFinalResult() = verify(super.getFinalResult())

    private fun verify(result: String): String {
        try {
            val endpoint = JSONObject(result)
            if (endpoint.optString("text").isBlank()) return "{}"
            val previousNearMatch = lastNearMatch
            lastNearMatch = -160000L
            nearMatch = false
            while (recentSpeech.isNotEmpty() && recentSpeech.first() < received - 30 * 16000) recentSpeech.removeFirst()
            recentSpeech.addLast(received)
            val decoded = endpoint.optString("text").split(' ')
            val tokens = decoded.dropWhile { it == "[unk]" }
            if (samples == 0 || tokens.isEmpty()) return "{}"
            val words = endpoint.optJSONArray("result") ?: return "{}"
            val offset = decoded.size - tokens.size
            if (words.length() != decoded.size) return "{}"
            val greetings = tokens.indices.filter { tokens[it] == "hey" || tokens[it] == "hi" }
            // The English decoder can mark an accented "hey" as unknown. Keep the
            // whole utterance, including that syllable, and require both the personal
            // template and a competing-words decoder to agree before accepting it.
            if (profile != null && decoded == listOf("[unk]","moto")) {
                val begin=(words.getJSONObject(0).getDouble("start") * 16000).roundToLong()
                val end=(words.getJSONObject(1).getDouble("end") * 16000).roundToLong()
                if (begin >= received-samples && end <= received && end-begin in 4000..34000) {
                    val audio=replay(begin-2400,end+3200)
                    if (profile.matches(audio)) {
                        val match=Recognizer(model,16000f,comparisonGrammar).use { verifier ->
                            verifier.acceptWaveForm(audio,audio.size)
                            JSONObject(verifier.finalResult).optString("text")
                        }
                        if (match in verifiedPhrases || match in setOf("a moto","a motto"))
                            return JSONObject().put("text","hey moto").put("earlierSegments",recentSpeech.size-1)
                                .put("rejectedCandidates",unverified).toString()
                    }
                }
            }
            if (greetings.firstOrNull() != 0) return "{}"
            // Accept retries within one endpoint, but only if the whole endpoint is made up
            // of complete addresses. Never extract the name from a sentence or quotation.
            val ranges = greetings.mapIndexed { i, start ->
                start until greetings.getOrElse(i + 1) { tokens.size }
            }
            if (ranges.any { tokens.slice(it).joinToString(" ") !in candidates }) return "{}"
            fun accepted(): String {
                android.util.Log.i("DigiEyeWake", "Address verified; prior unverified candidates=$unverified")
                return JSONObject().put("text", tokens.slice(ranges.last()).joinToString(" "))
                    .put("earlierSegments", recentSpeech.size - 1).put("rejectedCandidates",unverified).toString()
            }
            if (offset > 0) {
                val pause = words.getJSONObject(offset).getDouble("start") -
                    words.getJSONObject(offset - 1).getDouble("end")
                if (pause < 0.55) {
                    // Breathing or moving the handset just before speaking can be
                    // decoded as an unknown word. Include it in ordinary dictation:
                    // only accept when the top reading of the entire utterance is the address.
                    val firstSample = (words.getJSONObject(0).getDouble("start") * 16000).roundToLong()
                    if (ranges.size == 1 && firstSample >= received - samples &&
                        confirmsAddress(replay(received - samples, received), wholeUtterance = true)) return accepted()
                    unverified++
                    return "{}"
                }
            }
            if (ranges.size == 1 && offset == 0) {
                if (confirmsAddress(replay(received - samples, received))) return accepted()
            }

            // Re-check the microphone samples around each actual address. On a quiet
            // voice, background from earlier in the four-second ring can dominate dictation.
            for (range in ranges.takeLast(2).asReversed()) {
                val start = (words.getJSONObject(offset + range.first).getDouble("start") * 16000).roundToLong()
                val end = (words.getJSONObject(offset + range.last).getDouble("end") * 16000).roundToLong()
                if (start < received - samples || end > received || end <= start) continue
                val audio = replay(start - 2000, end + 2400)
                if (confirmsAddress(audio,personalCandidate = true)) return accepted()
            }
            // Two separate, closely spaced attempts can resolve an ambiguous first
            // vowel. A competing name, an intervening utterance, or a long pause
            // cannot serve as the second vote.
            if (nearMatch && ranges.size == 1) {
                if (received - previousNearMatch <= 6 * 16000) return accepted()
                lastNearMatch = received
            }
            unverified++
            return "{}"
        } finally {
            samples = 0
        }
    }

    private fun replay(from: Long, until: Long): ShortArray {
        val start = maxOf(received - samples, from)
        val length = (minOf(until, received) - start).toInt()
        val clip = ShortArray(length)
        val index = (writeAt - (received - start).toInt() + recent.size) % recent.size
        val first = minOf(length, recent.size - index)
        recent.copyInto(clip, 0, index, index + first)
        recent.copyInto(clip, first, 0, length - first)
        return clip
    }

    private fun confirmsAddress(audio: ShortArray, wholeUtterance: Boolean = false, personalCandidate: Boolean = false): Boolean {
        // Consistent quiet margins keep a long idle microphone from changing the
        // decoding of a short name. Preserve the original audio around soft syllables.
        val threshold = maxOf(1, audio.maxOf { abs(it.toInt()) } / 100)
        val onset = audio.indexOfFirst { abs(it.toInt()) >= threshold }
        if (onset < 0) return false
        val end = audio.indexOfLast { abs(it.toInt()) >= threshold } + 1
        val from = onset - 3200
        val until = end + 8000
        val clip = ShortArray(until - from)
        val available = maxOf(from, 0)
        audio.copyInto(clip, available - from, available, minOf(until, audio.size))
        fun paths(verifier: Recognizer): JSONArray = verifier.use {
            it.setMaxAlternatives(5)
            it.acceptWaveForm(clip, clip.size)
            JSONObject(it.finalResult).optJSONArray("alternatives") ?: JSONArray()
        }
        val ordinary = paths(Recognizer(model, 16000f))
        if (wholeUtterance) return ordinary.optJSONObject(0)?.optString("text") in verifiedPhrases
        if (supportsAddress(ordinary, 2.0)) return true
        // Keep a clear ordinary-speech rejection. When dictation is genuinely
        // split, compare the address with competing sounds using the same audio.
        val compared = paths(Recognizer(model, 16000f, comparisonGrammar))
        if (ordinary.length() >= 2 && score(ordinary, 0) - score(ordinary, 1) <= 1.5 &&
            supportsAddress(compared, 0.8)) return true
        val ordinaryBest = ordinary.optJSONObject(0)?.optString("text").orEmpty()
        val competingBest = compared.optJSONObject(0)?.optString("text").orEmpty()
        if (ordinaryBest.isNotBlank() && !ordinaryBest.startsWith("hey ") && !ordinaryBest.startsWith("hi ") &&
            (competingBest in verifiedPhrases || competingBest in setOf("a moto","a motto")) &&
            supportsAddress(compared, 0.8)) nearMatch = true
        // Retain an explicit ordinary-speech rejection like "Hey motor". A profile
        // only assists a complete address that the general verifier left ambiguous.
        return personalCandidate && !ordinaryBest.startsWith("hey ") && !ordinaryBest.startsWith("hi ") &&
            profile?.matches(audio) == true
    }

    private fun score(paths: JSONArray, index: Int) = paths.getJSONObject(index).getDouble("confidence")

    private fun supportsAddress(paths: JSONArray, margin: Double): Boolean = (0 until paths.length()).any { i ->
        paths.getJSONObject(i).optString("text") in verifiedPhrases && score(paths, 0) - score(paths, i) <= margin
    }

    companion object {
        private val comparisonGrammar = JSONArray(
            listOf("hey", "hi", "a", "i", "my", "the").flatMap { prefix ->
                listOf("moto", "motto", "motor", "mona", "mom", "martha", "mota", "mode", "photo", "model",
                    "mo", "motive", "more", "mother", "motorola", "motorist", "note", "monica", "mow", "there")
                    .map { "$prefix $it" }
            } + "[unk]"
        ).toString()
        // Different pronunciations of the name yield these homophones in dictation.
        private val verifiedPhrases = setOf("hey moto", "hi moto", "hey modo", "hi modo", "hey motto", "hi motto")
    }
}
