package com.digieye.adapters

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AudioRecorder(private val context: Context) {

    companion object {
        private const val TAG = "AudioRecorder"
        private const val WHISPER_URL = "https://api.openai.com/v1/audio/transcriptions"
    }

    private var recorder: MediaRecorder? = null
    private var currentTempFile: File? = null
    private var currentFileName: String? = null
    private var isRecording = false
    private var recordingStartTime = 0L

    // Set by orchestrator to know where to save
    var currentPath: String = "Documents/DigiEye"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    // URI of the last saved recording (for transcription)
    private var lastRecordingUri: Uri? = null
    private var lastRecordingTempFile: File? = null

    fun startRecording(name: String? = null): String {
        if (isRecording) {
            return "I'm already recording. Say 'stop recording' when you're done."
        }

        val timestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        currentFileName = name ?: "recording_$timestamp"
        val fileName = "$currentFileName.m4a"

        // Record to a temp file first, then copy to MediaStore when done
        currentTempFile = File(context.cacheDir, fileName)

        return try {
            recorder = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(128000)
                setOutputFile(currentTempFile!!.absolutePath)
                prepare()
                start()
            }
            isRecording = true
            recordingStartTime = System.currentTimeMillis()
            Log.i(TAG, "Recording started: $fileName")
            "Recording started. I'll save it as $currentFileName. Say 'stop recording' when you're done."
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording", e)
            cleanup()
            "I couldn't start recording: ${e.message}"
        }
    }

    fun stopRecording(): String {
        if (!isRecording) {
            return "I'm not recording right now. Say 'start recording' to begin."
        }

        val duration = (System.currentTimeMillis() - recordingStartTime) / 1000
        val fileName = "$currentFileName.m4a"

        return try {
            recorder?.stop()
            recorder?.release()
            recorder = null
            isRecording = false

            // Save temp file to MediaStore
            val uri = saveToMediaStore(fileName)
            if (uri != null) {
                lastRecordingUri = uri
                lastRecordingTempFile = currentTempFile // keep for transcription
                Log.i(TAG, "Recording saved: $fileName (${duration}s)")
                "Recording saved as $currentFileName, ${formatDuration(duration)}. " +
                    "Say 'transcribe it' to get a text version."
            } else {
                "I recorded ${formatDuration(duration)} but couldn't save the file."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop recording", e)
            cleanup()
            "There was a problem saving the recording: ${e.message}"
        }
    }

    suspend fun transcribe(apiKey: String): String {
        val tempFile = lastRecordingTempFile
        if (tempFile == null || !tempFile.exists()) {
            return "No recent recording to transcribe. Record something first."
        }

        return try {
            val transcript = callWhisperApi(apiKey, tempFile)
            if (transcript != null) {
                "Here's the transcript: $transcript"
            } else {
                "I couldn't transcribe the recording. Try again."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Transcription failed", e)
            "Transcription failed: ${e.message}"
        }
    }

    private suspend fun callWhisperApi(apiKey: String, audioFile: File): String? {
        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", "whisper-1")
            .addFormDataPart(
                "file", audioFile.name,
                audioFile.asRequestBody("audio/mp4".toMediaType())
            )
            .build()

        val request = Request.Builder()
            .url(WHISPER_URL)
            .addHeader("Authorization", "Bearer $apiKey")
            .post(requestBody)
            .build()

        return withContext(Dispatchers.IO) {
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                Log.e(TAG, "Whisper API error: ${response.code} ${response.body?.string()}")
                return@withContext null
            }
            val body = response.body?.string() ?: return@withContext null
            JSONObject(body).optString("text", null)
        }
    }

    private fun saveToMediaStore(fileName: String): Uri? {
        val tempFile = currentTempFile ?: return null

        // Use MediaStore.Files (not Audio) so we can save to any RELATIVE_PATH
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Files.getContentUri("external")
        }

        val values = ContentValues().apply {
            put(MediaStore.Files.FileColumns.DISPLAY_NAME, fileName)
            put(MediaStore.Files.FileColumns.MIME_TYPE, "audio/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Files.FileColumns.RELATIVE_PATH, currentPath)
            }
        }

        return try {
            val uri = context.contentResolver.insert(collection, values)
            if (uri == null) {
                Log.e(TAG, "MediaStore insert returned null for $fileName in $currentPath")
                return null
            }
            context.contentResolver.openOutputStream(uri)?.use { output ->
                tempFile.inputStream().use { input ->
                    input.copyTo(output)
                }
            }
            Log.i(TAG, "Saved recording to MediaStore: $uri")
            uri
        } catch (e: Exception) {
            Log.e(TAG, "Error saving to MediaStore", e)
            null
        }
    }

    private fun formatDuration(seconds: Long): String {
        return when {
            seconds < 60 -> "$seconds seconds long"
            else -> "${seconds / 60} minutes and ${seconds % 60} seconds long"
        }
    }

    private fun cleanup() {
        try {
            recorder?.release()
        } catch (_: Exception) {}
        recorder = null
        isRecording = false
        currentTempFile = null
    }

    fun isCurrentlyRecording() = isRecording
}
