package com.bydia.jarvis

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale

/**
 * O coração do Jarvis: fica rodando em segundo plano, escuta "Jarvis"
 * e abre a conversa por voz com o Gemini.
 */
class JarvisService : Service() {

    companion object {
        private const val TAG = "JarvisService"
        private const val CHANNEL = "jarvis"
        private const val CHANNEL_UPDATE = "jarvis_update"
        private const val NOTIF_ID = 1
        private const val NOTIF_UPDATE_ID = 2
        const val ACTION_WAKE = "com.bydia.jarvis.WAKE"
        const val ACTION_CHECK_UPDATE = "com.bydia.jarvis.CHECK_UPDATE"
        private const val UPDATE_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private const val MAX_BUFFER_FRAMES = 60

        @Volatile var running = false
            private set

        fun start(context: Context, action: String? = null) {
            val i = Intent(context, JarvisService::class.java)
            if (action != null) i.action = action
            ContextCompat.startForegroundService(context, i)
        }
    }

    private enum class State { LOADING, IDLE, CONNECTING, ACTIVE }

    private val lock = Any()
    @Volatile private var state = State.LOADING
    private lateinit var prefs: Prefs
    @Volatile private var config: JarvisConfig = JarvisConfig.DEFAULT

    private var mic: MicCapture? = null
    private var wake: WakeWordDetector? = null
    private var player: SpeechPlayer? = null
    private var client: GeminiLiveClient? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var tone: ToneGenerator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null

    private var savedMusicVolume = -1
    private var duckedTo = -1

    private fun voiceAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(config.speakerUsage)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Pede o som do carro para o Jarvis (a multimídia só toca quem tem o "foco" de áudio). */
    private fun requestFocus(gain: Int = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            val req = AudioFocusRequest.Builder(gain)
                .setAudioAttributes(voiceAttributes())
                .setOnAudioFocusChangeListener { }
                .build()
            val r = am.requestAudioFocus(req)
            focusRequest = req
            Status.audioFocus = if (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "liberado" else "negado ($r)"
        } catch (e: Exception) {
            Status.audioFocus = "erro: ${e.message}"
        }
    }

    /**
     * Abaixa a música enquanto a conversa está aberta.
     * Se a voz do Jarvis sai pelo mesmo volume da música, pausa a música em vez de abaixar
     * (senão abaixaria o Jarvis junto).
     */
    private fun duckMusic() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ourStream = try { voiceAttributes().volumeControlStream } catch (_: Exception) { AudioManager.STREAM_MUSIC }
        // Se a voz do Jarvis usa o mesmo volume da música, abaixar a música abaixaria ele junto:
        // nesse caso sempre pausa, seja qual for a config.
        val pause = config.musicMode == "pause" || ourStream == AudioManager.STREAM_MUSIC
        if (config.musicMode == "off") {
            requestFocus()
            Status.musicInfo = "Música: sem mudança"
            return
        }
        if (pause) {
            requestFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            Status.musicInfo = "Música: pausada durante a conversa"
            return
        }
        requestFocus()
        try {
            val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val target = maxOf(1, vol * config.duckPercent / 100)
            if (vol > target) {
                savedMusicVolume = vol
                duckedTo = target
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
            Status.musicInfo = "Música: abaixada de $vol para $target (voz do Jarvis no volume $ourStream)"
        } catch (e: Exception) {
            Status.musicInfo = "Música: não consegui abaixar (${e.message})"
            requestFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        }
    }

    private fun restoreMusic() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (savedMusicVolume >= 0) {
                // Só volta se ninguém mexeu no volume durante a conversa.
                if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == duckedTo) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusicVolume, 0)
                }
            }
        } catch (_: Exception) {
        }
        savedMusicVolume = -1
        duckedTo = -1
    }

    private fun abandonFocus() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
        } catch (_: Exception) {
        }
        focusRequest = null
    }

    private lateinit var worker: HandlerThread
    private lateinit var bg: Handler

    private val pending = ArrayList<ShortArray>()
    @Volatile private var lastActivity = 0L
    @Volatile private var sessionStart = 0L
    @Volatile private var endRequested = false
    @Volatile private var reconnectRequested = false
    @Volatile private var connectStart = 0L
    @Volatile private var sessionGen = 0
    @Volatile private var lastLoudAt = 0L
    @Volatile private var noiseFloor = 150.0
    private val preroll = ArrayDeque<ShortArray>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        config = RemoteConfig.cached(prefs)
        createChannels()
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification("Carregando..."),
            if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        )
        running = true
        Status.state = "Carregando a escuta..."

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:service").apply {
            setReferenceCounted(false)
            acquire()
        }

        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 100) } catch (_: Exception) { null }
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setLanguage(Locale("pt", "BR"))
                ttsReady = true
            }
        }

        worker = HandlerThread("jarvis-worker").also { it.start() }
        bg = Handler(worker.looper)
        bg.post { initAudio() }
        bg.postDelayed(monitor, 500)
        bg.postDelayed({ backgroundTasks(force = false) }, 5_000)
        bg.postDelayed(configRefresher, 10 * 60_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_WAKE -> bg.post { onWake() }
            ACTION_CHECK_UPDATE -> bg.post { backgroundTasks(force = true) }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        Status.state = "Desligado"
        try { bg.removeCallbacksAndMessages(null) } catch (_: Exception) { }
        endSession(sayGoodbye = false)
        restoreMusic()
        mic?.stop()
        wake?.release()
        player?.release()
        tts?.shutdown()
        tone?.release()
        try { worker.quitSafely() } catch (_: Exception) { }
        try { wakeLock?.release() } catch (_: Exception) { }
        super.onDestroy()
    }

    // ---------- Inicialização ----------

    private fun initAudio() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Status.state = "Sem permissão de microfone. Abra o app Jarvis e permita."
            return
        }
        if (player == null) player = SpeechPlayer(config.speakerUsage)
        val w = WakeWordDetector(this)
        w.wakeWords = config.wakeWords
        if (!w.load()) {
            Status.state = "Sem a escuta do Jarvis ainda. Tentando de novo em 1 minuto..."
            if (running) bg.postDelayed({ initAudio() }, 60_000)
            return
        }
        w.configure(config)
        wake = w
        val m = MicCapture(config.micSource) { data, n -> onMicFrame(data, n) }
        m.gain = config.micGain
        if (!m.start()) {
            Status.state = "Microfone indisponível"
            return
        }
        mic = m
        setState(State.IDLE)
    }

    private fun setState(s: State) {
        state = s
        val text = when (s) {
            State.LOADING -> "Carregando..."
            State.IDLE -> "Esperando você dizer \"Jarvis\""
            State.CONNECTING -> "Conectando..."
            State.ACTIVE -> if (Status.translateMode) "Modo tradução ligado" else "Conversando"
        }
        Status.state = text
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    // ---------- Microfone ----------

    private fun onMicFrame(data: ShortArray, n: Int) {
        when (state) {
            State.IDLE -> {
                val w = wake ?: return
                if (w.process(data, n)) {
                    bg.post { onWake() }
                }
            }
            State.CONNECTING -> synchronized(lock) {
                if (pending.size < MAX_BUFFER_FRAMES) pending.add(data.copyOf(n))
            }
            State.ACTIVE -> {
                val now = System.currentTimeMillis()
                val p = player
                if (p != null && p.isSpeaking()) {
                    // Enquanto o Jarvis fala, não manda o microfone (evita ele ouvir a própria voz).
                    lastActivity = now
                    preroll.clear()
                    return
                }
                val level = MicCapture.rms(data, n)
                val threshold = maxOf(config.micThreshold, (noiseFloor * 2.5).toInt())
                if (!config.gateMic) {
                    if (level > threshold) lastActivity = now
                    client?.sendAudio(data, n)
                    return
                }
                if (level > threshold) {
                    if (now - lastLoudAt > 1500) {
                        // Começo de fala: manda também o pedacinho de antes, pra não cortar a primeira sílaba.
                        for (f in preroll) client?.sendAudio(f, f.size)
                    }
                    preroll.clear()
                    lastLoudAt = now
                    lastActivity = now
                    client?.sendAudio(data, n)
                } else {
                    noiseFloor = noiseFloor * 0.98 + level * 0.02
                    if (now - lastLoudAt < 1500) {
                        // Um pouco de silêncio depois da fala, pro Gemini saber que a pessoa terminou.
                        client?.sendAudio(data, n)
                    } else {
                        // Silêncio longo: não manda (silêncio também é cobrado).
                        preroll.addLast(data.copyOf(n))
                        while (preroll.size > 3) preroll.removeFirst()
                    }
                }
            }
            State.LOADING -> Unit
        }
    }

    // ---------- Conversa ----------

    private fun onWake() {
        if (state != State.IDLE) return
        val key = prefs.apiKey
        if (key.isBlank()) {
            say("Preciso da chave do Gemini. Abra o aplicativo Jarvis na tela e cole a chave.")
            return
        }
        val limit = config.monthlyLimitMinutes
        if (limit > 0 && prefs.usageSeconds() / 60 >= limit) {
            say("O limite de uso do mês acabou. Volto a funcionar no mês que vem.")
            return
        }
        duckMusic()
        beep(ToneGenerator.TONE_PROP_BEEP)
        synchronized(lock) { pending.clear() }
        endRequested = false
        sessionStart = System.currentTimeMillis()
        lastActivity = sessionStart
        setState(State.CONNECTING)
        // Atualiza a config em segundo plano para a próxima conversa.
        Thread { config = RemoteConfig.refresh(prefs); wake?.configure(config); mic?.gain = config.micGain }.start()

        startClient(key, greetIfQuiet = true)
    }

    /** Abre (ou reabre) a conversa com o Gemini sem encerrar a sessão do motorista. */
    private fun startClient(key: String, greetIfQuiet: Boolean) {
        val gen = ++sessionGen
        connectStart = System.currentTimeMillis()
        lastLoudAt = 0L
        preroll.clear()
        if (state != State.CONNECTING) setState(State.CONNECTING)
        val c = GeminiLiveClient(key, config, object : GeminiLiveClient.Listener {
            override fun onReady() {
                bg.post {
                    if (gen != sessionGen || state != State.CONNECTING) return@post
                    val buffered: List<ShortArray>
                    synchronized(lock) {
                        buffered = ArrayList(pending)
                        pending.clear()
                    }
                    setState(State.ACTIVE)
                    lastActivity = System.currentTimeMillis()
                    var loud = false
                    for (f in buffered) {
                        if (MicCapture.rms(f, f.size) > config.micThreshold) loud = true
                        client?.sendAudio(f, f.size)
                    }
                    if (greetIfQuiet && !loud) {
                        client?.sendText("(O motorista acabou de te chamar. Responda só: Oi, pode falar.)")
                    }
                }
            }

            override fun onAudio(pcm24k: ByteArray) {
                if (gen != sessionGen) return
                lastActivity = System.currentTimeMillis()
                Status.lastSession = "Gemini respondeu com voz"
                player?.enqueue(pcm24k)
            }

            override fun onInterrupted() {
                if (gen != sessionGen) return
                player?.flush()
            }

            override fun onTurnComplete() {
                if (gen != sessionGen) return
                lastActivity = System.currentTimeMillis()
            }

            override fun onToolCall(id: String, name: String, args: JSONObject): JSONObject {
                return handleTool(name, args)
            }

            override fun onText(user: String?, model: String?) {
                if (gen != sessionGen) return
                if (!user.isNullOrBlank()) {
                    Status.lastHeard = user
                    lastActivity = System.currentTimeMillis()
                }
            }

            override fun onClosed(reason: String) {
                bg.post { if (gen == sessionGen) onSessionClosed(reason) }
            }
        })
        client = c
        c.connect()
    }

    /** Reabre a conversa já com as instruções do modo tradução (bem mais confiável que mudar no meio). */
    private fun reconnect() {
        val key = prefs.apiKey
        val old = client
        client = null
        sessionGen++
        try { old?.close() } catch (_: Exception) { }
        synchronized(lock) { pending.clear() }
        startClient(key, greetIfQuiet = false)
    }

    private fun handleTool(name: String, args: JSONObject): JSONObject {
        return when (name) {
            "encerrar_conversa" -> {
                endRequested = true
                JSONObject().put("ok", true).put("instrucao", "Despeça-se em poucas palavras.")
            }
            "modo_traducao" -> {
                val on = args.optBoolean("ativo", true)
                Status.translateMode = on
                reconnectRequested = true
                bg.post { if (state == State.ACTIVE) setState(State.ACTIVE) }
                if (on) {
                    JSONObject().put("ok", true).put("instrucao", "Diga só: Modo tradução ligado, pode falar.")
                } else {
                    JSONObject().put("ok", true).put("instrucao", "Modo tradução desligado. Volte a conversar normalmente em português.")
                }
            }
            "uso_do_mes" -> {
                val min = prefs.usageSeconds() / 60
                JSONObject()
                    .put("minutos_usados", min)
                    .put("conversas", prefs.usageSessions())
                    .put("limite_minutos", if (config.monthlyLimitMinutes > 0) config.monthlyLimitMinutes else "sem limite")
            }
            else -> JSONObject().put("erro", "função desconhecida")
        }
    }

    private val configRefresher = object : Runnable {
        override fun run() {
            Thread {
                config = RemoteConfig.refresh(prefs)
                wake?.configure(config); mic?.gain = config.micGain
            }.start()
            if (running) bg.postDelayed(this, 10 * 60_000L)
        }
    }

    private val monitor = object : Runnable {
        override fun run() {
            try {
                if (state == State.ACTIVE || state == State.CONNECTING) {
                    val now = System.currentTimeMillis()
                    val speaking = player?.isSpeaking() == true
                    val timeout = (if (Status.translateMode) config.translateIdleTimeoutSec else config.idleTimeoutSec) * 1000L
                    if (reconnectRequested && state == State.ACTIVE && !speaking) {
                        reconnectRequested = false
                        reconnect()
                    } else if (state == State.CONNECTING && now - connectStart > 20_000) {
                        Status.lastError = "Demorou demais para conectar no Gemini"
                        endSession(sayGoodbye = false)
                        say("Não consegui conectar. Confere a internet.")
                    } else if (endRequested && !speaking) {
                        Status.lastSession = "Encerrou porque você se despediu"
                        endSession(sayGoodbye = false)
                    } else if (!speaking && now - lastActivity > timeout) {
                        Status.lastSession = "Encerrou por silêncio (não ouviu nada por ${timeout / 1000} s)"
                        endSession(sayGoodbye = true)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "monitor", e)
            }
            bg.postDelayed(this, 500)
        }
    }

    private fun endSession(sayGoodbye: Boolean) {
        val c = client
        client = null
        if (c != null) {
            c.close()
        }
        if (state == State.ACTIVE || state == State.CONNECTING) {
            if (sessionStart > 0) prefs.addUsage((System.currentTimeMillis() - sessionStart) / 1000)
            sessionStart = 0
            reconnectRequested = false
            Status.translateMode = false
            if (sayGoodbye) beep(ToneGenerator.TONE_PROP_ACK)
            bg.postDelayed({ if (state == State.IDLE) { restoreMusic(); abandonFocus() } }, 1200)
            wake?.reset()
            if (running) setState(State.IDLE)
        }
    }

    private fun onSessionClosed(reason: String) {
        if (state == State.ACTIVE || state == State.CONNECTING) {
            val wasConnecting = state == State.CONNECTING
            Status.lastError = reason
            Status.lastSession = "Conexão fechada: $reason"
            client = null
            endSession(sayGoodbye = false)
            if (wasConnecting) say("Não consegui falar com o Gemini agora.")
            else beep(ToneGenerator.TONE_PROP_NACK)
        }
    }

    // ---------- Sons e voz local ----------

    private fun beep(type: Int) {
        try { tone?.startTone(type, 150) } catch (_: Exception) { }
    }

    private fun say(text: String) {
        Status.lastError = text
        requestFocus()
        if (ttsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-local")
        } else {
            beep(ToneGenerator.TONE_PROP_NACK)
        }
    }

    // ---------- Config e atualização ----------

    private fun backgroundTasks(force: Boolean) {
        Thread {
            config = RemoteConfig.refresh(prefs)
            wake?.configure(config); mic?.gain = config.micGain
            val due = System.currentTimeMillis() - prefs.lastUpdateCheck > UPDATE_INTERVAL_MS
            if (force || due) {
                if (Updater.checkAndDownload(this, prefs)) notifyUpdate()
            }
        }.start()
        if (running) bg.postDelayed({ backgroundTasks(force = false) }, UPDATE_INTERVAL_MS)
    }

    private fun notifyUpdate() {
        val open = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_INSTALL, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_UPDATE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Jarvis: atualização pronta")
            .setContentText("Toque para instalar a versão nova")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_UPDATE_ID, n)
        if (state == State.IDLE) say("Tem atualização nova do Jarvis. Toque na notificação para instalar.")
    }

    private fun createChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Jarvis", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_UPDATE, "Atualizações do Jarvis", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun buildNotification(text: String): Notification {
        val open = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Jarvis")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }
}
