package com.bydia.jarvis

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Procura versão nova no GitHub (release "latest"), baixa e deixa pronta para instalar.
 */
object Updater {
    private const val TAG = "JarvisUpdater"
    private const val VERSION_URL =
        "https://github.com/BYD-IA/jarvis-dolphin/releases/latest/download/version.json"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** Devolve true se baixou uma versão nova. Chamar fora da thread principal. */
    fun checkAndDownload(context: Context, prefs: Prefs): Boolean {
        prefs.lastUpdateCheck = System.currentTimeMillis()
        try {
            val info = http.newCall(Request.Builder().url(VERSION_URL).build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Status.updateInfo = "Sem versão publicada ainda (${resp.code})"
                    return false
                }
                JSONObject(resp.body?.string() ?: "{}")
            }
            val remote = info.optInt("versionCode", 0)
            val current = BuildConfig.VERSION_CODE
            if (remote <= current) {
                Status.updateInfo = "Versão ${BuildConfig.VERSION_NAME} é a mais nova"
                return false
            }
            if (prefs.pendingUpdateVersion == remote && File(prefs.pendingUpdatePath).exists()) {
                Status.updateInfo = "Versão nova ${info.optString("versionName")} pronta para instalar"
                return true
            }
            val apkUrl = info.optString("apk", "")
            if (apkUrl.isBlank()) return false
            val dir = File(context.getExternalFilesDir(null), "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val out = File(dir, "jarvis-$remote.apk")
            Status.updateInfo = "Baixando versão ${info.optString("versionName")}..."
            http.newCall(Request.Builder().url(apkUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Status.updateInfo = "Falha ao baixar atualização (${resp.code})"
                    return false
                }
                resp.body?.byteStream()?.use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                } ?: return false
            }
            prefs.pendingUpdatePath = out.absolutePath
            prefs.pendingUpdateVersion = remote
            Status.updateInfo = "Versão nova ${info.optString("versionName")} pronta para instalar"
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao procurar atualização", e)
            Status.updateInfo = "Não consegui procurar atualização: ${e.message}"
            return false
        }
    }

    fun hasPending(prefs: Prefs): Boolean =
        prefs.pendingUpdateVersion > BuildConfig.VERSION_CODE && File(prefs.pendingUpdatePath).exists()

    /** Abre a tela de instalação do Android. Precisa ser chamado de uma tela (Activity). */
    fun install(context: Context, prefs: Prefs) {
        val pm = context.packageManager
        if (!pm.canRequestPackageInstalls()) {
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(i)
            } catch (e: Exception) {
                Status.updateInfo = "A multimídia não deixou abrir a permissão de instalar: ${e.message}"
            }
            return
        }
        val file = File(prefs.pendingUpdatePath)
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Status.updateInfo = "A multimídia bloqueou a instalação: ${e.message}. Use o pendrive."
        }
    }
}
