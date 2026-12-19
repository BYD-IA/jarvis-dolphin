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
 * Como cada multimídia liga o microfone numa entrada diferente, ele testa várias
 * e fica com a primeira que entrega som de verdade (não silêncio).
 */
class MicCapture(
    private val forcedSource: Int,
    private val onFrame: (ShortArray, Int) -> Unit
) {
    /** Ganho do microfone: o microfone do carro capta baixo, então a voz é amplificada antes de usar. */
    @Volatile var gain: Double = 4.0

    companion object {
        const val RATE = 16000
        const val FRAME = 1600 // 100 ms
        private const val TAG = "JarvisMic"
        private const val SILENCE_RMS = 15

        fun rms(data: ShortArray, n: Int): Int {
            if (n <= 0) return 0
            var sum = 0.0
            for (i in 0 until n) {
                val v = data[i].toDouble()
                sum += v * v
            }
            return sqrt(sum / n).toInt()
        }

        fun sourceName(src: Int): String = when (src) {
            MediaRecorder.AudioSource.DEFAULT -> "DEFAULT"
            MediaRecorder.AudioSource.MIC -> "MIC"
            MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
            MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
            MediaRecorder.AudioSource.VOICE_PERFORMANCE -> "VOICE_PERFORMANCE"
            else -> "fonte $src"
        }
    }

    private class Candidate(val source: Int, val stereo: Boolean)

    @Volatile private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null
    private var stereo = false

    @SuppressLint("MissingPermission")
    private fun open(c: Candidate): AudioRecord? {
        val channel = if (c.stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minBuf = AudioRecord.getMinBufferSize(RATE, channel, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val bufSize = maxOf(minBuf, FRAME * 2 * 2 * 4)
        val rec = try {
            AudioRecord(c.source, RATE, channel, AudioFormat.ENCODING_PCM_16BIT, bufSize)
        } catch (e: Exception) {
            Log.w(TAG, "Fonte ${sourceName(c.source)} falhou: ${e.message}")
            return null
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return null
        }
        return rec
    }

    /** Lê um pouco de áudio e devolve o nível mais alto (0 = silêncio total). */
    private fun probe(rec: AudioRecord, isStereo: Boolean): Int {
        val size = if (isStereo) FRAME * 2 else FRAME
        val buf = ShortArray(size)
        var best = 0
        try {
            rec.startRecording()
            for (i in 0 until 8) {
                val n = rec.read(buf, 0, size)
                if (n > 0) best = maxOf(best, rms(buf, n))
            }
            rec.stop()
        } catch (e: Exception) {
            return -1
        }
        return best
    }

    fun start(): Boolean {
        if (running) return true
        // Na multimídia da BYD só a entrada DEFAULT entrega voz de verdade
        // (MIC e CAMCORDER dão zero; VOICE_RECOGNITION pega só o ruído do ar).
        val sources = if (forcedSource >= 0) listOf(forcedSource) else listOf(
            MediaRecorder.AudioSource.DEFAULT,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.UNPROCESSED
        )
        val candidates = ArrayList<Candidate>()
        for (s in sources) {
            candidates.add(Candidate(s, false))
            candidates.add(Candidate(s, true))
        }

        val report = StringBuilder()
        var chosenCandidate: Candidate? = null
        var fallbackCandidate: Candidate? = null

        // A multimídia só deixa um app usar o microfone por vez,
        // então cada teste abre, mede e fecha antes do próximo.
        for (c in candidates) {
            val rec = open(c)
            if (rec == null) {
                report.append(sourceName(c.source)).append(if (c.stereo) " estéreo" else "").append(": não abriu; ")
                continue
            }
            val level = probe(rec, c.stereo)
            rec.release()
            report.append(sourceName(c.source)).append(if (c.stereo) " estéreo" else "")
                .append(": ").append(level).append("; ")
            if (level > SILENCE_RMS) {
                chosenCandidate = c
                break
            }
            if (fallbackCandidate == null && level >= 0) fallbackCandidate = c
        }

        if (chosenCandidate == null) {
            chosenCandidate = fallbackCandidate
            Status.lastError = "Todas as entradas do microfone deram silêncio (o assistente da BYD pode estar segurando o microfone). Testes: $report"
        }
        val firstChoice = chosenCandidate ?: run {
            Status.lastError = "Não consegui abrir nenhum microfone. Testes: $report"
            return false
        }
        val rec = open(firstChoice) ?: run {
            Status.lastError = "O microfone escolhido não abriu de novo. Testes: $report"
            return false
        }
        val cand = firstChoice
        stereo = cand.stereo
        Status.micInfo = sourceName(cand.source) + (if (cand.stereo) " (estéreo)" else "")
        Status.micReport = report.toString()

        try {
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.setEnabled(true)
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.setEnabled(true)
            if (android.media.audiofx.AutomaticGainControl.isAvailable()) {
                android.media.audiofx.AutomaticGainControl.create(rec.audioSessionId)?.setEnabled(true)
            }
        } catch (_: Exception) {
        }
        record = rec
        running = true
        rec.startRecording()
        thread = Thread({
            val raw = ShortArray(if (stereo) FRAME * 2 else FRAME)
            val mono = ShortArray(FRAME)
            while (running) {
                val n = rec.read(raw, 0, raw.size)
                if (n > 0) {
                    val frames: Int
                    if (stereo) {
                        // Fica com o canal mais alto (às vezes só um lado tem o microfone).
                        frames = n / 2
                        var sumL = 0L
                        var sumR = 0L
                        for (i in 0 until frames) {
                            sumL += kotlin.math.abs(raw[2 * i].toInt())
                            sumR += kotlin.math.abs(raw[2 * i + 1].toInt())
                        }
                        val off = if (sumR > sumL) 1 else 0
                        for (i in 0 until frames) mono[i] = raw[2 * i + off]
                    } else {
                        frames = n
                        System.arraycopy(raw, 0, mono, 0, n)
                    }
                    val g = gain
                    if (g != 1.0) {
                        for (i in 0 until frames) {
                            val v = (mono[i] * g).toInt()
                            mono[i] = (if (v > 32767) 32767 else if (v < -32768) -32768 else v).toShort()
                        }
                    }
                    Status.micLevel = rms(mono, frames)
                    try {
                        onFrame(mono, frames)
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
class SpeechPlayer(private val usage: Int = AudioAttributes.USAGE_MEDIA) {

    companion object {
        const val RATE = 24000
    }

    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var running = true
    @Volatile private var framesWritten = 0L
    @Volatile private var lastEnqueueAt = 0L
    private val track: AudioTrack
    private val thread: Thread

    init {
        val minBuf = AudioTrack.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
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
        lastEnqueueAt = System.currentTimeMillis()
        queue.offer(pcm)
    }

    /** Para de falar na hora (quando o Gemini é interrompido). */
    fun flush() {
        lastEnqueueAt = 0L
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
        // O Gemini manda a fala em pedaços; entre um pedaço e outro ainda conta como falando,
        // senão o microfone abre no meio e o Jarvis se interrompe com a própria voz.
        if (System.currentTimeMillis() - lastEnqueueAt < 800) return true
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
