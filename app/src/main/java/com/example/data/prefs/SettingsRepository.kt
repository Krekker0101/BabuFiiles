package com.example.data.prefs

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.AppLanguage
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Locale

private val Context.dataStore by preferencesDataStore(name = "docbox_settings")

class SettingsRepository(private val context: Context) {
    private val themeKey = stringPreferencesKey("theme_mode")
    private val languageKey = stringPreferencesKey("app_language")

    val themeMode: Flow<ThemeMode> = context.dataStore.data.map { prefs ->
        val raw = prefs[themeKey] ?: ThemeMode.SYSTEM.name
        runCatching { ThemeMode.valueOf(raw) }.getOrDefault(ThemeMode.SYSTEM)
    }

    val appLanguage: Flow<AppLanguage> = context.dataStore.data.map { prefs ->
        val defaultLang = when (Locale.getDefault().language) {
            "ru" -> AppLanguage.RU
            "tg" -> AppLanguage.TG
            else -> AppLanguage.EN
        }
        val raw = prefs[languageKey] ?: defaultLang.name
        runCatching { AppLanguage.valueOf(raw) }.getOrDefault(defaultLang)
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[themeKey] = mode.name }
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANG_SYNC, language.name)
            .apply()
        context.dataStore.edit { it[languageKey] = language.name }
    }

    companion object {
        private const val SYNC_PREFS = "docbox_lang_sync"
        private const val KEY_LANG_SYNC = "app_language"

        fun getSavedLanguageSync(context: Context): AppLanguage {
            val prefs = context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_LANG_SYNC, null)
            if (saved != null) {
                return runCatching { AppLanguage.valueOf(saved) }.getOrDefault(AppLanguage.RU)
            }
            return when (Locale.getDefault().language) {
                "ru" -> AppLanguage.RU
                "tg" -> AppLanguage.TG
                else -> AppLanguage.EN
            }
        }
    }
}

object LocaleHelper {
    fun localizedContext(base: Context, language: AppLanguage): Context {
        val locale = Locale.forLanguageTag(language.code)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocales(LocaleList(locale))
        } else {
            @Suppress("DEPRECATION")
            config.locale = locale
        }
        return base.createConfigurationContext(config)
    }
}
