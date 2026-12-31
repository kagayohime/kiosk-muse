package jp.nuits.echomuse.board

import jp.nuits.echomuse.L10n
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate

/**
 * "What day is today" (今日はなんの日) data for the standby
 * screen: the commemorative days and annual events listed in the
 * Japanese Wikipedia date article for today (e.g. "12月25日").
 *
 * Only the article's 記念日・年中行事 (anniversaries / annual
 * events) section is used — not できごと (historical events),
 * 誕生日 (birthdays) or 忌日 (death anniversaries). One bullet of
 * that section becomes one display line, with the wikitext
 * markup stripped. The data comes from the MediaWiki API
 * (action=parse, prop=wikitext); no API key is needed.
 *
 * Failure policy matches the weather board's: when the fetch
 * fails, nothing is shown, and yesterday's items are never
 * carried over into a new day. The snapshot records the ISO
 * date its items belong to, and the UI hides items whose date
 * is not today even before the next fetch runs.
 *
 * All parse functions are pure and unit-tested; fetching is
 * separate (see the service's refreshAnniversaries).
 */

data class AnniversarySnapshot(
    val items: List<String> = emptyList(),
    /** ISO date (yyyy-MM-dd) the items belong to; "" = none. */
    val dateIso: String = "",
)

object AnniversaryUrls {
    /** MediaWiki API URL for a date's article.
     *  Japanese / English read wikitext; Traditional Chinese
     *  reads the rendered HTML with variant=zh-hant, because
     *  the zh Wikipedia wikitext source mixes simplified and
     *  traditional characters and only the rendered variant
     *  is fully traditional. */
    fun apiUrl(date: LocalDate, lang: L10n.Lang = L10n.Lang.ZH): String =
        when (lang) {
            L10n.Lang.ZH ->
                "https://zh.wikipedia.org/w/api.php?action=parse&page=" +
                    URLEncoder.encode(anniversaryPageTitle(date, lang), "UTF-8") +
                    "&prop=text&format=json&formatversion=2&variant=zh-hant"
            L10n.Lang.JA ->
                "https://ja.wikipedia.org/w/api.php?action=parse&page=" +
                    URLEncoder.encode(anniversaryPageTitle(date, lang), "UTF-8") +
                    "&prop=wikitext&format=json&formatversion=2"
            L10n.Lang.EN ->
                "https://en.wikipedia.org/w/api.php?action=parse&page=" +
                    URLEncoder.encode(anniversaryPageTitle(date, lang), "UTF-8") +
                    "&prop=wikitext&format=json&formatversion=2"
        }
}

private val EN_MONTHS = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)

/** Wikipedia date-article title for [date], e.g. "12月25日"
 *  (or "December 25" in English). */
fun anniversaryPageTitle(date: LocalDate, lang: L10n.Lang = L10n.Lang.ZH): String =
    if (lang == L10n.Lang.EN) {
        "${EN_MONTHS[date.monthValue - 1]} ${date.dayOfMonth}"
    } else {
        "${date.monthValue}月${date.dayOfMonth}日"
    }

private const val ANNIVERSARY_SECTION = "記念日・年中行事"

/** The English date articles' equivalent section. */
private const val ANNIVERSARY_SECTION_EN = "Holidays and observances"

/** Upper bound on items kept from one article (sanity cap; the
 *  display pages through them a few lines at a time). */
private const val MAX_ANNIVERSARY_ITEMS = 40

/**
 * Parses a MediaWiki API (action=parse, formatversion=2)
 * response body into the day's anniversary lines. Throws on a
 * malformed body, like the other board parsers; the caller
 * treats that as a fetch failure.
 */
fun parseAnniversaryApiBody(body: String, lang: L10n.Lang = L10n.Lang.ZH): List<String> {
    val parse = JSONObject(body).getJSONObject("parse")
    return if (lang == L10n.Lang.ZH) {
        extractTaiwanHistoryItems(parse.getString("text"))
    } else {
        extractAnniversaryItems(parse.getString("wikitext"), lang == L10n.Lang.EN)
    }
}

/** Keywords that mark a zh Wikipedia 大事記 entry as
 *  Taiwan-related for the "台灣歷史上的今天" card. */
private val TAIWAN_KEYWORDS = listOf(
    "台灣", "臺灣", "中華民國", "台北", "臺北", "高雄",
    "台南", "臺南", "台中", "臺中", "基隆", "新竹",
    "嘉義", "桃園", "新北", "宜蘭", "花蓮", "台東",
    "臺東", "屏東", "澎湖", "金門", "馬祖",
)

private const val MAX_TAIWAN_ITEMS = 12

private val HTML_H2_SPLIT = Regex("<h2[^>]*>", RegexOption.IGNORE_CASE)
private val HTML_LI = Regex("<li[^>]*>(.*?)</li>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val HTML_ANY_TAG = Regex("<[^>]+>")
private val HTML_REF_MARK = Regex("\\[\\d+\\]")

/**
 * Taiwan history entries from the rendered (variant=zh-hant)
 * zh Wikipedia date article: the 大事記 section's list items,
 * filtered to Taiwan-related entries. When none match, the
 * most recent general entries are used instead. Tolerant of
 * markup changes: any structural surprise yields an empty
 * list and the card simply stays hidden.
 */
fun extractTaiwanHistoryItems(html: String): List<String> {
    val section = HTML_H2_SPLIT.split(html).firstOrNull { part ->
        // The part before the first <h2> holds the table of
        // contents, which also mentions 大事記; only a part
        // whose own heading is 大事記 counts.
        if (!part.contains("</h2>")) {
            false
        } else {
            val title = part.substringBefore("</h2>")
                .replace(HTML_ANY_TAG, "").trim()
            title == "大事記" || title == "大事记"
        }
    } ?: return emptyList()
    val items = HTML_LI.findAll(section).mapNotNull { m ->
        val text = m.groupValues[1]
            .replace(HTML_ANY_TAG, "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(HTML_REF_MARK, "")
            .replace(Regex("\\s+"), " ")
            .trim()
        text.takeIf { it.isNotEmpty() }
    }.toList()
    if (items.isEmpty()) return emptyList()
    val taiwan = items.filter { item ->
        TAIWAN_KEYWORDS.any { item.contains(it) }
    }
    return if (taiwan.isNotEmpty()) {
        taiwan.take(MAX_TAIWAN_ITEMS)
    } else {
        items.takeLast(MAX_TAIWAN_ITEMS)
    }
}

/**
 * The display lines of the 記念日・年中行事 section of a date
 * article's wikitext: top-level bullets only (sub-bullets are
 * detail lines and are skipped), each cleaned of markup.
 * Returns an empty list when the section is absent.
 */
fun extractAnniversaryItems(wikitext: String, english: Boolean = false): List<String> {
    val lines = wikitext.lines()
    val start = lines.indexOfFirst { line ->
        val t = line.trim()
        t.startsWith("==") && !t.startsWith("===") &&
            t.trim('=', ' ').trim() == if (english) ANNIVERSARY_SECTION_EN else ANNIVERSARY_SECTION
    }
    if (start < 0) return emptyList()
    val out = ArrayList<String>()
    for (i in start + 1 until lines.size) {
        val t = lines[i].trim()
        if (t.startsWith("==") && !t.startsWith("===")) break
        if (!t.startsWith("*") || t.startsWith("**")) continue
        val raw = t.substring(1).trim()
        // Image bullets are captions, not anniversaries.
        if (raw.startsWith("[[ファイル:") || raw.startsWith("[[File:") ||
            raw.startsWith("[[画像:")
        ) {
            continue
        }
        val cleaned = cleanAnniversaryLine(raw)
        if (cleaned.isEmpty()) continue
        out += cleaned
        if (out.size >= MAX_ANNIVERSARY_ITEMS) break
    }
    if (out.isEmpty() && english) {
        for (i in start + 1 until lines.size) {
            val t = lines[i].trim()
            if (t.startsWith("==") && !t.startsWith("===")) break
            if (!t.startsWith("**") || t.startsWith("***")) continue
            val cleaned = cleanAnniversaryLine(t.substring(2).trim())
            if (cleaned.isEmpty()) continue
            out += cleaned
            if (out.size >= MAX_ANNIVERSARY_ITEMS) break
        }
    }
    return out
}

private val REF_PAIR = Regex("<ref[^>]*>.*?</ref>", RegexOption.IGNORE_CASE)
private val REF_SELF_CLOSING = Regex("<ref[^>]*/>", RegexOption.IGNORE_CASE)
private val LINK_WITH_LABEL = Regex("""\[\[([^\]|]+)\|([^\]]+)\]\]""")
private val LINK_PLAIN = Regex("""\[\[([^\]]+)\]\]""")
private val HTML_TAG = Regex("<[^>]+>")

/**
 * Strips wikitext markup from one anniversary bullet: refs,
 * templates (nesting-aware), links (keeping the label side),
 * bold/italic markers and HTML tags.
 */
fun cleanAnniversaryLine(raw: String): String {
    var s = REF_PAIR.replace(raw, "")
    s = REF_SELF_CLOSING.replace(s, "")
    s = stripTemplates(s)
    s = LINK_WITH_LABEL.replace(s) { it.groupValues[2] }
    s = LINK_PLAIN.replace(s) { it.groupValues[1] }
    s = s.replace("'''", "").replace("''", "")
    s = HTML_TAG.replace(s, "")
    // A parenthesis that held only a template (e.g. a flag icon such as
    // {{JPN}}) is empty once the template is stripped; drop the pair too.
    var prev: String
    do {
        prev = s
        s = s.replace(Regex("（\\s*）"), "").replace(Regex("\\(\\s*\\)"), "")
    } while (s != prev)
    return s.trim()
}

/** Removes {{...}} templates, tracking nesting depth so a
 *  template inside a template goes away as a whole. */
private fun stripTemplates(s: String): String {
    val out = StringBuilder()
    var depth = 0
    var i = 0
    while (i < s.length) {
        if (s.startsWith("{{", i)) {
            depth++
            i += 2
        } else if (s.startsWith("}}", i) && depth > 0) {
            depth--
            i += 2
        } else {
            if (depth == 0) out.append(s[i])
            i++
        }
    }
    return out.toString()
}

/**
 * Paging for the standby anniversary block: items are shown a
 * page of a few lines at a time (lines never wrap; a line too
 * long for the block marquee-scrolls instead), and the page
 * advances on a fixed interval while more pages remain unseen.
 */
object AnniversaryPolicy {

    /** Lines shown at once, in both standby layouts. */
    const val LINES_PER_PAGE = 3

    /** How long one page stays before the next one rotates in. */
    const val PAGE_INTERVAL_MS = 10_000L

    fun pageCount(itemCount: Int, linesPerPage: Int = LINES_PER_PAGE): Int =
        if (itemCount <= 0) 0 else (itemCount + linesPerPage - 1) / linesPerPage

    /** The items on [page] (clamped into range). */
    fun pageItems(
        items: List<String>,
        page: Int,
        linesPerPage: Int = LINES_PER_PAGE,
    ): List<String> {
        val pages = pageCount(items.size, linesPerPage)
        if (pages == 0) return emptyList()
        val p = page.coerceIn(0, pages - 1)
        val from = p * linesPerPage
        return items.subList(from, minOf(items.size, from + linesPerPage))
    }

    /** Page index for an elapsed time: advances every
     *  [intervalMs] and wraps around. */
    fun pageIndex(elapsedMs: Long, pageCount: Int, intervalMs: Long = PAGE_INTERVAL_MS): Int {
        if (pageCount <= 0) return 0
        val step = (elapsedMs / intervalMs).coerceAtLeast(0L)
        return (step % pageCount).toInt()
    }
}
