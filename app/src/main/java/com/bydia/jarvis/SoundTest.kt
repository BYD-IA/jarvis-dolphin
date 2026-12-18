package com.bydia.jarvis

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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

    fun runAll() {
        Thread {
            for ((index, pair) in USAGES.withIndex()) {
                val (usage, name) = pair
                val n = index + 1
                Status.soundTest = "Tocando teste $n ($name): $n bipe(s)"
                try {
                    playBeeps(usage, n)
                } catch (e: Exception) {
                    Status.soundTest = "Teste $n ($name) falhou: ${e.message}"
                }
                Thread.sleep(1500)
            }
            Status.soundTest = "Fim do teste de som. Quais números você ouviu (1 a 4)?"
        }.start()
    }

    private fun playBeeps(usage: Int, count: Int) {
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
        track.write(pcm, 0, total)
        track.play()
        Thread.sleep((total * 1000L / rate) + 300)
        track.stop()
        track.release()
    }
}
