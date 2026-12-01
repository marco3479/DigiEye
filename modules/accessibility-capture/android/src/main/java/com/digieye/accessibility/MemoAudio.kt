package com.digieye.accessibility

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder
import kotlin.math.abs

// AAC encodes room tone and digital silence into valid nonempty files. Decode
// on the device before transcription, including for memos saved by older builds.
internal fun hasAudibleSignal(file: File): Boolean {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: return false
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var floatSamples = false
            var audibleSamples = 0
            // Require a few milliseconds above the near-silence floor. Quiet speech can still pass.
            val minimumSamples = (format.getInteger(MediaFormat.KEY_SAMPLE_RATE) / 100).coerceAtLeast(1)
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            while (android.os.SystemClock.elapsedRealtime() - lastProgress < 5000) {
                if (!inputEnded) {
                    val index = codec.dequeueInputBuffer(10000)
                    if (index >= 0) {
                        val input = requireNotNull(codec.getInputBuffer(index))
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
                        inputEnded = size < 0
                        codec.queueInputBuffer(index, 0, size.coerceAtLeast(0), if (inputEnded) 0 else extractor.sampleTime,
                            if (inputEnded) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!inputEnded) extractor.advance()
                        lastProgress = android.os.SystemClock.elapsedRealtime()
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val output = codec.outputFormat
                    floatSamples = output.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        output.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                }
                if (index < 0) continue
                val output = requireNotNull(codec.getOutputBuffer(index)).order(ByteOrder.nativeOrder())
                output.position(info.offset)
                output.limit(info.offset + info.size)
                while (output.remaining() >= if (floatSamples) 4 else 2) {
                    val amplitude = if (floatSamples) abs(output.float) * 32768 else abs(output.short.toInt()).toFloat()
                    if (amplitude > 64 && ++audibleSamples >= minimumSamples) return true
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return false
                lastProgress = android.os.SystemClock.elapsedRealtime()
            }
            error("Unable to read this recording. Your memo is saved.")
        } finally { codec.release() }
    } finally { extractor.release() }
}
