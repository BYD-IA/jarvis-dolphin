package com.bydia.jarvis

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/**
 * Toca bipes por canais de som diferentes, um de cada vez:
 * teste 1 = 1 bipe (mídia), teste 2 = 2 bipes (assistente),
 * teste 3 = 3 bipes (navegação), teste 4 = 4 bipes (alarme).
 * Quem ouvir diz quais números saíram no alto-falante.
 */
object SoundTest {

    val USAGES = listOf(
        AudioAttributes.USAGE_MEDIA to "mídia",
        AudioAttributes.USAGE_ASSISTANT to "assistente",
        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE to "navegação",
        AudioAttributes.USAGE_ALARM to "alarme"
    )

    private var tts: TextToSpeech? = null

    fun runAll(context: Context) {
        val results = StringBuilder()
        Thread {
            for ((index, pair) in USAGES.withIndex()) {
                val (usage, name) = pair
                val n = index + 1
                Status.soundTest = "Tocando teste $n ($name): $n bipe(s)"
                val r = try {
                    playBeeps(usage, n)
                } catch (e: Exception) {
                    "erro ${e.message}"
                }
                results.append(n).append(" ").append(name).append(": ").append(r).append("; ")
                Status.soundTest = "Tocando teste $n ($name): $n bipe(s) — $r"
                Thread.sleep(1500)
            }
            Status.soundTest = "Teste 5: voz do sistema falando \"teste cinco\"..."
            val done = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    tts?.shutdown()
                    tts = TextToSpeech(context.applicationContext) { st ->
                        if (st == TextToSpeech.SUCCESS) {
                            tts?.setLanguage(Locale("pt", "BR"))
                            val r = tts?.speak("Teste cinco", TextToSpeech.QUEUE_FLUSH, null, "t5")
                            results.append("5 voz: ").append(if (r == TextToSpeech.SUCCESS) "ok" else "falhou ($r)")
                        } else {
                            results.append("5 voz: sem motor de voz ($st)")
                        }
                        done.countDown()
                    }
                } catch (e: Exception) {
                    results.append("5 voz: erro ${e.message}")
                    done.countDown()
                }
            }
            done.await(8, java.util.concurrent.TimeUnit.SECONDS)
            Thread.sleep(2500)
            Status.soundTest = "Fim. Quais números você ouviu (1 a 5)? Detalhes: $results"
        }.start()
    }

    private fun playBeeps(usage: Int, count: Int): String {
        val rate = 24000
        val beep = (rate * 0.25).toInt()
        val gap = (rate * 0.2).toInt()
        val total = count * (beep + gap)
        val pcm = ShortArray(total)
        for (b in 0 until count) {
            val start = b * (beep + gap)
            for (i in 0 until beep) {
                pcm[start + i] = (sin(2 * PI * 880.0 * i / rate) * 12000).toInt().toShort()
            }
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(total * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        val written = track.write(pcm, 0, total)
        track.play()
        Thread.sleep(150)
        val playing = track.playState == AudioTrack.PLAYSTATE_PLAYING
        Thread.sleep((total * 1000L / rate) + 150)
        val head = track.playbackHeadPosition
        track.stop()
        track.release()
        return "escreveu $written, tocando=${if (playing) "sim" else "não"}, avançou $head"
    }
}
