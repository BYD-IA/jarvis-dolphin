package com.bydia.jarvis

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** Baixa arquivos mostrando a porcentagem na tela (barrinha de download). */
object Downloader {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** Devolve true se baixou tudo. Chamar fora da thread principal. */
    fun download(url: String, out: File, label: String): Boolean {
        Status.downloadLabel = label
        Status.downloadProgress = 0
        Status.downloadDone = 0L
        Status.downloadTotal = 0L
        val tmp = File(out.absolutePath + ".part")
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Status.downloadLabel = "$label: falhou (${resp.code})"
                    Status.downloadProgress = -1
                    return false
                }
                val body = resp.body ?: return false
                val total = body.contentLength()
                Status.downloadTotal = total
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            Status.downloadDone = done
                            if (total > 0) Status.downloadProgress = ((done * 100) / total).toInt()
                        }
                    }
                }
            }
            out.delete()
            if (!tmp.renameTo(out)) return false
            Status.downloadProgress = -1
            Status.downloadLabel = ""
            return true
        } catch (e: Exception) {
            tmp.delete()
            Status.downloadProgress = -1
            Status.downloadLabel = "$label: falhou (${e.message})"
            return false
        }
    }
}
