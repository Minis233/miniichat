package com.miniichat.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sqrt

/**
 * Records a short 16 kHz mono WAV clip while the screen is open (vocabulary pronunciations).
 * Unlike [DictaphoneRecorder] it has no foreground service and stops by itself after [maxMs].
 */
class ClipRecorder(private val maxMs: Long = 10_000) {
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()
    @Volatile private var stop = false

    fun requestStop() { stop = true }

    /** Blocks (on IO) until [requestStop] or [maxMs]; returns the duration in ms, 0 if nothing was recorded. */
    @SuppressLint("MissingPermission")
    suspend fun record(target: File): Long = withContext(Dispatchers.IO) {
        stop = false
        val minBuf = AudioRecord.getMinBufferSize(WavIO.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) throw IllegalStateException("Audio recording not supported on this device")
        val bufSize = maxOf(minBuf * 2, WavIO.SAMPLE_RATE / 5 * 2)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WavIO.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException("Microphone unavailable") }
        var dataBytes = 0L
        val maxBytes = maxMs * WavIO.SAMPLE_RATE * 2 / 1000
        try {
            RandomAccessFile(target, "rw").use { raf ->
                raf.setLength(0)
                WavIO.writeHeader(raf, 0)
                raf.seek(WavIO.HEADER_SIZE.toLong())
                val buf = ShortArray(bufSize / 2)
                val bytes = ByteArray(buf.size * 2)
                rec.startRecording()
                while (isActive && !stop && dataBytes < maxBytes) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) {
                        val s = buf[i].toInt()
                        sum += (s * s).toDouble()
                        bytes[i * 2] = (s and 0xff).toByte()
                        bytes[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
                    }
                    raf.write(bytes, 0, n * 2)
                    dataBytes += n * 2
                    _level.value = (sqrt(sum / n) / 32768.0 * 6).coerceIn(0.0, 1.0).toFloat()
                }
                WavIO.writeHeader(raf, dataBytes)
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            _level.value = 0f
        }
        if (dataBytes == 0L) { target.delete(); 0L } else dataBytes * 1000 / (WavIO.SAMPLE_RATE * 2)
    }
}
