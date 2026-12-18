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
