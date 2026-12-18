package com.bydia.jarvis

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/**
 * Escuta a palavra "Jarvis" sem internet, usando o Vosk (modelo pequeno em português).
 * Não gasta nada do Gemini: só reconhece fala localmente.
 */
class WakeWordDetector(private val context: Context) {

    companion object {
        private const val TAG = "JarvisWake"
        private const val ASSET_DIR = "model-pt"
    }

    private var model: Model? = null
    private var recognizer: Recognizer? = null
    @Volatile var wakeWords: List<String> = JarvisConfig.DEFAULT.wakeWords

    /** Copia o modelo para a memória do app (só na primeira vez) e carrega. Demora alguns segundos. */
    fun load(): Boolean {
        return try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val target = File(context.filesDir, ASSET_DIR)
            val marker = File(target, ".version")
            val version = BuildConfig.VERSION_CODE.toString()
            if (!marker.exists() || marker.readText() != version) {
                target.deleteRecursively()
                copyAssets(ASSET_DIR, target)
                marker.writeText(version)
            }
            val m = Model(target.absolutePath)
            model = m
            recognizer = Recognizer(m, MicCapture.RATE.toFloat())
            true
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao carregar o modelo de voz", e)
            Status.lastError = "Falha ao carregar a escuta do 'Jarvis': ${e.message}"
            false
        }
    }

    private fun copyAssets(path: String, dest: File) {
        val list = context.assets.list(path) ?: emptyArray()
        if (list.isEmpty()) {
            dest.parentFile?.mkdirs()
            context.assets.open(path).use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
        } else {
            dest.mkdirs()
            for (name in list) copyAssets("$path/$name", File(dest, name))
        }
    }

    /** Devolve true quando ouviu a palavra de chamada. */
    fun process(data: ShortArray, n: Int): Boolean {
        val rec = recognizer ?: return false
        val isFinal = rec.acceptWaveForm(data, n)
        val text = try {
            if (isFinal) JSONObject(rec.result).optString("text", "")
            else JSONObject(rec.partialResult).optString("partial", "")
        } catch (_: Exception) {
            ""
        }
        if (text.isNotBlank()) {
            if (isFinal) Status.lastHeard = text
            if (matches(text)) {
                Status.lastHeard = text
                rec.reset()
                return true
            }
        }
        return false
    }

    fun reset() {
        try { recognizer?.reset() } catch (_: Exception) { }
    }

    private fun matches(text: String): Boolean {
        val t = " " + text.lowercase() + " "
        return wakeWords.any { w -> t.contains(" ${w.trim()} ") || t.contains(" ${w.trim()}") }
    }

    fun release() {
        try { recognizer?.close() } catch (_: Exception) { }
        try { model?.close() } catch (_: Exception) { }
        recognizer = null
        model = null
    }
}
