package com.bydia.jarvis

/** Estado atual do Jarvis, mostrado na tela. */
object Status {
    @Volatile var state: String = "Desligado"
    @Volatile var lastHeard: String = ""
    @Volatile var lastError: String = ""
    @Volatile var translateMode: Boolean = false
    @Volatile var updateInfo: String = ""
    @Volatile var micInfo: String = ""
    @Volatile var micReport: String = ""
    @Volatile var micLevel: Int = 0
    @Volatile var lastSession: String = ""
    @Volatile var audioFocus: String = ""
    @Volatile var soundTest: String = ""
    @Volatile var musicInfo: String = ""
    @Volatile var activeWakeWords: String = ""
    @Volatile var wakeMode: String = ""
    @Volatile var configInfo: String = ""
    private val history = ArrayDeque<String>()

    /** Guarda as últimas frases que a escuta entendeu, para ajustar a palavra "Jarvis". */
    @Synchronized fun addHeard(text: String) {
        history.addFirst(text)
        while (history.size > 8) history.removeLast()
    }

    @Synchronized fun heardHistory(): String = history.joinToString("  |  ")
    @Volatile var downloadLabel: String = ""
    @Volatile var downloadProgress: Int = -1
    @Volatile var downloadDone: Long = 0L
    @Volatile var downloadTotal: Long = 0L
}
