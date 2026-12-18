package com.bydia.jarvis

/** Estado atual do Jarvis, mostrado na tela. */
object Status {
    @Volatile var state: String = "Desligado"
    @Volatile var lastHeard: String = ""
    @Volatile var lastError: String = ""
    @Volatile var translateMode: Boolean = false
    @Volatile var updateInfo: String = ""
}
