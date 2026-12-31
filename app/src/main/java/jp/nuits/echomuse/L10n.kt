package jp.nuits.echomuse

/**
 * layout36: UI language switch (Traditional Chinese, Taiwan
 * usage, by default / English). The runtime owns persistence
 * and mirrors the choice here so every view builder and
 * banner writer can pick its string with [t] without
 * threading the flag through call sites. Default behaviour:
 * [t] returns the Traditional Chinese string (the first
 * argument; the parameter name is kept for call-site
 * compatibility) verbatim while [english] is false.
 */
object L10n {
    @Volatile
    var english: Boolean = false

    fun t(ja: String, en: String): String = if (english) en else ja
}
