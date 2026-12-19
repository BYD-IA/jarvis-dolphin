package com.bydia.jarvis

import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * Conversa por voz em tempo real com o Gemini (Live API, WebSocket).
 */
class GeminiLiveClient(
    private val apiKey: String,
    private val config: JarvisConfig,
    private val listener: Listener
) {

    interface Listener {
        fun onReady()
        fun onAudio(pcm24k: ByteArray)
        fun onInterrupted()
        fun onTurnComplete()
        fun onToolCall(id: String, name: String, args: JSONObject): JSONObject
        fun onText(user: String?, model: String?)
        fun onClosed(reason: String)
    }

    companion object {
        private const val TAG = "JarvisGemini"
        private const val ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        private val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    private var ws: WebSocket? = null
    @Volatile var ready = false
        private set
    @Volatile private var closed = false

    fun connect() {
        val req = Request.Builder()
            .url("$ENDPOINT?key=$apiKey")
            .build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(buildSetup().toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handle(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handle(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish("Conexão encerrada ($code) $reason")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish("Conexão encerrada ($code) $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val extra = try { response?.body?.string() ?: "" } catch (_: Exception) { "" }
                finish("Falha na conexão: ${t.message} ${response?.code ?: ""} $extra".trim())
            }
        })
    }

    private fun finish(reason: String) {
        if (closed) return
        closed = true
        ready = false
        listener.onClosed(reason)
    }

    private fun buildSetup(): JSONObject {
        val tools = JSONArray().put(
            JSONObject().put(
                "functionDeclarations", JSONArray()
                    .put(
                        JSONObject()
                            .put("name", "encerrar_conversa")
                            .put("description", "Encerra a conversa e volta a esperar a palavra Jarvis. Use quando o motorista se despedir ou disser que é só isso.")
                    )
                    .put(
                        JSONObject()
                            .put("name", "modo_traducao")
                            .put("description", "Liga ou desliga o modo de tradução de corrida com passageiro estrangeiro.")
                            .put(
                                "parameters", JSONObject()
                                    .put("type", "OBJECT")
                                    .put(
                                        "properties", JSONObject()
                                            .put("ativo", JSONObject().put("type", "BOOLEAN").put("description", "true para ligar, false para desligar"))
                                            .put("idioma", JSONObject().put("type", "STRING").put("description", "Idioma do passageiro, se souber (ex.: inglês, espanhol)"))
                                    )
                                    .put("required", JSONArray().put("ativo"))
                            )
                    )
                    .put(
                        JSONObject()
                            .put("name", "uso_do_mes")
                            .put("description", "Informa quantos minutos de conversa com a IA foram usados neste mês.")
                    )
            )
        )

        val setup = JSONObject()
            .put("model", "models/${config.model}")
            .put(
                "generationConfig", JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig", JSONObject().put(
                            "voiceConfig", JSONObject().put(
                                "prebuiltVoiceConfig", JSONObject().put("voiceName", config.voice)
                            )
                        )
                    )
            )
            .put(
                "systemInstruction", JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", systemText()))
                )
            )
            .put("tools", tools)
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
        if (config.advancedSetup) {
            // Detecta fala mais fácil (passageiro no banco de trás) e não deixa a conversa
            // acumular áudio antigo para sempre (isso encarece cada resposta).
            setup.put(
                "realtimeInputConfig", JSONObject().put(
                    "automaticActivityDetection", JSONObject()
                        .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                        .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                        .put("prefixPaddingMs", 200)
                        .put("silenceDurationMs", config.vadSilenceMs)
                )
            )
            setup.put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        }
        return JSONObject().put("setup", setup)
    }

    private fun systemText(): String {
        val translate = if (Status.translateMode) {
            "\n\nMODO TRADUÇÃO ATIVO: você é intérprete entre o motorista (português) e o passageiro. " +
                "Quando ouvir português, repita em voz alta a tradução no idioma do passageiro. " +
                "Quando ouvir outro idioma, diga em português o que o passageiro falou. " +
                "Traduza fielmente, sem comentar, até o motorista pedir para parar a tradução. " +
                "Responda SÓ com a tradução, curta e direta. Se a frase vier curta ou cortada, traduza mesmo assim. " +
                "Nunca fique em silêncio quando alguém falar. Se o motorista disser 'parar tradução' ou 'Jarvis, para', " +
                "chame a função modo_traducao com ativo=false."
        } else ""
        return config.systemPrompt + translate
    }

    private fun handle(text: String) {
        val msg = try { JSONObject(text) } catch (e: Exception) { return }

        if (msg.has("setupComplete")) {
            ready = true
            listener.onReady()
            return
        }

        msg.optJSONObject("serverContent")?.let { sc ->
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val data = inline.optString("data", "")
                    if (data.isNotEmpty()) {
                        listener.onAudio(Base64.decode(data, Base64.DEFAULT))
                    }
                }
            }
            val userText = sc.optJSONObject("inputTranscription")?.optString("text", null)
            val modelText = sc.optJSONObject("outputTranscription")?.optString("text", null)
            if (userText != null || modelText != null) listener.onText(userText, modelText)
            if (sc.optBoolean("interrupted", false)) listener.onInterrupted()
            if (sc.optBoolean("turnComplete", false)) listener.onTurnComplete()
        }

        msg.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            val responses = JSONArray()
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val id = call.optString("id", "")
                val name = call.optString("name", "")
                val args = call.optJSONObject("args") ?: JSONObject()
                val result = try {
                    listener.onToolCall(id, name, args)
                } catch (e: Exception) {
                    JSONObject().put("erro", e.message ?: "falha")
                }
                responses.put(
                    JSONObject().put("id", id).put("name", name).put("response", result)
                )
            }
            ws?.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString())
        }

        if (msg.has("goAway")) {
            Log.i(TAG, "Servidor pediu para encerrar a sessão")
        }
    }

    /** Envia um pedaço do microfone (PCM 16 kHz). */
    fun sendAudio(data: ShortArray, n: Int) {
        if (!ready) return
        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) bb.putShort(data[i])
        val b64 = Base64.encodeToString(bb.array(), Base64.NO_WRAP)
        val msg = JSONObject().put(
            "realtimeInput", JSONObject().put(
                "audio", JSONObject().put("data", b64).put("mimeType", "audio/pcm;rate=16000")
            )
        )
        ws?.send(msg.toString())
    }

    /** Manda um texto como se fosse o motorista falando (para avisos do sistema). */
    fun sendText(text: String) {
        if (!ready) return
        ws?.send(JSONObject().put("realtimeInput", JSONObject().put("text", text)).toString())
    }

    fun close() {
        try { ws?.close(1000, "fim") } catch (_: Exception) { }
        finish("Encerrado")
    }
}
