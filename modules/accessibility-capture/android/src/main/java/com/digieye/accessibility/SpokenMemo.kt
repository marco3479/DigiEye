package com.digieye.accessibility

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteOrder
import java.util.ArrayDeque

/** One microphone feeds both the memo file and the on-device finish-phrase recognizer. */
internal class SpokenMemo(private val file: File, private val model: Model, private val spanishModel: Model, private val finished: () -> Unit, name: String = "Digi") {
    companion object {
        private const val RATE = 48000
        private const val CHUNK = 4800
        private fun endings(name: String) = OfflineWake.names(name).flatMap { name ->
            listOf("okay $name i'm done", "ok $name i'm done", "$name i'm done",
                "okay $name i am done", "$name i am done", "$name stop recording", "$name can you stop the recording please", "$name can you stop recording", "$name save the recording")
        }.toSet()
        private val standalone = listOf("stop recording", "stop the recording", "stop this recording",
            "can you stop the recording please", "can you stop recording", "finish recording", "save the recording", "end the recording", "i'm done recording",
            "i am done recording", "i'm all done recording", "i am all done recording",
            "that's all for this recording").flatMap { command ->
                listOf("", "okay ", "please ", "hey okay ").map { it + command } + "$command please"
            }.toSet()
        private val spanishEndings = setOf("deja de grabar","para de grabar","detén la grabación",
            "detener la grabación","para la grabación","termina la grabación","terminar la grabación",
            "guarda la grabación","ya terminé de grabar","ya terminé la grabación")
        internal fun spanishFinish(result:String): Long? {
            val items = JSONObject(result).optJSONArray("result") ?: return null
            if (items.length()==0) return null
            val phrase = (0 until items.length()).joinToString(" ") { items.getJSONObject(it).getString("word") }
                .removePrefix("por favor ").removeSuffix(" por favor")
            return if (phrase in spanishEndings) (items.getJSONObject(0).getDouble("start") * RATE).toLong() else null
        }
        private fun grammar(name: String) = JSONArray((endings(name) + standalone + listOf("i'm done", "i am done", "okay", "[unk]")).toList()).toString()

        internal fun finishSample(result: String, openDictation: Boolean, addressed: Set<String> = endings("Digi")): Long? {
            val words = JSONObject(result).optJSONArray("result") ?: return null
            val items = (0 until words.length()).map { words.getJSONObject(it) }
            if (items.isEmpty()) return null
            if (openDictation) {
                val phrase = items.joinToString(" ") { it.getString("word") }
                return if (phrase in standalone) (items.first().getDouble("start") * RATE).toLong() else null
            }
            for (start in maxOf(0, items.size - 8) until items.size) {
                val phrase = items.drop(start).joinToString(" ") { it.getString("word") }
                if (phrase !in addressed) continue
                val seconds = items[start].getDouble("start")
                // Allow dictation and a later addressed command in the same endpoint.
                if (start > 0 && seconds - items[start-1].getDouble("end") < 0.18) continue
                return (seconds * RATE).toLong()
            }
            return null
        }
    }

    @Volatile var endedInSpanish = false
        private set
    @Volatile private var stopping = false
    private var failure: Exception? = null
    private val addressed = endings(name)
    private val decoder = Recognizer(model, RATE.toFloat(), grammar(name)).apply { setWords(true) }
    private val spanish = Recognizer(spanishModel,RATE.toFloat()).apply { setWords(true) }
    private val dictation = Recognizer(model, RATE.toFloat()).apply { setWords(true) }
    private data class Word(val start: Long, val text: String)
    private val words = mutableListOf<Word>()
    var text: String = ""
        private set

    private fun collect(result: String) {
        val segment = JSONObject(result).optJSONArray("result") ?: return
        for (index in 0 until segment.length()) {
            val word = segment.getJSONObject(index)
            words.add(Word((word.getDouble("start") * RATE).toLong(), word.getString("word")))
        }
    }
    private var microphone: AudioRecord? = null
    private var worker: Thread? = null

    fun start(beforeCapture: () -> Unit) {
        try {
            val config = AudioFormat.CHANNEL_IN_MONO
            val buffer = maxOf(AudioRecord.getMinBufferSize(RATE, config, AudioFormat.ENCODING_PCM_16BIT), CHUNK * 8)
            val mic = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, config, AudioFormat.ENCODING_PCM_16BIT, buffer)
            microphone = mic
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "The memo microphone is unavailable." }
            beforeCapture()
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "The microphone did not start." }
            worker = Thread({ capture(mic) }, "DigiEye-memo").also { it.start() }
        } catch (error: Exception) {
            microphone?.release()
            spanish.close()
            spanishModel.close()
            dictation.close()
            decoder.close()
            model.close()
            throw error
        }
    }

    private fun capture(mic: AudioRecord) {
        var spokenFinish = false
        try {
            MemoEncoder(file, RATE).use { encoder ->
                // Retain a short tail so the finish instruction can be removed before encoding.
                val tail = ArrayDeque<ShortArray>()
                var received = 0L
                var written = 0L
                var cut: Long? = null
                while (!stopping && cut == null) {
                    val samples = ShortArray(CHUNK)
                    val n = mic.read(samples, 0, samples.size)
                    if (stopping && n <= 0) break
                    check(n > 0) { "Microphone capture ended unexpectedly." }
                    tail.addLast(if (n == samples.size) samples else samples.copyOf(n))
                    received += n
                    if (decoder.acceptWaveForm(samples, n)) cut = finishSample(decoder.result, false, addressed)
                    if (cut == null && spanish.acceptWaveForm(samples,n)) {
                        cut = spanishFinish(spanish.result)
                        endedInSpanish = cut != null
                    }
                    if (dictation.acceptWaveForm(samples, n)) {
                        val result = dictation.result
                        if (cut == null) cut = finishSample(result, true)
                        collect(result)
                    }
                    while (tail.isNotEmpty() && written + tail.first.size < received - RATE * 6L) {
                        val first = tail.removeFirst()
                        encoder.write(first, first.size)
                        written += first.size
                    }
                }
                val end = cut ?: received
                spokenFinish = cut != null
                for (chunk in tail) {
                    val count = minOf(chunk.size.toLong(), end - written).toInt()
                    if (count <= 0) break
                    encoder.write(chunk, count)
                    written += count
                }
                encoder.finish()
                collect(dictation.finalResult)
                text = words.asSequence().takeWhile { it.start < end - (if (spokenFinish) RATE / 12 else 0) }
                    .joinToString(" ") { it.text }
            }
        } catch (error: Exception) {
            failure = error
        } finally {
            runCatching { mic.stop() }
            mic.release()
            spanish.close()
            spanishModel.close()
            dictation.close()
            decoder.close()
            model.close()
            if (spokenFinish || (failure != null && !stopping)) finished()
        }
    }

    fun stop() {
        stopping = true
        worker?.join()
        failure?.let { throw it }
    }
}

/** Streams mono PCM into an ordinary AAC/M4A, including for long recordings. */
private class MemoEncoder(file: File, private val rate: Int) : AutoCloseable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val mux = try { MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) }
        catch (e: Exception) { codec.release(); throw e }
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var frames = 0L

    init {
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, 48000)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) { codec.release(); mux.release(); throw e }
    }

    private fun drain(wait: Long): Boolean {
        while (true) {
            when (val index = codec.dequeueOutputBuffer(info, wait)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = mux.addTrack(codec.outputFormat); mux.start() }
                else -> if (index >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
                        mux.writeSampleData(track, requireNotNull(codec.getOutputBuffer(index)), info)
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }
        }
    }

    private fun input(): Int {
        while (true) {
            val index = codec.dequeueInputBuffer(10000)
            if (index >= 0) return index
            drain(0)
        }
    }

    fun write(samples: ShortArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val index = input()
            val bytes = requireNotNull(codec.getInputBuffer(index))
            bytes.clear()
            val n = minOf(count - offset, bytes.remaining() / 2)
            bytes.order(ByteOrder.nativeOrder()).asShortBuffer().put(samples, offset, n)
            codec.queueInputBuffer(index, 0, n * 2, frames * 1000000L / rate, 0)
            frames += n
            offset += n
            drain(0)
        }
    }

    fun finish() {
        codec.queueInputBuffer(input(), 0, 0, frames * 1000000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val deadline = android.os.SystemClock.elapsedRealtime() + 5000
        while (!drain(10000)) check(android.os.SystemClock.elapsedRealtime() < deadline) { "Audio encoder timed out." }
        mux.stop()
    }

    override fun close() {
        try { codec.release() } finally { mux.release() }
    }
}
