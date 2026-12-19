package com.bydia.jarvis

import android.Manifest
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.provider.Settings

/** Descobre quem está usando o microfone e quais apps podem usar. */
object Diagnostics {

    data class MicApp(val label: String, val pkg: String, val suspect: Boolean, val system: Boolean)

    private val SUSPECT_WORDS = listOf(
        "voice", "speech", "asr", "vr", "assist", "xiaodi", "mic", "wakeup", "wake", "aispeech",
        "iflytek", "cerence", "nuance", "baidu", "duer", "talk", "listen", "audio", "record", "voz", "fala"
    )

    /** Apps que têm permissão de microfone liberada. Os suspeitos (nome de voz/assistente) vêm primeiro. */
    fun micApps(context: Context): List<MicApp> {
        val pm = context.packageManager
        val result = ArrayList<MicApp>()
        val pkgs: List<PackageInfo> = try {
            pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        } catch (e: Exception) {
            emptyList()
        }
        for (p in pkgs) {
            if (p.packageName == context.packageName) continue
            val perms = p.requestedPermissions ?: continue
            val flags = p.requestedPermissionsFlags ?: continue
            var granted = false
            for (i in perms.indices) {
                if (perms[i] == Manifest.permission.RECORD_AUDIO &&
                    (flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
                ) granted = true
            }
            if (!granted) continue
            val ai = p.applicationInfo ?: continue
            val label = try { pm.getApplicationLabel(ai).toString() } catch (_: Exception) { p.packageName }
            val text = (label + " " + p.packageName).lowercase()
            val suspect = SUSPECT_WORDS.any { text.contains(it) }
            val system = (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            result.add(MicApp(label, p.packageName, suspect, system))
        }
        return result.sortedWith(compareByDescending<MicApp> { it.suspect }.thenBy { it.label.lowercase() })
    }

    /** Resumo de quem está gravando agora e se o Jarvis está sendo silenciado. */
    fun recordingSummary(context: Context): String {
        val sb = StringBuilder()
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val configs = am.activeRecordingConfigurations
            sb.append("Gravações ativas agora: ").append(configs.size)
            for ((i, c) in configs.withIndex()) {
                sb.append("\n  ").append(i + 1).append(") fonte ")
                    .append(MicCapture.sourceName(c.clientAudioSource))
                try {
                    if (c.isClientSilenced) sb.append(", SILENCIADA pelo sistema")
                } catch (_: Throwable) {
                }
                try {
                    val dev = c.audioDevice
                    if (dev != null) sb.append(", microfone: ").append(dev.productName).append(" (tipo ").append(dev.type).append(")")
                } catch (_: Throwable) {
                }
            }
        } catch (e: Exception) {
            sb.append("Não consegui ler as gravações ativas: ").append(e.message)
        }
        for (key in listOf("voice_interaction_service", "assistant", "voice_recognition_service")) {
            try {
                val v = Settings.Secure.getString(context.contentResolver, key)
                if (!v.isNullOrBlank()) sb.append("\n").append(key).append(": ").append(v)
            } catch (_: Exception) {
            }
        }
        return sb.toString()
    }
}

/** Verifica se a depuração ADB já está ligada na multimídia (o que o botão do volante e os comandos do carro precisam). */
object AdbCheck {

    private fun prop(name: String): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("getprop", name))
        p.inputStream.bufferedReader().readText().trim().also { p.waitFor() }
    } catch (e: Exception) {
        "?"
    }

    private fun portOpen(host: String, port: Int): Boolean = try {
        java.net.Socket().use { s ->
            s.connect(java.net.InetSocketAddress(host, port), 1500)
            true
        }
    } catch (_: Exception) {
        false
    }

    /** Chamar fora da thread principal. */
    fun run(context: Context): String {
        val sb = StringBuilder()
        val adbSetting = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, -1)
        } catch (_: Exception) { -1 }
        sb.append("Depuração USB/ADB ligada nas configurações: ")
            .append(when (adbSetting) { 1 -> "SIM"; 0 -> "não"; else -> "não deu para ler" })
        val tcp = prop("service.adb.tcp.port")
        val tcpPersist = prop("persist.adb.tcp.port")
        sb.append("\nPorta de ADB pela rede configurada: ")
            .append(tcp.ifBlank { "-" }).append(" / ").append(tcpPersist.ifBlank { "-" })
        val ports = listOf(5555) + listOfNotNull(tcp.toIntOrNull(), tcpPersist.toIntOrNull())
        var open = false
        for (port in ports.distinct().filter { it > 0 }) {
            val ok = portOpen("127.0.0.1", port)
            sb.append("\nADB respondendo na porta ").append(port).append(": ").append(if (ok) "SIM" else "não")
            if (ok) open = true
        }
        sb.append("\n\nResultado: ").append(
            if (open) "o ADB JÁ ESTÁ LIGADO. Dá pra usar o botão do volante e os comandos do carro."
            else if (adbSetting == 1) "a depuração está ligada, mas não pela rede. Vai precisar ligar o ADB por Wi-Fi uma vez."
            else "o ADB está desligado. O resto do Jarvis funciona; botão do volante e comandos do carro ficariam de fora."
        )
        return sb.toString()
    }
}
