package io.washy.sm8750.tuner

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.core.content.edit
import java.util.Locale

internal enum class AppLanguage(val tag: String?, val nativeName: String?) {
    SYSTEM(null, null),
    ENGLISH("en", "English"),
    ZH_HANS("zh-Hans", "简体中文"),
    ZH_HANT("zh-Hant", "繁體中文"),
    JAPANESE("ja", "日本語"),
    KOREAN("ko", "한국어"),
    RUSSIAN("ru", "Русский"),
    SPANISH("es", "Español");

    companion object {
        fun fromTag(tag: String?): AppLanguage {
            val cleaned = tag?.trim()?.takeIf { it.isNotEmpty() } ?: return SYSTEM
            return fromLocale(Locale.forLanguageTag(cleaned))
        }

        fun fromLocale(locale: Locale?): AppLanguage {
            if (locale == null || locale.language.isBlank()) return SYSTEM
            return when (locale.language.lowercase(Locale.ROOT)) {
                "en" -> ENGLISH
                "zh" -> {
                    val script = locale.script
                    val country = locale.country.uppercase(Locale.ROOT)
                    when {
                        script.equals("Hant", ignoreCase = true) -> ZH_HANT
                        script.equals("Hans", ignoreCase = true) -> ZH_HANS
                        country in setOf("TW", "HK", "MO") -> ZH_HANT
                        else -> ZH_HANS
                    }
                }
                "ja" -> JAPANESE
                "ko" -> KOREAN
                "ru" -> RUSSIAN
                "es" -> SPANISH
                else -> SYSTEM
            }
        }
    }
}

private const val APPEARANCE_PREFS = "appearance"
private const val KEY_APP_LANGUAGE = "app_language"

internal object AppLocales {
    fun current(context: Context): AppLanguage {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (locales == null || locales.isEmpty) return AppLanguage.SYSTEM
            return AppLanguage.fromLocale(locales[0])
        }
        val tag = context.getSharedPreferences(APPEARANCE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_APP_LANGUAGE, null)
        return AppLanguage.fromTag(tag)
    }

    fun apply(activity: Activity, language: AppLanguage) {
        if (current(activity) == language) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
            activity.getSystemService(LocaleManager::class.java)?.applicationLocales = locales
            return
        }
        activity.getSharedPreferences(APPEARANCE_PREFS, Context.MODE_PRIVATE).edit {
            if (language.tag == null) remove(KEY_APP_LANGUAGE) else putString(KEY_APP_LANGUAGE, language.tag)
        }
        val target = language.tag?.let(Locale::forLanguageTag)
            ?: Resources.getSystem().configuration.locales.takeUnless { it.isEmpty }?.get(0)
        if (target != null) Locale.setDefault(target)
        activity.recreate()
    }

    fun wrapForActivity(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        return wrapLegacy(base)
    }

    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val appLocales = base.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (appLocales == null || appLocales.isEmpty) return base
            val current = base.resources.configuration.locales
            if (!current.isEmpty && current[0] == appLocales[0]) return base
            val config = Configuration(base.resources.configuration)
            config.setLocales(appLocales)
            return base.createConfigurationContext(config)
        }
        return wrapLegacy(base)
    }

    private fun wrapLegacy(base: Context): Context {
        val tag = base.getSharedPreferences(APPEARANCE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_APP_LANGUAGE, null)
            ?.takeIf { it.isNotBlank() }
            ?: return base
        val locales = LocaleList.forLanguageTags(tag)
        val config = Configuration(base.resources.configuration)
        config.setLocales(locales)
        return base.createConfigurationContext(config)
    }
}

internal fun Context.localizedString(@StringRes id: Int, vararg args: Any): String {
    val context = AppLocales.wrap(this)
    return if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
}
