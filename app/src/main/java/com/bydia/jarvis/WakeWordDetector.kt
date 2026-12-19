package com.bydia.jarvis

import android.content.Context
import android.util.Log
import org.json.JSONArray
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
            buildRecognizer()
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

    private val recLock = Any()
    @Volatile private var grammarMode = true
    @Volatile private var minConf = 0.5
    private var builtFor = ""

    /** Aplica a config (palavras, modo de escuta). Recria o reconhecedor se precisar. */
    fun configure(cfg: JarvisConfig) {
        wakeWords = cfg.wakeWords
        minConf = cfg.wakeMinConf
        grammarMode = cfg.wakeGrammar
        val key = "$grammarMode|" + cfg.wakeWords.joinToString(",")
        if (model != null && key != builtFor) buildRecognizer()
    }

    /**
     * Modo "lista fechada": o reconhecedor só escolhe entre as palavras de chamada ou "outra coisa".
     * Acerta muito mais o nome do que tentar entender qualquer frase.
     */
    private fun buildRecognizer() = synchronized(recLock) {
        val m = model ?: return@synchronized
        try { recognizer?.close() } catch (_: Exception) { }
        recognizer = null
        builtFor = "$grammarMode|" + wakeWords.joinToString(",")
        if (grammarMode) {
            try {
                val arr = JSONArray()
                for (w in wakeWords) if (!w.contains(" ")) arr.put(w)
                arr.put("[unk]")
                val r = Recognizer(m, MicCapture.RATE.toFloat(), arr.toString())
                r.setWords(true)
                recognizer = r
                Status.wakeMode = "lista fechada"
                return@synchronized
            } catch (e: Throwable) {
                Log.w(TAG, "Lista fechada não funcionou: ${e.message}")
                Status.wakeMode = "livre (lista fechada falhou: ${e.message})"
            }
        } else {
            Status.wakeMode = "livre"
        }
        try {
            recognizer = Recognizer(m, MicCapture.RATE.toFloat())
        } catch (e: Throwable) {
            Status.lastError = "Falha ao criar a escuta: ${e.message}"
        }
    }

    /** Devolve true quando ouviu a palavra de chamada. */
    fun process(data: ShortArray, n: Int): Boolean = synchronized(recLock) {
        val rec = recognizer ?: return@synchronized false
        val isFinal = rec.acceptWaveForm(data, n)
        if (isFinal) {
            val json = try { JSONObject(rec.result) } catch (_: Exception) { return@synchronized false }
            val text = json.optString("text", "")
            val words = json.optJSONArray("result")
            if (words != null && words.length() > 0) {
                // Modo com confiança por palavra.
                val shown = StringBuilder()
                var hit = false
                for (i in 0 until words.length()) {
                    val w = words.optJSONObject(i) ?: continue
                    val word = w.optString("word", "")
                    val conf = w.optDouble("conf", 0.0)
                    if (word == "[unk]") continue
                    shown.append(word).append(" (").append((conf * 100).toInt()).append("%) ")
                    if (isWake(word) && conf >= minConf) hit = true
                }
                if (shown.isNotBlank()) {
                    Status.lastHeard = shown.toString().trim()
                    Status.addHeard(Status.lastHeard)
                }
                if (hit) {
                    rec.reset()
                    return@synchronized true
                }
                return@synchronized false
            }
            if (text.isNotBlank()) {
                Status.lastHeard = text
                Status.addHeard(text)
                if (matches(text)) {
                    rec.reset()
                    return@synchronized true
                }
            }
            return@synchronized false
        }
        if (!grammarMode) {
            val partial = try { JSONObject(rec.partialResult).optString("partial", "") } catch (_: Exception) { "" }
            if (partial.isNotBlank() && matches(partial)) {
                Status.lastHeard = partial
                rec.reset()
                return@synchronized true
            }
        }
        false
    }

    fun reset() {
        synchronized(recLock) { try { recognizer?.reset() } catch (_: Exception) { } }
    }

    private fun isWake(word: String): Boolean = wakeWords.any { it.trim().equals(word.trim(), ignoreCase = true) }

    private fun matches(text: String): Boolean {
        val t = " " + text.lowercase() + " "
        return wakeWords.any { w -> t.contains(" ${w.trim()} ") || t.contains(" ${w.trim()}") }
    }

    fun release() = synchronized(recLock) {
        try { recognizer?.close() } catch (_: Exception) { }
        try { model?.close() } catch (_: Exception) { }
        recognizer = null
        model = null
    }
}
