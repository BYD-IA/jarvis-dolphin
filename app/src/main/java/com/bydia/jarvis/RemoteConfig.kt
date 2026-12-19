package com.bydia.jarvis

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Configuração que fica no GitHub (config/jarvis.json).
 * Mudar esse arquivo muda o Jarvis sem precisar de APK novo.
 */
data class JarvisConfig(
    val model: String,
    val voice: String,
    val systemPrompt: String,
    val idleTimeoutSec: Int,
    val translateIdleTimeoutSec: Int,
    val wakeWords: List<String>,
    val monthlyLimitMinutes: Int,
    val micThreshold: Int,
    val micSource: Int,
    val speakerUsage: Int,
    val gateMic: Boolean,
    val advancedSetup: Boolean,
    val vadSilenceMs: Int,
    val musicMode: String,
    val duckPercent: Int,
    val wakeGrammar: Boolean,
    val wakeMinConf: Double,
    val micGain: Double
) {
    companion object {
        const val URL =
            "https://raw.githubusercontent.com/BYD-IA/jarvis-dolphin/main/config/jarvis.json"

        val DEFAULT = JarvisConfig(
            model = "gemini-3.8-live",
            voice = "Charon",
            systemPrompt = "Você é o Jarvis, assistente de voz de um BYD Dolphin GS. " +
                "O dono é motorista de aplicativo. Fale sempre em português do Brasil, " +
                "de forma curta, natural e simpática, porque ele está dirigindo. " +
                "Quando ele pedir para traduzir uma corrida com passageiro estrangeiro, chame a função modo_traducao.",
            idleTimeoutSec = 10,
            translateIdleTimeoutSec = 90,
            wakeWords = listOf("jarvis", "jarbas", "jarvas", "javis", "jarvi", "já vis", "jair vis", "java", "javas", "jarva", "jaba", "chaves", "jardas"),
            monthlyLimitMinutes = 0,
            micThreshold = 150,
            micSource = -1,
            speakerUsage = 12,
            gateMic = true,
            advancedSetup = true,
            vadSilenceMs = 700,
            musicMode = "auto",
            duckPercent = 25,
            wakeGrammar = true,
            wakeMinConf = 0.5,
            micGain = 4.0
        )

        fun parse(text: String): JarvisConfig {
            val o = JSONObject(text)
            val d = DEFAULT
            val words = mutableListOf<String>()
            val arr = o.optJSONArray("wakeWords")
            if (arr != null) {
                for (i in 0 until arr.length()) words.add(arr.getString(i).lowercase())
            }
            return JarvisConfig(
                model = o.optString("model", d.model),
                voice = o.optString("voice", d.voice),
                systemPrompt = o.optString("systemPrompt", d.systemPrompt),
                idleTimeoutSec = o.optInt("idleTimeoutSec", d.idleTimeoutSec),
                translateIdleTimeoutSec = o.optInt("translateIdleTimeoutSec", d.translateIdleTimeoutSec),
                wakeWords = (d.wakeWords + words).distinct(),
                monthlyLimitMinutes = o.optInt("monthlyLimitMinutes", d.monthlyLimitMinutes),
                micThreshold = o.optInt("micThreshold", d.micThreshold),
                micSource = o.optInt("micSource", d.micSource),
                speakerUsage = o.optInt("speakerUsage", d.speakerUsage),
                gateMic = o.optBoolean("gateMic", d.gateMic),
                advancedSetup = o.optBoolean("advancedSetup", d.advancedSetup),
                vadSilenceMs = o.optInt("vadSilenceMs", d.vadSilenceMs),
                musicMode = o.optString("musicMode", d.musicMode),
                duckPercent = o.optInt("duckPercent", d.duckPercent),
                wakeGrammar = o.optBoolean("wakeGrammar", d.wakeGrammar),
                wakeMinConf = o.optDouble("wakeMinConf", d.wakeMinConf),
                micGain = o.optDouble("micGain", d.micGain)
            )
        }
    }
}

object RemoteConfig {
    private const val TAG = "JarvisConfig"

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** Carrega a config salva (ou a padrão). */
    fun cached(prefs: Prefs): JarvisConfig {
        val text = prefs.cachedConfig
        if (text.isBlank()) return JarvisConfig.DEFAULT
        return try {
            JarvisConfig.parse(text)
        } catch (e: Exception) {
            JarvisConfig.DEFAULT
        }
    }

    /** Baixa a config nova do GitHub. Chamar fora da thread principal. */
    fun refresh(prefs: Prefs): JarvisConfig {
        return try {
            val req = Request.Builder()
                .url(JarvisConfig.URL + "?t=" + System.currentTimeMillis())
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return cached(prefs)
                val body = resp.body?.string() ?: return cached(prefs)
                val cfg = JarvisConfig.parse(body)
                prefs.cachedConfig = body
                Status.configInfo = "Config do GitHub atualizada às " +
                    java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
                cfg
            }
        } catch (e: Exception) {
            Log.w(TAG, "Sem config nova: ${e.message}")
            Status.configInfo = "Não consegui baixar a config: ${e.message}"
            cached(prefs)
        }
    }
}
