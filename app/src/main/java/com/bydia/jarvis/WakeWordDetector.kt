package com.bydia.jarvis

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Escuta a palavra "Jarvis" sem internet, usando o Vosk (modelo pequeno em português).
 * Não gasta nada do Gemini: só reconhece fala localmente.
 */
class WakeWordDetector(private val context: Context) {

    companion object {
        private const val TAG = "JarvisWake"
        private const val MODEL_DIR = "model-pt"
        private val LOAD_LOCK = Any()
        private const val MODEL_URL =
            "https://github.com/BYD-IA/jarvis-dolphin/releases/download/modelo-voz/vosk-model-small-pt-0.3.zip"
    }

    private var model: Model? = null
    private var recognizer: Recognizer? = null
    @Volatile var wakeWords: List<String> = JarvisConfig.DEFAULT.wakeWords
        set(value) {
            field = value
            Status.activeWakeWords = value.joinToString(", ")
        }

    /**
     * Carrega o modelo de voz. Na primeira vez ele é baixado do GitHub (uns 30 MB) e fica guardado
     * no carro, assim as atualizações do app ficam pequenas.
     */
    fun load(): Boolean = synchronized(LOAD_LOCK) {
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val target = File(context.filesDir, MODEL_DIR)
            if (!isInstalled(target)) {
                Status.state = "Baixando a escuta do Jarvis (só na primeira vez)..."
                val zip = File(context.cacheDir, "modelo-voz.zip")
                if (!zip.exists() || zip.length() < 20_000_000L) {
                    if (!Downloader.download(MODEL_URL, zip, "Baixando a escuta do Jarvis")) {
                        Status.lastError = "Não consegui baixar a escuta do 'Jarvis'. Vou tentar de novo em 1 minuto."
                        return@synchronized false
                    }
                }
                Status.state = "Instalando a escuta do Jarvis..."
                val tmp = File(context.filesDir, "$MODEL_DIR-novo")
                tmp.deleteRecursively()
                unzipStripRoot(zip, tmp)
                File(tmp, ".ok").writeText("ok")
                target.deleteRecursively()
                if (!tmp.renameTo(target)) {
                    Status.lastError = "Não consegui instalar a escuta do 'Jarvis'."
                    return@synchronized false
                }
                zip.delete()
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

    private fun isInstalled(dir: File): Boolean =
        (File(dir, "final.mdl").exists() || File(dir, "am/final.mdl").exists()) &&
            (File(dir, ".ok").exists() || File(dir, ".version").exists())

    /** Descompacta tirando a pasta de cima (vosk-model-small-pt-0.3/...). */
    private fun unzipStripRoot(zip: File, dest: File) {
        dest.mkdirs()
        val base = dest.canonicalPath + File.separator
        ZipInputStream(zip.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.substringAfter('/', "")
                if (name.isBlank()) continue
                val out = File(dest, name)
                if (!out.canonicalPath.startsWith(base)) continue
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zis.copyTo(it) }
                }
            }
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
            if (isFinal) {
                Status.lastHeard = text
                Status.addHeard(text)
            }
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
