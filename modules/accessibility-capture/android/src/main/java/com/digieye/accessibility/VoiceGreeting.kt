package com.digieye.accessibility

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper

/** The packaged greeting uses the conversation stream from its very first frame. Main-thread only. */
internal class VoiceGreeting {
    private var player: MediaPlayer? = null
    private var session: String? = null
    private val main = Handler(Looper.getMainLooper())

    fun stop(id: String? = null) {
        if (id != null && session != id) return
        session = null
        player?.release()
        player = null
    }

    fun start(context: Context, id: String, resource: Int, target: AudioDeviceInfo?, event: (String,String) -> Unit) {
        stop()
        session = id
        try {
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val sound = checkNotNull(MediaPlayer.create(context, resource, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE))
            player = sound
            if (Build.VERSION.SDK_INT >= 28 && target != null && !sound.setPreferredDevice(target)) {
                event("route", "Player declined preferred output; using the conversation route.")
            }
            sound.setOnCompletionListener {
                if (player === sound) { stop(id); event("done","") }
            }
            sound.setOnErrorListener { _, what, extra ->
                if (player === sound) { stop(id); event("error","Android playback error $what/$extra") }
                true
            }
            sound.start()
            event("playing","")
            // Android only exposes the actual device while samples are playing.
            if (Build.VERSION.SDK_INT >= 28) main.postDelayed({
                if (player === sound && sound.isPlaying) {
                    val route = when (val type = sound.routedDevice?.type) {
                        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "speakerphone"
                        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
                        null -> "unreported"
                        else -> "connected device (type $type)"
                    }
                    event("route", route)
                }
            }, 120)
        } catch (error: Exception) {
            stop(id)
            event("error", error.message ?: error.javaClass.simpleName)
        }
    }
}
