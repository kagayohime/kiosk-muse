package jp.nuits.echomuse

import java.util.Locale

/**
 * UI language switch: Traditional Chinese (Taiwan usage,
 * default) / Japanese / English. The runtime owns persistence
 * and mirrors the choice here so every view builder and
 * banner writer can pick its string with [t] without
 * threading the flag through call sites.
 */
object L10n {
    enum class Lang { ZH, JA, EN }

    @Volatile
    var lang: Lang = Lang.ZH

    /** True only in English mode; kept for format branches
     *  that only distinguish English from CJK. */
    val english: Boolean
        get() = lang == Lang.EN

    fun t(zh: String, ja: String, en: String): String = when (lang) {
        Lang.ZH -> zh
        Lang.JA -> ja
        Lang.EN -> en
    }

    /** Locale for TTS and date formatting in the UI language. */
    fun locale(): Locale = when (lang) {
        Lang.ZH -> Locale.TAIWAN
        Lang.JA -> Locale.JAPANESE
        Lang.EN -> Locale.ENGLISH
    }

    /** Short code persisted in prefs ("zh" / "ja" / "en"). */
    fun code(l: Lang = lang): String = when (l) {
        Lang.ZH -> "zh"
        Lang.JA -> "ja"
        Lang.EN -> "en"
    }

    fun fromCode(code: String?): Lang = when (code) {
        "ja" -> Lang.JA
        "en" -> Lang.EN
        else -> Lang.ZH
    }
}
