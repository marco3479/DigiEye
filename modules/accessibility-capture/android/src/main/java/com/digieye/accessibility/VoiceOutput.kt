package com.digieye.accessibility

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import expo.modules.kotlin.Promise
import java.io.File

/** One audible output at a time. Late network responses cannot speak after a session ends. */
internal class VoiceOutput(private val context: Context, private val usage: Int = AudioAttributes.USAGE_VOICE_COMMUNICATION) {
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var player: MediaPlayer? = null
    private var pending: Promise? = null
    private var finished: (() -> Unit)? = null

    fun stop() {
        finished = null
        generation++
        player?.release()
        player = null
        pending?.reject("STOPPED", "Playback stopped.", null)
        pending = null
    }

    private fun play(id: Int, source: (MediaPlayer) -> Unit) {
        if (id != generation) return
        try {
            val audio = MediaPlayer()
            player = audio
            audio.setAudioAttributes(AudioAttributes.Builder().setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            source(audio)
            audio.setOnPreparedListener {
                if (generation == id) {
                    if (android.os.Build.VERSION.SDK_INT >= 28) {
                        DigiEyeOutput.device(context)?.let { device ->
                            if (!it.setPreferredDevice(device)) android.util.Log.w("DigiEyeAudio","Player declined output type ${device.type}")
                        }
                    }
                    it.start()
                    if (android.os.Build.VERSION.SDK_INT >= 28) main.postDelayed({
                        if (generation == id && it.isPlaying)
                            android.util.Log.i("DigiEyeAudio","Playback usage=$usage device=${it.routedDevice?.type}")
                    },120)
                }
            }
            audio.setOnCompletionListener { if (generation == id) complete(true) }
            audio.setOnErrorListener { _, _, _ -> if (generation == id) complete(false); true }
            audio.prepareAsync()
        } catch (_: Exception) { complete(false) }
    }

    private fun complete(success: Boolean) {
        val callback = finished
        if (success) { pending?.resolve(null); pending = null }
        stop()
        callback?.invoke()
    }

    fun clip(context: Context, resource: Int, done: (() -> Unit)? = null) {
        stop()
        finished = done
        play(generation) { p ->
            context.resources.openRawResourceFd(resource).use { p.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
        }
    }

    fun memo(file: File, result: Promise) {
        stop()
        pending = result
        play(generation) { it.setDataSource(file.absolutePath) }
    }

    fun say(result: Promise?, done: (() -> Unit)? = null, fallback: (() -> Unit)? = null, fetch: () -> ByteArray) {
        if (result == null && pending != null) return
        stop()
        pending = result
        finished = done
        val id = generation
        if (fallback != null) main.postDelayed({ if (id == generation && player == null) fallback() }, 3500)
        Thread {
            try {
                val bytes = fetch()
                main.post {
                    play(id) { player ->
                        player.setDataSource(object : MediaDataSource() {
                            override fun getSize() = bytes.size.toLong()
                            override fun close() {}
                            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                                if (position !in 0 until bytes.size.toLong()) return -1
                                val count = minOf(size, bytes.size - position.toInt())
                                bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
                                return count
                            }
                        })
                    }
                }
            } catch (_: Exception) { main.post { if (generation == id) { if (fallback != null) fallback() else complete(false) } } }
        }.start()
    }
}
