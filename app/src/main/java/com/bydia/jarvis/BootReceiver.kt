package com.bydia.jarvis

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Liga o Jarvis sozinho quando a multimídia liga ou quando o app é atualizado. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            JarvisService.start(context)
        } catch (e: Exception) {
            Log.e("JarvisBoot", "Não consegui iniciar o Jarvis", e)
        }
    }
}
