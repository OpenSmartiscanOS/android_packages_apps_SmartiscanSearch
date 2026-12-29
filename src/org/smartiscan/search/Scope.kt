package org.smartiscan.search

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

internal enum class Source(val title: String, val permission: String? = null) {
    APPS("应用程序"), PEOPLE("联系人", Manifest.permission.READ_CONTACTS),
    SETTINGS("设置项", "org.smartiscan.permission.READ_SETTINGS_SEARCH"),
    EVENTS("日历", Manifest.permission.READ_CALENDAR),
    NOTES("便签", "org.smartiscan.permission.READ_NOTES"),
    SMS("短信", Manifest.permission.READ_SMS),
    MAIL("邮件", "org.smartiscan.permission.READ_EMAIL_SEARCH");

    fun accessible(context: Context) = permission == null ||
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}

internal val quickSettings = setOf("search.settings.apps", "search.settings.history",
    "search.settings.slide", "search.settings.pop", "search.voice.voice")

internal data class Preferences(val order: List<Source>, val enabled: Int, val fuzzy: Boolean,
    val mask: Int, val suggestions: Boolean, val history: Boolean) {
    fun allows(s: Source) = enabled and (1 shl s.ordinal) != 0
    fun sources(granted: (Source) -> Boolean) = order.filter { allows(it) && granted(it) }
    companion object {
        fun order(value: String?): List<Source> {
            val all = Source.values().toList()
            val saved = value?.take(96)?.split(',')?.mapNotNull { key -> all.find { it.name == key } }.orEmpty()
            return (saved + all).distinct()
        }
        fun read(c: Context): Preferences {
            val prefs = c.getSharedPreferences("scope", 0)
            fun on(key: String, default: Int = 1) = Settings.Secure.getInt(c.contentResolver, "smartiscan_search_$key", default) == 1
            return Preferences(order(prefs.getString("order", null)), prefs.getInt("enabled", 127), on("fuzzy_enabled", 0),
                prefs.getInt("rules", 775) and 4095, on("app_suggestions"), on("history"))
        }
    }
}

// All operations run off the UI thread. Re-read the store under one lock so a closing
// session cannot restore keys removed by a subsequent session or by the scope editor.
internal object Recent {
    fun keep(keys: List<String>, allowed: Collection<Source>): List<String> = keys.filter { key ->
        val name = key.substringBefore(':')
        allowed.any { it.name == name } && key.substringAfter(':', "").isNotBlank()
    }.distinct().take(12)

    @Synchronized fun update(context: Context, change: (List<String>) -> List<String> = { it }): List<String> {
        val prefs = context.getSharedPreferences("recent", 0)
        val raw = prefs.getString("keys", "").orEmpty()
        val allowed = Preferences.read(context).sources { it.accessible(context) }
        val keys = keep(change(raw.take(4096).lines()), allowed)
        val value = keys.joinToString("\n")
        if (value != raw) prefs.edit().putString("keys", value).apply()
        return keys
    }
}
