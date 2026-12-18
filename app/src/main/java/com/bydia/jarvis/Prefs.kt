package com.bydia.jarvis

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Configurações e contador de uso, guardados só dentro do aparelho. */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString("api_key", "") ?: ""
        set(value) = sp.edit().putString("api_key", value.trim()).apply()

    var cachedConfig: String
        get() = sp.getString("cached_config", "") ?: ""
        set(value) = sp.edit().putString("cached_config", value).apply()

    var pendingUpdatePath: String
        get() = sp.getString("pending_update", "") ?: ""
        set(value) = sp.edit().putString("pending_update", value).apply()

    var pendingUpdateVersion: Int
        get() = sp.getInt("pending_update_version", 0)
        set(value) = sp.edit().putInt("pending_update_version", value).apply()

    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0L)
        set(value) = sp.edit().putLong("last_update_check", value).apply()

    private fun currentMonth(): String =
        SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

    private fun rollMonthIfNeeded() {
        val month = currentMonth()
        if (sp.getString("usage_month", "") != month) {
            sp.edit()
                .putString("usage_month", month)
                .putLong("usage_seconds", 0L)
                .putInt("usage_sessions", 0)
                .apply()
        }
    }

    /** Soma o tempo de uma conversa com o Gemini ao contador do mês. */
    fun addUsage(seconds: Long) {
        rollMonthIfNeeded()
        sp.edit()
            .putLong("usage_seconds", sp.getLong("usage_seconds", 0L) + seconds)
            .putInt("usage_sessions", sp.getInt("usage_sessions", 0) + 1)
            .apply()
    }

    fun usageSeconds(): Long {
        rollMonthIfNeeded()
        return sp.getLong("usage_seconds", 0L)
    }

    fun usageSessions(): Int {
        rollMonthIfNeeded()
        return sp.getInt("usage_sessions", 0)
    }

    fun usageMinutesText(): String {
        val total = usageSeconds()
        val min = total / 60
        val sec = total % 60
        return "${min} min ${sec} s em ${usageSessions()} conversas neste mês"
    }
}
