package com.bydia.jarvis

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.sqrt

/**
 * Microfone (16 kHz) e alto-falante (24 kHz).
 * Um único leitor do microfone entrega os pedaços de áudio para quem estiver ouvindo.
 */
class MicCapture(private val onFrame: (ShortArray, Int) -> Unit) {

    companion object {
        const val RATE = 16000
        const val FRAME = 1600 // 100 ms
        private const val TAG = "JarvisMic"

        fun rms(data: ShortArray, n: Int): Int {
            if (n <= 0) return 0
            var sum = 0.0
            for (i in 0 until n) {
                val v = data[i].toDouble()
                sum += v * v
            }
            return sqrt(sum / n).toInt()
        }
    }

    @Volatile private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val minBuf = AudioRecord.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, FRAME * 2 * 4)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao abrir microfone", e)
            Status.lastError = "Não consegui abrir o microfone: ${e.message}"
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Status.lastError = "O microfone não iniciou (talvez esteja em uso pelo assistente da BYD)"
            rec.release()
            return false
        }
        try {
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.setEnabled(true)
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.setEnabled(true)
        } catch (_: Exception) {
        }
        record = rec
        running = true
        rec.startRecording()
        thread = Thread({
            val buf = ShortArray(FRAME)
            while (running) {
                val n = rec.read(buf, 0, FRAME)
                if (n > 0) {
                    try {
                        onFrame(buf, n)
                    } catch (e: Exception) {
                        Log.e(TAG, "Erro processando áudio", e)
                    }
                } else if (n < 0) {
                    Status.lastError = "Erro lendo microfone ($n)"
                    try { Thread.sleep(200) } catch (_: InterruptedException) { }
                }
            }
        }, "jarvis-mic").also { it.start() }
        return true
    }

    fun stop() {
        running = false
        try { thread?.join(500) } catch (_: Exception) { }
        thread = null
        try { record?.stop() } catch (_: Exception) { }
        try { record?.release() } catch (_: Exception) { }
        record = null
    }
}

/** Toca o áudio que o Gemini devolve (PCM 16 bits, 24 kHz, mono). */
class SpeechPlayer {

    companion object {
        const val RATE = 24000
    }

    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var running = true
    @Volatile private var framesWritten = 0L
    private val track: AudioTrack
    private val thread: Thread

    init {
        val minBuf = AudioTrack.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, RATE))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
        thread = Thread({
            while (running) {
                val chunk = try { queue.take() } catch (_: InterruptedException) { break }
                if (chunk.isEmpty()) continue
                track.write(chunk, 0, chunk.size)
                framesWritten += chunk.size / 2
            }
        }, "jarvis-speaker").also { it.start() }
    }

    fun enqueue(pcm: ByteArray) {
        queue.offer(pcm)
    }

    /** Para de falar na hora (quando o Gemini é interrompido). */
    fun flush() {
        queue.clear()
        try {
            track.pause()
            track.flush()
            track.play()
        } catch (_: Exception) {
        }
        framesWritten = track.playbackHeadPosition.toLong()
    }

    /** Verdadeiro enquanto ainda tem fala tocando ou na fila. */
    fun isSpeaking(): Boolean {
        if (queue.isNotEmpty()) return true
        val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        return framesWritten - head > RATE / 20
    }

    fun release() {
        running = false
        thread.interrupt()
        try { track.stop() } catch (_: Exception) { }
        track.release()
    }
}
