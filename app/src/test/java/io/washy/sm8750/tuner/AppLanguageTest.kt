package io.washy.sm8750.tuner

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class AppLanguageTest {
    @Test
    fun parsesSupportedLanguageTags() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("   "))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en-US"))
        assertEquals(AppLanguage.ZH_HANS, AppLanguage.fromTag("zh-Hans"))
        assertEquals(AppLanguage.ZH_HANS, AppLanguage.fromTag("zh-CN"))
        assertEquals(AppLanguage.ZH_HANS, AppLanguage.fromTag("zh-SG"))
        assertEquals(AppLanguage.ZH_HANS, AppLanguage.fromTag("zh"))
        assertEquals(AppLanguage.ZH_HANT, AppLanguage.fromTag("zh-Hant"))
        assertEquals(AppLanguage.ZH_HANT, AppLanguage.fromTag("zh-TW"))
        assertEquals(AppLanguage.ZH_HANT, AppLanguage.fromTag("zh-HK"))
        assertEquals(AppLanguage.ZH_HANT, AppLanguage.fromTag("zh-MO"))
        assertEquals(AppLanguage.JAPANESE, AppLanguage.fromTag("ja"))
        assertEquals(AppLanguage.JAPANESE, AppLanguage.fromTag("ja-JP"))
        assertEquals(AppLanguage.KOREAN, AppLanguage.fromTag("ko"))
        assertEquals(AppLanguage.KOREAN, AppLanguage.fromTag("ko-KR"))
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.fromTag("ru"))
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.fromTag("ru-RU"))
        assertEquals(AppLanguage.SPANISH, AppLanguage.fromTag("es"))
        assertEquals(AppLanguage.SPANISH, AppLanguage.fromTag("es-MX"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("fr-FR"))
    }

    @Test
    fun distinguishesChineseScriptsFromLocale() {
        assertEquals(AppLanguage.ZH_HANS, AppLanguage.fromLocale(Locale.SIMPLIFIED_CHINESE))
        assertEquals(AppLanguage.ZH_HANT, AppLanguage.fromLocale(Locale.TRADITIONAL_CHINESE))
        assertEquals(AppLanguage.ZH_HANT, AppLanguage.fromLocale(Locale.forLanguageTag("zh-Hant-SG")))
        assertEquals(AppLanguage.ZH_HANS, AppLanguage.fromLocale(Locale.forLanguageTag("zh-Hans-CN")))
        assertEquals(AppLanguage.ZH_HANS, AppLanguage.fromLocale(Locale.forLanguageTag("zh-Hans-TW")))
        assertEquals(AppLanguage.ZH_HANS, AppLanguage.fromLocale(Locale.forLanguageTag("zh-Hans-HK")))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLocale(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLocale(Locale.ROOT))
    }
}
