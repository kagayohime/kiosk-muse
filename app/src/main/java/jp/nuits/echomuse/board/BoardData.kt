package jp.nuits.echomuse.board

import jp.nuits.echomuse.L10n

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Standby "board" data: weekly weather forecast, a "next 2 hours"
 * precipitation sentence and weather advisories/warnings for the
 * standby screen. (v8 removed the railway operation info; the bottom
 * band is now warnings-only.)
 *
 * The target region is NOT fixed: the user picks a prefecture
 * (JMA forecast office), a forecast area and a municipality in the
 * settings screen. Until a region is picked, the board stays empty
 * and nothing weather-related is shown. Candidate lists are built
 * from the JMA JSON feeds themselves (the bosai area master, the
 * forecast feed's areas and the r8 warning feed's municipality
 * items); no region table is hardcoded.
 *
 * Data sources (parsing ported from the F-04H / Fire HD 8 board apps,
 * MonitorKeeper BoardData.java and firehd-board BoardData.java):
 *  - Forecast (short-term + weekly): JMA bosai forecast JSON for the
 *    selected office. Weather codes are for the selected area;
 *    temperatures are the feed's representative point values, which
 *    is how this feed represents the area.
 *  - Advisories/warnings: JMA bosai r8 warning feed for the selected
 *    office (the legacy warning/<pref>.json feed stopped updating in
 *    May 2026). The report list is replayed in time order for the
 *    selected municipality (falling back to the selected area) to
 *    reconstruct the active set. Only 発表/継続 warnings are shown.
 *  - "Next 2 hours" precipitation sentence: Open-Meteo minutely_15
 *    (no API key), at the coordinates of the selected municipality
 *    (resolved through the Open-Meteo geocoding API, disambiguated
 *    by the selected prefecture, and cached).
 *
 * All parse functions are pure and unit-tested; fetching is separate.
 */

data class BoardDay(
    val dateLabel: String,
    val weekdayLabel: String,
    val weatherCode: String,
    val tempMax: Int?,
    val tempMin: Int?,
    /** True when [tempMax]/[tempMin] are the day's AMeDAS actual
     *  extremes rather than forecast values (today's column after
     *  17:00 — see the AMeDAS section below). The UI renders such
     *  temperatures in light orange so actuals read differently
     *  from the forecast columns. */
    val tempsActual: Boolean = false,
)

enum class BoardAlertLevel { NONE, ADVISORY, WARNING }

data class ActiveWarnings(
    val codes: List<String> = emptyList(),
    val level: BoardAlertLevel = BoardAlertLevel.NONE,
    val special: Boolean = false,
    val text: String? = null,
)

data class BoardSnapshot(
    val weekly: List<BoardDay> = emptyList(),
    val precipText: String? = null,
    /** Current temperature (rounded) from the same Open-Meteo fetch
     *  as the precipitation sentence; shares its freshness clock. */
    val currentTempC: Int? = null,
    val warningText: String? = null,
    val warningLevel: BoardAlertLevel = BoardAlertLevel.NONE,
    val specialWarning: Boolean = false,
    val forecastFetchedAtMs: Long = 0L,
    val infoFetchedAtMs: Long = 0L,
    val precipFetchedAtMs: Long = 0L,
)

/** One selectable region entry (JMA code + display name). */
data class RegionOption(
    val code: String,
    val name: String,
)

/**
 * The user-selected board region. A null region in the UI state means
 * "not selected": the board shows nothing until the user picks one.
 * lat/lon are the geocoded coordinates of the municipality; 0.0/0.0
 * means "not resolved yet" (the precipitation fetch is skipped).
 */
data class BoardRegion(
    val prefCode: String,
    val prefName: String,
    val areaCode: String,
    val areaName: String,
    val cityCode: String,
    val cityName: String,
    val tempPointCode: String = "",
    val tempPointName: String = "",
    val lat: Double = 0.0,
    val lon: Double = 0.0,
) {
    val forecastUrl: String
        get() = "https://www.jma.go.jp/bosai/forecast/data/forecast/$prefCode.json"
    val warningUrl: String
        get() = "https://www.jma.go.jp/bosai/warning/data/r8/$prefCode.json"

    /** layout36: overseas city (Open-Meteo instead of JMA).
     *  prefCode carries "INTL:<code>", lat/lon are preset. */
    val isInternational: Boolean
        get() = prefCode.startsWith(INTL_PREFIX)

    /** Weekly panel heading: 週間予報（<prefecture><area>／気温は<point>）. */
    val heading: String
        get() {
            if (isInternational) {
                return L10n.t("一週天氣預報（$prefName）", "週間予報（$prefName）", "Weekly forecast ($prefName)")
            }
            val areaPart = if (areaCode == prefCode || areaName.isEmpty()) {
                prefName
            } else {
                prefName + areaName
            }
            return if (tempPointName.isEmpty()) {
                L10n.t(
                    "一週天氣預報（$areaPart）",
                    "週間予報（$areaPart）",
                    "Weekly forecast ($areaPart)",
                )
            } else {
                L10n.t(
                    "一週天氣預報（$areaPart／氣溫：$tempPointName）",
                    "週間予報（$areaPart／気温は$tempPointName）",
                    "Weekly forecast ($areaPart / temps: $tempPointName)",
                )
            }
        }

    companion object {
        const val INTL_PREFIX = "INTL:"
    }
}

object BoardUrls {
    const val JMA_AREA_MASTER = "https://www.jma.go.jp/bosai/common/const/area.json"
    const val JMA_AMEDAS_TABLE = "https://www.jma.go.jp/bosai/amedas/const/amedastable.json"
    const val BOARD_UA = "EchoMuseBoard/1.0"

    /** One 3-hour block of AMeDAS point observations for a
     *  station; [blockHour] is one of 0, 3, ..., 21 (local time). */
    fun amedasPointUrl(stationCode: String, date: LocalDate, blockHour: Int): String {
        val ymd = "%04d%02d%02d".format(date.year, date.monthValue, date.dayOfMonth)
        return "https://www.jma.go.jp/bosai/amedas/data/point/" +
            "$stationCode/${ymd}_${"%02d".format(blockHour)}.json"
    }

    fun openMeteoUrl(lat: Double, lon: Double, timezone: String = "Asia%2FTokyo"): String =
        "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&minutely_15=precipitation,weather_code&current=temperature_2m&timezone=$timezone&forecast_days=2"

    /** layout36: Open-Meteo daily forecast for an overseas
     *  city (the JMA feeds cover Japan only). timezone=auto so
     *  the daily rows follow the city's own date. */
    fun openMeteoDailyUrl(lat: Double, lon: Double): String =
        "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min" +
            "&timezone=auto&forecast_days=7"

    fun geocodeUrl(cityName: String): String =
        "https://geocoding-api.open-meteo.com/v1/search?name=" +
            URLEncoder.encode(cityName, "UTF-8") +
            "&count=10&language=" + L10n.code() + "&format=json"
}

/** Port of the board apps' httpGet: UTF-8 body or null on any failure. */
fun boardHttpGet(urlStr: String, timeoutMs: Int, ua: String): String? {
    var conn: HttpURLConnection? = null
    return try {
        conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("User-Agent", ua)
        val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
        val sb = StringBuilder()
        while (true) {
            val line = reader.readLine() ?: break
            sb.append(line).append("\n")
        }
        reader.close()
        sb.toString()
    } catch (_: Exception) {
        null
    } finally {
        conn?.disconnect()
    }
}

// ---------------------------------------------------------------------
// JMA area master (bosai common const): the office / area / city
// hierarchy the region candidates are built from.
// ---------------------------------------------------------------------

data class AreaMaster(
    /** Forecast offices (the 都道府県 stage), sorted by code. */
    val offices: List<RegionOption>,
    /** Office code -> forecast areas (class10) of that office. */
    val officeAreas: Map<String, List<RegionOption>>,
    /** Forecast area code -> municipalities (class20) under it. */
    val areaCities: Map<String, List<RegionOption>>,
    /** Municipality code -> display name. */
    val cityNames: Map<String, String>,
)

fun parseAreaMaster(body: String): AreaMaster {
    val root = JSONObject(body)
    val officesJson = root.getJSONObject("offices")
    val class10s = root.getJSONObject("class10s")
    val class15s = root.getJSONObject("class15s")
    val class20s = root.getJSONObject("class20s")

    fun childrenOf(obj: JSONObject): List<String> {
        val arr = obj.optJSONArray("children") ?: return emptyList()
        return (0 until arr.length()).map { arr.getString(it) }
    }

    val cityNames = HashMap<String, String>()
    val cityKeys = class20s.keys()
    while (cityKeys.hasNext()) {
        val code = cityKeys.next()
        cityNames[code] = class20s.getJSONObject(code).optString("name")
    }

    val offices = ArrayList<RegionOption>()
    val officeAreas = HashMap<String, List<RegionOption>>()
    val areaCities = HashMap<String, List<RegionOption>>()
    val officeKeys = officesJson.keys()
    while (officeKeys.hasNext()) {
        val officeCode = officeKeys.next()
        val office = officesJson.getJSONObject(officeCode)
        val officeName = office.optString("name")
        offices += RegionOption(officeCode, officeName)
        val areas = ArrayList<RegionOption>()
        for (areaCode in childrenOf(office)) {
            val areaObj = class10s.optJSONObject(areaCode)
            val areaName = areaObj?.optString("name") ?: officeName
            areas += RegionOption(areaCode, areaName)
            val cities = ArrayList<RegionOption>()
            if (areaObj != null) {
                for (class15Code in childrenOf(areaObj)) {
                    val class15 = class15s.optJSONObject(class15Code) ?: continue
                    for (cityCode in childrenOf(class15)) {
                        cities += RegionOption(cityCode, cityNames[cityCode] ?: cityCode)
                    }
                }
            }
            areaCities[areaCode] = cities
        }
        officeAreas[officeCode] = areas
    }
    offices.sortBy { it.code }
    return AreaMaster(offices, officeAreas, areaCities, cityNames)
}

// ---------------------------------------------------------------------
// JMA forecast (short-term + weekly) -> 7 board days starting today.
// ---------------------------------------------------------------------

private val WEEKDAY_JA = listOf("月", "火", "水", "木", "金", "土", "日")

fun parseWeeklyForecast(body: String, today: LocalDate, region: BoardRegion): List<BoardDay> {
    val root = JSONArray(body)
    // Weather-code buckets by match priority: the selected area wins,
    // then the whole-office area, then the first area of each entry.
    val codesByBucket = Array(4) { HashMap<LocalDate, String>() }
    val tempMax = HashMap<LocalDate, Int>()
    val tempMin = HashMap<LocalDate, Int>()
    // Process the weekly entry (index 1) first so the short-term entry
    // (index 0) overrides it for the days both cover.
    for (entryIdx in root.length() - 1 downTo 0) {
        val entry = root.getJSONObject(entryIdx)
        val series = entry.getJSONArray("timeSeries")
        for (s in 0 until series.length()) {
            val ts = series.getJSONObject(s)
            val defines = ts.getJSONArray("timeDefines")
            val dates = (0 until defines.length()).map {
                LocalDate.parse(defines.getString(it).substring(0, 10))
            }
            val areas = ts.getJSONArray("areas")
            var firstAreaTaken = false
            for (a in 0 until areas.length()) {
                val area = areas.getJSONObject(a)
                val meta = area.getJSONObject("area")
                val areaCode = meta.optString("code")
                if (area.has("weatherCodes")) {
                    val bucket = when (areaCode) {
                        region.areaCode -> 3
                        region.prefCode -> 2
                        else -> if (!firstAreaTaken) 1 else 0
                    }
                    if (bucket > 0) {
                        firstAreaTaken = true
                        val wc = area.getJSONArray("weatherCodes")
                        for (i in 0 until minOf(dates.size, wc.length())) {
                            codesByBucket[bucket][dates[i]] = wc.getString(i)
                        }
                    }
                }
                if (region.tempPointCode.isNotEmpty() && areaCode == region.tempPointCode) {
                    if (area.has("temps")) {
                        // Short-term point temps: the 00:00 define is the day's
                        // minimum, the 09:00 define its maximum (board convention).
                        val temps = area.getJSONArray("temps")
                        for (i in 0 until minOf(dates.size, temps.length())) {
                            val define = defines.getString(i)
                            if (define.length < 13) continue
                            val value = temps.getString(i).toIntOrNull() ?: continue
                            when (define.substring(11, 13)) {
                                "09" -> tempMax[dates[i]] = value
                                "00" -> tempMin[dates[i]] = value
                            }
                        }
                    }
                    if (area.has("tempsMin")) {
                        val mins = area.getJSONArray("tempsMin")
                        val maxs = area.getJSONArray("tempsMax")
                        for (i in dates.indices) {
                            if (i < mins.length()) {
                                mins.getString(i).toIntOrNull()?.let { tempMin[dates[i]] = it }
                            }
                            if (i < maxs.length()) {
                                maxs.getString(i).toIntOrNull()?.let { tempMax[dates[i]] = it }
                            }
                        }
                    }
                }
            }
        }
    }
    val codes = HashMap<LocalDate, String>()
    for (bucket in 1..3) codes.putAll(codesByBucket[bucket])
    val out = ArrayList<BoardDay>()
    for (offset in 0..6) {
        val date = today.plusDays(offset.toLong())
        val code = codes[date] ?: continue
        out += BoardDay(
            dateLabel = "${date.dayOfMonth}日",
            weekdayLabel = WEEKDAY_JA[date.dayOfWeek.value - 1],
            weatherCode = code,
            tempMax = tempMax[date],
            tempMin = tempMin[date],
        )
    }
    return out
}

/**
 * The temperature point of a forecast feed: the first area carrying
 * "temps" (short-term entry preferred), else the first carrying
 * "tempsMin". Null when the feed has no point temperatures.
 */
fun parseTempPoint(body: String): RegionOption? {
    val root = JSONArray(body)
    var weeklyFallback: RegionOption? = null
    for (entryIdx in 0 until root.length()) {
        val series = root.getJSONObject(entryIdx).getJSONArray("timeSeries")
        for (s in 0 until series.length()) {
            val areas = series.getJSONObject(s).getJSONArray("areas")
            for (a in 0 until areas.length()) {
                val area = areas.getJSONObject(a)
                val meta = area.getJSONObject("area")
                val code = meta.optString("code")
                val name = meta.optString("name")
                if (area.has("temps")) return RegionOption(code, name)
                if (weeklyFallback == null && area.has("tempsMin")) {
                    weeklyFallback = RegionOption(code, name)
                }
            }
        }
    }
    return weeklyFallback
}

/**
 * Forecast-area candidates from the feed itself: areas carrying
 * weatherCodes whose code is in [validCodes] (the office's class10
 * children plus the office code), in feed order. When the office-wide
 * area appears next to finer areas it is dropped.
 */
fun parseForecastAreas(body: String, prefCode: String, validCodes: Set<String>): List<RegionOption> {
    val root = JSONArray(body)
    val seen = LinkedHashMap<String, RegionOption>()
    for (entryIdx in 0 until root.length()) {
        val series = root.getJSONObject(entryIdx).getJSONArray("timeSeries")
        for (s in 0 until series.length()) {
            val areas = series.getJSONObject(s).getJSONArray("areas")
            for (a in 0 until areas.length()) {
                val area = areas.getJSONObject(a)
                if (!area.has("weatherCodes")) continue
                val meta = area.getJSONObject("area")
                val code = meta.optString("code")
                if (code in validCodes && code !in seen) {
                    seen[code] = RegionOption(code, meta.optString("name"))
                }
            }
        }
    }
    val out = seen.values.toMutableList()
    if (out.size > 1) out.removeAll { it.code == prefCode }
    return out
}

/** Coarse icon kind for a JMA weather code (1xx sun, 2xx cloud, 3xx rain, 4xx snow). */
enum class WeatherKind { SUN, SUN_CLOUD, CLOUD, CLOUD_SUN, RAIN, SNOW, MIXED }

fun weatherKind(code: String): WeatherKind {
    val c = code.toIntOrNull() ?: return WeatherKind.CLOUD
    // Snow-mixed rain codes in the 3xx band (雨か雪 / 雪か雨 families).
    val mixedRain = setOf(303, 304, 309, 313, 314, 315, 316, 340, 350, 361, 371, 376, 377)
    if (c == 100) return WeatherKind.SUN
    return when (c / 100) {
        1 -> when (c) {
            101, 110, 111 -> WeatherKind.SUN_CLOUD
            104, 105, 106, 107, 115, 116 -> WeatherKind.MIXED
            else -> WeatherKind.RAIN
        }
        2 -> when (c) {
            201, 210, 211 -> WeatherKind.CLOUD_SUN
            204, 205, 206, 207, 215, 216 -> WeatherKind.MIXED
            202, 203, 212, 213, 214, 217, 218, 219, 220, 221, 222, 223, 224, 225, 226, 227, 228 -> WeatherKind.RAIN
            else -> WeatherKind.CLOUD
        }
        3 -> if (c in mixedRain) WeatherKind.MIXED else WeatherKind.RAIN
        4 -> WeatherKind.SNOW
        else -> WeatherKind.CLOUD
    }
}

// ---------------------------------------------------------------------
// JMA r8 warnings: replay the report list in time order (MonitorKeeper
// port) and keep only the currently active warnings for the selected
// municipality (falling back to the selected area).
// ---------------------------------------------------------------------

// code to (Traditional Chinese, Japanese, English)
private val WARNING_NAMES: List<Pair<String, Triple<String, String, String>>> = listOf(
    "02" to Triple("暴風雪警報", "暴風雪警報", "Blizzard warning"),
    "03" to Triple("大雨警報", "大雨警報", "Heavy rain warning"),
    "04" to Triple("洪水警報", "洪水警報", "Flood warning"),
    "05" to Triple("暴風警報", "暴風警報", "Storm warning"),
    "06" to Triple("大雪警報", "大雪警報", "Heavy snow warning"),
    "07" to Triple("波浪警報", "波浪警報", "High wave warning"),
    "08" to Triple("暴潮警報", "高潮警報", "Storm surge warning"),
    "10" to Triple("大雨特報", "大雨注意報", "Heavy rain advisory"),
    "12" to Triple("大雪特報", "大雪注意報", "Heavy snow advisory"),
    "13" to Triple("雷電特報", "雷注意報", "Thunderstorm advisory"),
    "14" to Triple("強風特報", "強風注意報", "Strong wind advisory"),
    "15" to Triple("波浪特報", "波浪注意報", "High wave advisory"),
    "16" to Triple("融雪特報", "融雪注意報", "Snowmelt advisory"),
    "17" to Triple("洪水特報", "洪水注意報", "Flood advisory"),
    "18" to Triple("暴潮特報", "高潮注意報", "Storm surge advisory"),
    "19" to Triple("乾燥特報", "乾燥注意報", "Dry air advisory"),
    "20" to Triple("濃霧特報", "濃霧注意報", "Dense fog advisory"),
    "21" to Triple("結霜特報", "霜注意報", "Frost advisory"),
    "22" to Triple("低溫特報", "低温注意報", "Low temperature advisory"),
    "23" to Triple("雪崩特報", "なだれ注意報", "Avalanche advisory"),
    "24" to Triple("結冰特報", "着氷注意報", "Icing advisory"),
    "25" to Triple("積雪特報", "着雪注意報", "Snow accretion advisory"),
    "32" to Triple("大雨特別警報", "大雨特別警報", "Heavy rain emergency warning"),
    "33" to Triple("暴風特別警報", "暴風特別警報", "Storm emergency warning"),
    "34" to Triple("暴潮特別警報", "高潮特別警報", "Storm surge emergency warning"),
    "35" to Triple("波浪特別警報", "波浪特別警報", "High wave emergency warning"),
    "36" to Triple("暴風雪特別警報", "暴風雪特別警報", "Blizzard emergency warning"),
    "37" to Triple("大雪特別警報", "大雪特別警報", "Heavy snow emergency warning"),
)

fun warningName(code: String): String {
    val names = WARNING_NAMES.firstOrNull { it.first == code }?.second
        ?: return L10n.t("氣象警報・特報", "気象警報・注意報", "Weather warning/advisory")
    return L10n.t(names.first, names.second, names.third)
}

private fun parseJmaTime(s: String?): Long {
    if (s.isNullOrEmpty()) return 0L
    return try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).parse(s)?.time ?: 0L
    } catch (_: Exception) {
        0L
    }
}

private fun findR8Area(items: JSONArray?, code: String): JSONObject? {
    if (items == null) return null
    for (i in 0 until items.length()) {
        val item = items.getJSONObject(i)
        if (code == item.optString("areaCode")) return item
    }
    return null
}

fun parseActiveWarnings(body: String, cityCode: String, areaCode: String, cityName: String): ActiveWarnings {
    val reportsJson = JSONArray(body)
    val reports = (0 until reportsJson.length()).map { reportsJson.getJSONObject(it) }
    // The feed carries several telegram products (dataTypeCode:
    // VPWW58/60/61 ...) side by side. Each product announces only its
    // own area's changes and lists "no warnings" for the rest, so a
    // "no warnings" entry must only clear warnings announced by the
    // SAME product. Replay each product on its own (in time order)
    // and take the union; mixing all products into one replay makes
    // the result depend on the array order of same-time telegrams.
    val byProduct = LinkedHashMap<String, MutableList<JSONObject>>()
    for (rep in reports) {
        byProduct.getOrPut(rep.optString("dataTypeCode", "")) { mutableListOf() }.add(rep)
    }
    val active = LinkedHashSet<String>()
    for ((_, productReports) in byProduct) {
        active.addAll(replayProductWarnings(productReports, cityCode, areaCode))
    }
    if (active.isEmpty()) return ActiveWarnings()
    val named = active.map { it to warningName(it) }
    // Level by code, not by name text (names follow UI language):
    // 32-37 emergency warnings, 02-08 warnings, the rest advisories.
    fun rank(code: String): Int = when (code.toIntOrNull() ?: 0) {
        in 32..37 -> 0
        in 2..8 -> 1
        else -> 2
    }
    val special = named.any { rank(it.first) == 0 }
    val level = when {
        named.any { rank(it.first) <= 1 } -> BoardAlertLevel.WARNING
        else -> BoardAlertLevel.ADVISORY
    }
    val ordered = named.sortedWith(compareBy({ rank(it.first) }, { it.first }))
    val joined = ordered.joinToString(L10n.t("、", "・", ", ")) { it.second }
    val text = L10n.t(
        cityName + "已發布：" + joined,
        cityName + "に" + joined + "が発表されています",
        joined + " in effect for " + cityName,
    )
    return ActiveWarnings(
        codes = ordered.map { it.first },
        level = level,
        special = special,
        text = text,
    )
}

/** Replays one telegram product's reports in time order and returns
 *  the warning codes it leaves in effect for the municipality (or,
 *  falling back, the area). A "no warnings" entry clears only this
 *  product's own set. */
private fun replayProductWarnings(
    reports: List<JSONObject>,
    cityCode: String,
    areaCode: String,
): Set<String> {
    val sorted = reports.sortedBy { parseJmaTime(it.optString("reportDatetime", "")) }
    val active = LinkedHashSet<String>()
    for (rep in sorted) {
        if (parseJmaTime(rep.optString("reportDatetime", "")) == 0L) continue
        val warn = rep.optJSONObject("warning") ?: continue
        val area = findR8Area(warn.optJSONArray("class20Items"), cityCode)
            ?: findR8Area(warn.optJSONArray("class10Items"), areaCode)
            ?: continue
        val kinds = area.optJSONArray("kinds") ?: continue
        for (k in 0 until kinds.length()) {
            val kind = kinds.getJSONObject(k)
            val code = kind.optString("code", "")
            val status = kind.optString("status", "")
            if (code.isEmpty()) {
                if (status.contains("なし")) active.clear()
                continue
            }
            if (status == "解除") {
                active.remove(code)
            } else {
                // 発表 / 継続 (anything else counts as still in effect)
                active.add(code)
            }
        }
    }
    return active
}

/** Municipality codes appearing in an r8 warning feed, in feed order. */
fun parseWarningCityCodes(body: String): List<String> {
    val reportsJson = JSONArray(body)
    val seen = LinkedHashSet<String>()
    for (i in 0 until reportsJson.length()) {
        val warn = reportsJson.getJSONObject(i).optJSONObject("warning") ?: continue
        val items = warn.optJSONArray("class20Items") ?: continue
        for (k in 0 until items.length()) {
            val code = items.getJSONObject(k).optString("areaCode")
            if (code.isNotEmpty()) seen += code
        }
    }
    return seen.toList()
}

// ---------------------------------------------------------------------
// Freshness: board elements whose source has not been refreshed
// successfully for over BOARD_STALE_MS are hidden instead of being
// shown stale. The normal cadence tops out at one hour, so three
// hours without a success means the data can no longer be trusted
// (e.g. a JMA outage or a feed format change). Elements that were
// never fetched successfully stay hidden, as before.
// ---------------------------------------------------------------------

/** Board data older than this is hidden rather than shown stale. */
const val BOARD_STALE_MS: Long = 3 * 60 * 60_000L

/** True when [fetchedAtMs] is a real success time and [nowMs] is at
 *  most [staleMs] past it. The boundary itself still counts as
 *  fresh; only *over* [staleMs] is stale. */
fun boardDataFresh(fetchedAtMs: Long, nowMs: Long, staleMs: Long = BOARD_STALE_MS): Boolean =
    fetchedAtMs > 0L && nowMs - fetchedAtMs <= staleMs

/** Result of [applyBoardStaleness]: the (possibly reduced) snapshot
 *  plus which elements were hidden by this call. */
data class BoardStalenessResult(
    val board: BoardSnapshot,
    val hidWeekly: Boolean,
    val hidPrecip: Boolean,
    val hidWarnings: Boolean,
)

/** Returns [board] with every stale element blanked out. Fetch
 *  timestamps are kept as they are (they record the last success). */
fun applyBoardStaleness(
    board: BoardSnapshot,
    nowMs: Long,
    staleMs: Long = BOARD_STALE_MS,
): BoardStalenessResult {
    val hidWeekly = board.weekly.isNotEmpty() &&
        !boardDataFresh(board.forecastFetchedAtMs, nowMs, staleMs)
    val hidPrecip = board.precipText != null &&
        !boardDataFresh(board.precipFetchedAtMs, nowMs, staleMs)
    val hidWarnings = board.warningText != null &&
        !boardDataFresh(board.infoFetchedAtMs, nowMs, staleMs)
    if (!hidWeekly && !hidPrecip && !hidWarnings) {
        return BoardStalenessResult(board, false, false, false)
    }
    var out = board
    if (hidWeekly) out = out.copy(weekly = emptyList())
    if (hidPrecip) out = out.copy(precipText = null, currentTempC = null)
    if (hidWarnings) {
        out = out.copy(
            warningText = null,
            warningLevel = BoardAlertLevel.NONE,
            specialWarning = false,
        )
    }
    return BoardStalenessResult(out, hidWeekly, hidPrecip, hidWarnings)
}

// ---------------------------------------------------------------------
// "Next 2 hours" precipitation sentence from Open-Meteo minutely_15.
// ---------------------------------------------------------------------

private val SNOW_WMO_CODES = setOf(71, 73, 75, 77, 85, 86)
private val MINUTELY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")

fun buildPrecipText(body: String, now: LocalDateTime): String? {
    val m = JSONObject(body).getJSONObject("minutely_15")
    val times = m.getJSONArray("time")
    val amounts = m.getJSONArray("precipitation")
    val codes = m.optJSONArray("weather_code")
    // Slot containing "now" (slots start every 15 minutes).
    var idx = -1
    for (i in 0 until times.length()) {
        val t = LocalDateTime.parse(times.getString(i), MINUTELY_FMT)
        if (!t.isAfter(now)) idx = i else break
    }
    if (idx < 0) return null
    val end = minOf(times.length(), idx + 8) // 8 x 15min = 2 hours
    if (end - idx < 4) return null
    fun wet(i: Int): Boolean = amounts.optDouble(i, 0.0) > 0.0
    fun snow(i: Int): Boolean = codes != null && codes.optInt(i, -1) in SNOW_WMO_CODES
    val wetSlots = (idx until end).filter { wet(it) }
    if (wetSlots.isEmpty()) return L10n.t("未來2小時不會下雨或下雪", "2時間は雨も雪も降りません", "No rain or snow in the next 2 hours")
    val word = if (snow(wetSlots.first())) L10n.t("雪", "雪", "snow") else L10n.t("雨", "雨", "rain")
    if (wetSlots.size == end - idx) {
        return L10n.t("未來2小時將持續下${word}", "この先2時間、${word}が降り続きます", "The $word will keep falling for the next 2 hours")
    }
    if (wet(idx)) {
        val firstDry = (idx + 1 until end).firstOrNull { !wet(it) } ?: return null
        val minutes = (firstDry - idx) * 15
        return if (minutes <= 15) {
            L10n.t("${word}即將停止", "まもなく${word}がやみます", "The $word will stop soon")
        } else {
            L10n.t("約${minutes}分鐘後${word}將停止", "あと約${minutes}分で${word}がやみます", "The $word will stop in about $minutes min")
        }
    }
    val firstWet = wetSlots.first()
    val minutes = (firstWet - idx) * 15
    return if (minutes <= 30) {
        L10n.t("即將開始下${word}", "まもなく${word}が降り始めます", "$word will start soon".replaceFirstChar { it.uppercase() })
    } else {
        L10n.t("約${minutes}分鐘後將開始下${word}", "約${minutes}分後に${word}が降り始めます", "$word will start in about $minutes min".replaceFirstChar { it.uppercase() })
    }
}

/** Coarse Japanese label for a JMA weather code, for text displays
 *  (the icon kind drives it, so the wording stays consistent with
 *  the weekly panel's icons). */
fun weatherText(code: String): String = when (weatherKind(code)) {
    WeatherKind.SUN -> L10n.t("晴天", "晴れ", "Sunny")
    WeatherKind.SUN_CLOUD -> L10n.t("晴時多雲", "晴れ時々くもり", "Sunny, sometimes cloudy")
    WeatherKind.CLOUD_SUN -> L10n.t("多雲時晴", "くもり時々晴れ", "Cloudy, sometimes sunny")
    WeatherKind.CLOUD -> L10n.t("多雲", "くもり", "Cloudy")
    WeatherKind.RAIN -> L10n.t("雨", "雨", "Rain")
    WeatherKind.SNOW -> L10n.t("雪", "雪", "Snow")
    WeatherKind.MIXED -> L10n.t("雨或雪", "雨か雪", "Rain or snow")
}

/** Current temperature from an Open-Meteo response body, rounded. */
fun parseCurrentTemp(body: String): Int? {
    val current = JSONObject(body).optJSONObject("current") ?: return null
    if (!current.has("temperature_2m")) return null
    val v = current.optDouble("temperature_2m", Double.NaN)
    return if (v.isNaN()) null else Math.round(v).toInt()
}

/** Prefecture-name comparison key: strips the administrative
 *  suffix (都/府/県/地方) so feed-side and geocoding-side spellings
 *  of the same prefecture compare equal. */
private fun normalizePrefName(name: String): String =
    name.trim().removeSuffix("地方").removeSuffix("県")
        .removeSuffix("府").removeSuffix("都")

/**
 * Best result of the Open-Meteo geocoding API for a municipality in
 * [prefName], or null. Same-named municipalities exist in other
 * prefectures, so when [prefName] is given the first candidate
 * whose admin1 (prefecture) field matches it wins; a candidate from
 * another prefecture is never used as a fallback. With an empty
 * [prefName] the first candidate is returned.
 */
fun parseGeocode(body: String, prefName: String = ""): Pair<Double, Double>? {
    val results = JSONObject(body).optJSONArray("results") ?: return null
    if (results.length() == 0) return null
    val want = normalizePrefName(prefName)
    for (i in 0 until results.length()) {
        val r = results.getJSONObject(i)
        val lat = r.optDouble("latitude", Double.NaN)
        val lon = r.optDouble("longitude", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) continue
        if (want.isEmpty()) return lat to lon
        if (normalizePrefName(r.optString("admin1", "")) == want) {
            return lat to lon
        }
    }
    return null
}

/** Board info polling cadence (tablet board rule): 15 min from the
 *  first train (04:30) to 10:00, hourly otherwise. */
fun infoIntervalMs(now: LocalDateTime): Long {
    val mins = now.hour * 60 + now.minute
    return if (mins in 270 until 600) 15 * 60_000L else 60 * 60_000L
}

// ---------------------------------------------------------------------
// AMeDAS actual temperatures for today's column.
//
// The 17:00 short-term forecast no longer carries today's
// temperatures, so the weekly panel's today column would go blank
// ("—") every evening. From 17:00 on, today's temperatures are
// therefore the day's AMeDAS extremes (highest / lowest observed
// so far) at the region's temperature point, rendered in light
// orange. Before 17:00 the forecast values stand as they are.
//
// Station resolution goes through the AMeDAS station table
// (amedastable.json): the entry whose kjName equals the region's
// temperature point name and which actually observes temperature
// (elems[0] == '1'). Observations come in 3-hour blocks
// ({code}/{yyyymmdd}_{HH}.json, HH = 00/03/.../21); each record's
// "temp" is [value, qualityFlag]. The day's extremes are computed
// from those temp values only — the per-record maxTemp/minTemp
// fields are NOT used (early-morning records carry the previous
// day's extremes there). Records whose quality flag is neither 0
// (normal) nor 1 (near-normal) are skipped.
// ---------------------------------------------------------------------

/** True from 17:00 local time on: today's column shows AMeDAS
 *  actuals instead of forecast temperatures. */
fun useAmedasActuals(now: LocalDateTime): Boolean = now.hour >= 17

/** Finds the AMeDAS station code for a temperature point name in
 *  the station table body, or null. Only stations observing
 *  temperature (elems[0] == '1') qualify. */
fun parseAmedasStationCode(tableBody: String, pointName: String): String? {
    if (pointName.isEmpty()) return null
    val root = JSONObject(tableBody)
    val keys = root.keys()
    while (keys.hasNext()) {
        val code = keys.next()
        val entry = root.optJSONObject(code) ?: continue
        if (entry.optString("kjName") != pointName) continue
        val elems = entry.optString("elems")
        if (elems.isNotEmpty() && elems[0] == '1') return code
    }
    return null
}

/**
 * The day's temperature extremes (max to min, rounded °C) across
 * the given AMeDAS point-block bodies, or null when no usable
 * temperature record exists in any of them. Each body is the
 * 3-hour block JSON: an object keyed by observation timestamp,
 * whose records carry "temp": [value, qualityFlag].
 */
fun parseAmedasDayExtremes(blockBodies: List<String>): Pair<Int, Int>? {
    var max = Double.NEGATIVE_INFINITY
    var min = Double.POSITIVE_INFINITY
    var found = false
    for (body in blockBodies) {
        val root = try {
            JSONObject(body)
        } catch (_: Exception) {
            continue
        }
        val keys = root.keys()
        while (keys.hasNext()) {
            val record = root.optJSONObject(keys.next()) ?: continue
            val temp = record.optJSONArray("temp") ?: continue
            if (temp.length() < 2) continue
            val flag = temp.optInt(1, -1)
            if (flag != 0 && flag != 1) continue
            val value = temp.optDouble(0, Double.NaN)
            if (value.isNaN()) continue
            found = true
            if (value > max) max = value
            if (value < min) min = value
        }
    }
    if (!found) return null
    return Math.round(max).toInt() to Math.round(min).toInt()
}

// ---------------------------------------------------------------------
// layout36: overseas cities. The JMA feeds cover Japan only, so an
// overseas selection rides the existing Open-Meteo fetch (already
// used for the precipitation sentence / current temperature) plus
// its daily forecast. Cities appear in the settings prefecture
// list after the Japanese prefectures; area/city rows then have a
// single entry (the city itself).
// ---------------------------------------------------------------------

data class IntlCity(
    val code: String,
    val nameZh: String,
    val nameJa: String,
    val nameEn: String,
    val lat: Double,
    val lon: Double,
)

val INTL_CITIES = listOf(
    IntlCity("NYC", "紐約（美國）", "ニューヨーク（アメリカ）", "New York, USA", 40.7128, -74.0060),
    IntlCity("LAX", "洛杉磯（美國）", "ロサンゼルス（アメリカ）", "Los Angeles, USA", 34.0522, -118.2437),
    IntlCity("SFO", "舊金山（美國）", "サンフランシスコ（アメリカ）", "San Francisco, USA", 37.7749, -122.4194),
    IntlCity("CHI", "芝加哥（美國）", "シカゴ（アメリカ）", "Chicago, USA", 41.8781, -87.6298),
    IntlCity("HNL", "檀香山（夏威夷）", "ホノルル（ハワイ）", "Honolulu, Hawaii", 21.3099, -157.8581),
    IntlCity("YVR", "溫哥華（加拿大）", "バンクーバー（カナダ）", "Vancouver, Canada", 49.2827, -123.1207),
    IntlCity("YYZ", "多倫多（加拿大）", "トロント（カナダ）", "Toronto, Canada", 43.6532, -79.3832),
    IntlCity("LHR", "倫敦（英國）", "ロンドン（イギリス）", "London, UK", 51.5074, -0.1278),
    IntlCity("CDG", "巴黎（法國）", "パリ（フランス）", "Paris, France", 48.8566, 2.3522),
    IntlCity("BER", "柏林（德國）", "ベルリン（ドイツ）", "Berlin, Germany", 52.5200, 13.4050),
    IntlCity("AMS", "阿姆斯特丹（荷蘭）", "アムステルダム（オランダ）", "Amsterdam, Netherlands", 52.3676, 4.9041),
    IntlCity("MAD", "馬德里（西班牙）", "マドリード（スペイン）", "Madrid, Spain", 40.4168, -3.7038),
    IntlCity("FCO", "羅馬（義大利）", "ローマ（イタリア）", "Rome, Italy", 41.9028, 12.4964),
    IntlCity("ZRH", "蘇黎世（瑞士）", "チューリッヒ（スイス）", "Zurich, Switzerland", 47.3769, 8.5417),
    IntlCity("DXB", "杜拜（UAE）", "ドバイ（UAE）", "Dubai, UAE", 25.2048, 55.2708),
    IntlCity("SIN", "新加坡", "シンガポール", "Singapore", 1.3521, 103.8198),
    IntlCity("BKK", "曼谷（泰國）", "バンコク（タイ）", "Bangkok, Thailand", 13.7563, 100.5018),
    IntlCity("HKG", "香港", "香港", "Hong Kong", 22.3193, 114.1694),
    IntlCity("TPE", "台北（台灣）", "台北（台湾）", "Taipei, Taiwan", 25.0330, 121.5654),
    IntlCity("ICN", "首爾（韓國）", "ソウル（韓国）", "Seoul, South Korea", 37.5665, 126.9780),
    IntlCity("PVG", "上海（中國）", "上海（中国）", "Shanghai, China", 31.2304, 121.4737),
    IntlCity("SYD", "雪梨（澳洲）", "シドニー（オーストラリア）", "Sydney, Australia", -33.8688, 151.2093),
    IntlCity("AKL", "奧克蘭（紐西蘭）", "オークランド（ニュージーランド）", "Auckland, New Zealand", -36.8485, 174.7633),
    IntlCity("GRU", "聖保羅（巴西）", "サンパウロ（ブラジル）", "Sao Paulo, Brazil", -23.5505, -46.6333),
)

/** Settings-list entries for the overseas cities (after the
 *  Japanese prefectures), named in the current UI language. */
fun intlCityOptions(): List<RegionOption> = INTL_CITIES.map {
    RegionOption(BoardRegion.INTL_PREFIX + it.code, L10n.t(it.nameZh, it.nameJa, it.nameEn))
}

fun intlCityByPrefCode(prefCode: String): IntlCity? =
    INTL_CITIES.firstOrNull { BoardRegion.INTL_PREFIX + it.code == prefCode }

/** WMO weather code -> the JMA-style code bands [weatherKind]
 *  understands (100 sun / 101 sun-cloud / 200 cloud / 300 rain /
 *  400 snow / 303 mixed). */
fun wmoToBoardCode(wmo: Int): String = when (wmo) {
    0 -> "100"
    1 -> "101"
    2 -> "201"
    3, 45, 48 -> "200"
    in SNOW_WMO_CODES -> "400"
    56, 57, 66, 67 -> "303"
    else -> "300"
}

/** Open-Meteo daily forecast -> up to 7 board days from the
 *  first row (the city's today, timezone=auto). */
fun parseOpenMeteoDaily(body: String): List<BoardDay> {
    val daily = JSONObject(body).getJSONObject("daily")
    val times = daily.getJSONArray("time")
    val codes = daily.getJSONArray("weather_code")
    val maxs = daily.getJSONArray("temperature_2m_max")
    val mins = daily.getJSONArray("temperature_2m_min")
    val out = ArrayList<BoardDay>()
    for (i in 0 until minOf(times.length(), 7)) {
        val date = LocalDate.parse(times.getString(i).substring(0, 10))
        out += BoardDay(
            dateLabel = "${date.dayOfMonth}日",
            weekdayLabel = WEEKDAY_JA[date.dayOfWeek.value - 1],
            weatherCode = wmoToBoardCode(codes.optInt(i, 3)),
            tempMax = if (maxs.isNull(i)) null else Math.round(maxs.optDouble(i)).toInt(),
            tempMin = if (mins.isNull(i)) null else Math.round(mins.optDouble(i)).toInt(),
        )
    }
    return out
}
