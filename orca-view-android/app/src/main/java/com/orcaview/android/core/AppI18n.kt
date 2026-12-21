package com.orcaview.android.core

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import java.util.Locale

enum class AppLanguage(val labelZh: String, val labelEn: String) {
    AUTO("跟随系统", "System"),
    ZH("简体中文", "简体中文"),
    EN("English", "English"),
}

val LocalIsEnglish = compositionLocalOf { false }

@Composable
fun tr(zh: String, en: String): String = if (LocalIsEnglish.current) en else zh

fun trText(isEn: Boolean, zh: String, en: String): String = if (isEn) en else zh

object LanguageStore {
    private const val KEY_LANG = "app_language_v1"

    fun load(prefs: SharedPreferences): AppLanguage {
        val raw = prefs.getString(KEY_LANG, AppLanguage.AUTO.name) ?: AppLanguage.AUTO.name
        return runCatching { AppLanguage.valueOf(raw) }.getOrDefault(AppLanguage.AUTO)
    }

    fun save(prefs: SharedPreferences, lang: AppLanguage) {
        prefs.edit().putString(KEY_LANG, lang.name).apply()
    }

    fun resolveIsEnglish(lang: AppLanguage): Boolean = when (lang) {
        AppLanguage.ZH -> false
        AppLanguage.EN -> true
        AppLanguage.AUTO -> !Locale.getDefault().language.startsWith("zh", ignoreCase = true)
    }
}
