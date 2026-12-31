package jp.nuits.echomuse.web

import jp.nuits.echomuse.board.CropAnchor
import jp.nuits.echomuse.board.DestinationPolicy
import jp.nuits.echomuse.board.IcsFeedPolicy
import jp.nuits.echomuse.board.IcsUrlReject
import jp.nuits.echomuse.board.IcsUrlsValidation
import jp.nuits.echomuse.board.SlideAddResult
import jp.nuits.echomuse.board.SlideshowPolicy
import jp.nuits.echomuse.board.ipv4LiteralBytes
import jp.nuits.echomuse.board.isPublicIpBytes
import jp.nuits.echomuse.board.isPublicInetAddress
import jp.nuits.echomuse.board.validateCalendarUrlsText
import jp.nuits.echomuse.camera.PhotoQuality
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The web setup page: a tiny, short-lived HTTP server the device
 * itself hosts on the home LAN so the user can paste the standby
 * calendar's ICS addresses from a phone or PC browser instead of
 * typing them on the device. It exists only while the settings
 * screen's Web設定ページ is open, and the device screen shows the
 * PIN, a QR code and the access URL for that one session.
 *
 * Security shape (the page is an input path for secret URLs, so
 * it is treated as hostile-input surface):
 * - The session lasts at most SESSION_MS and is started only
 *   from the on-device settings screen; the standby screen never
 *   shows the PIN.
 * - A fresh 6-digit PIN per session gates the form; wrong PINs
 *   are counted and the session dies at MAX_PIN_ATTEMPTS. The QR
 *   code carries the URL only, never the PIN.
 * - Each form carries a random session token (CSRF); the save
 *   form's token is issued only after PIN authentication, is
 *   rotated on every render, and is single-use. Saving works
 *   only via POST, and a successful save closes the session.
 * - The stored addresses are never served before authentication:
 *   the PIN form does not contain them.
 * - Responses forbid scripts and framing (CSP default-src
 *   'none', nosniff, no-store); every value reflected into the
 *   HTML is escaped; the page loads no external resource and
 *   contains no script at all.
 * - Saving goes through the same IcsFeedPolicy validation as the
 *   settings dialog and the adb receiver (validateCalendarUrlsText
 *   + EchoMuseRuntime.setCalendarIcsUrls), so no surface can
 *   store an address the policy rejects.
 * - The socket accepts only LAN (non-public) source addresses.
 *
 * The request-handling core (WebSetupCore) is pure and unit
 * tested; WebSetupServer is the thin socket shell around it.
 */

object WebSetupPolicy {
    /** Fixed listen port, so the URL shown on the device is the
     *  same every session: http://<device-lan-ip>:18080/ */
    const val PORT = 18080

    /** A session lives at most this long (5 minutes). */
    const val SESSION_MS = 300_000L

    /** Once photo work (upload / delete / pin) starts, the
     *  session may live this long instead (10 minutes): picking
     *  and uploading several photos does not fit the plain
     *  5-minute window. Every other rule (LAN only, PIN, CSRF
     *  tokens) is unchanged; see WebSetupSession.extendForPhotoWork. */
    const val PHOTO_SESSION_MS = 600_000L

    /** Wrong PIN entries tolerated before the session dies. */
    const val MAX_PIN_ATTEMPTS = 5

    /** Request body cap (the ICS text itself is capped at 8000
     *  characters by IcsFeedPolicy; this leaves form overhead). */
    const val MAX_REQUEST_BYTES = 32_768

    /** Request body cap for the photo upload route only: one
     *  photo may be up to SlideshowPolicy.MAX_UPLOAD_BYTES, plus
     *  multipart framing overhead. */
    const val MAX_PHOTO_REQUEST_BYTES = 12 * 1024 * 1024
    const val MAX_HEADER_BYTES = 8_192
}

/** Escapes a string for inclusion in the served HTML. Applied to
 *  every value the pages reflect (submitted text, stored text). */
fun escapeHtml(s: String): String {
    val sb = StringBuilder(s.length + 16)
    for (c in s) {
        when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(c)
        }
    }
    return sb.toString()
}

/** Decodes one application/x-www-form-urlencoded component
 *  (%XX as UTF-8 bytes, '+' as space; a malformed % is literal). */
internal fun formDecode(s: String): String {
    val bytes = ArrayList<Byte>()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c == '+' -> bytes.add(0x20)
            c == '%' && i + 2 < s.length -> {
                val hex = s.substring(i + 1, i + 3)
                val v = hex.toIntOrNull(16)
                if (v != null) {
                    bytes.add(v.toByte())
                    i += 2
                } else {
                    for (b in c.toString().toByteArray(Charsets.UTF_8)) bytes.add(b)
                }
            }
            else -> for (b in c.toString().toByteArray(Charsets.UTF_8)) bytes.add(b)
        }
        i++
    }
    return bytes.toByteArray().toString(Charsets.UTF_8)
}

/** Parses a form-urlencoded request body into name/value pairs. */
fun parseFormUrlEncoded(body: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    if (body.isEmpty()) return out
    for (pair in body.split('&')) {
        if (pair.isEmpty()) continue
        val eq = pair.indexOf('=')
        if (eq < 0) {
            out[formDecode(pair)] = ""
        } else {
            out[formDecode(pair.substring(0, eq))] = formDecode(pair.substring(eq + 1))
        }
    }
    return out
}

/** Parses a form-urlencoded body keeping every value of a
 *  repeated name (the photo-delete form's checkboxes share one
 *  name). Order of appearance is preserved per name. */
fun parseFormMultiUrlEncoded(body: String): Map<String, List<String>> {
    val out = LinkedHashMap<String, MutableList<String>>()
    if (body.isNotEmpty()) {
        for (pair in body.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val name: String
            val value: String
            if (eq < 0) {
                name = formDecode(pair)
                value = ""
            } else {
                name = formDecode(pair.substring(0, eq))
                value = formDecode(pair.substring(eq + 1))
            }
            out.getOrPut(name) { mutableListOf() } += value
        }
    }
    return out
}

/** Constant-time string comparison for PINs and tokens. */
internal fun tokensEqual(a: String, b: String): Boolean =
    MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

/** Traditional Chinese explanation of an ICS policy rejection, for display
 *  on the web form (the same wording as the settings dialog). */
fun icsRejectMessage(reason: IcsUrlReject): String = when (reason) {
    IcsUrlReject.NOT_HTTPS -> "只能使用 https 網址"
    IcsUrlReject.HAS_USER_INFO -> "不能使用包含驗證資訊的網址"
    IcsUrlReject.MALFORMED -> "網址格式不正確"
    IcsUrlReject.NON_PUBLIC_HOST -> "不能使用私人位址"
    IcsUrlReject.TOO_MANY_LINES -> "最多 ${IcsFeedPolicy.MAX_URL_LINES} 筆"
    IcsUrlReject.LINE_TOO_LONG -> "每筆最多 ${IcsFeedPolicy.MAX_URL_LINE_CHARS} 個字元"
    IcsUrlReject.TOTAL_TOO_LONG -> "總計最多 ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS} 個字元"
}

/**
 * Picks the device's LAN IPv4 address from (interface name,
 * address) candidates: a wlan interface wins, loopback and
 * public addresses are never used (the page is LAN-only).
 */
fun pickLanIpv4(candidates: List<Pair<String, String>>): String? {
    val usable = candidates.filter { (_, addr) ->
        val bytes = ipv4LiteralBytes(addr) ?: return@filter false
        !isPublicIpBytes(bytes) && !addr.startsWith("127.") && addr != "0.0.0.0"
    }
    return usable.firstOrNull { (name, _) -> name.startsWith("wlan") }?.second
        ?: usable.firstOrNull()?.second
}

/** One web setup session: PIN, form token, expiry, attempt and
 *  lifecycle state. Created by the runtime when the user opens
 *  the Web設定ページ on the device. */
class WebSetupSession private constructor(
    val pin: String,
    val formToken: String,
    val expiresAtMs: Long,
    /** Random per-session token for the detection-log
     *  download URL (…/detection-log?t=…). The device screen
     *  shows it as a QR code, so a phone can fetch the log
     *  with that one scan — no PIN round-trip. It authorizes
     *  nothing else (no settings access), travels only on
     *  the LAN, and dies with the session. */
    val downloadToken: String,
) {
    var pinAttempts: Int = 0
        private set
    var authenticated: Boolean = false
        private set
    var saveToken: String? = null
        private set
    var closed: Boolean = false
        private set
    var closeReason: String = ""
        private set
    var savedFeedCount: Int = -1
        private set

    /** Extended expiry once photo work has begun (see
     *  [extendForPhotoWork]); 0 while never extended. */
    var extendedExpiresAtMs: Long = 0L
        private set

    /** The expiry that actually applies: the plain one, or the
     *  photo-work extension when it reaches further. */
    val effectiveExpiresAtMs: Long
        get() = maxOf(expiresAtMs, extendedExpiresAtMs)

    /** Destination values carried in by a value-filled link
     *  (GET /?dest_id=...&dest_label=...), stashed before PIN
     *  authentication and prefilled into the destination form
     *  after it. They are never applied on their own — saving
     *  still needs the authenticated form's explicit POST — and
     *  they are never logged. */
    var pendingDestId: String? = null
    var pendingDestLabel: String? = null

    /** Extends the session for photo work: from the first
     *  photo operation on, the session may run until
     *  [WebSetupPolicy.PHOTO_SESSION_MS] past [nowMs] (never
     *  shorter than the expiry already in effect). */
    fun extendForPhotoWork(nowMs: Long) {
        val target = nowMs + WebSetupPolicy.PHOTO_SESSION_MS
        if (target > extendedExpiresAtMs) extendedExpiresAtMs = target
    }

    fun recordPinFailure(): Int {
        pinAttempts++
        return pinAttempts
    }

    fun markAuthenticated(newSaveToken: String) {
        authenticated = true
        saveToken = newSaveToken
    }

    fun rotateSaveToken(newSaveToken: String) {
        saveToken = newSaveToken
    }

    fun markSaved(feedCount: Int) {
        savedFeedCount = feedCount
        close("saved")
    }

    fun close(reason: String) {
        if (!closed) {
            closed = true
            closeReason = reason
        }
    }

    companion object {
        private val random = SecureRandom()

        internal fun randomToken(): String {
            val bytes = ByteArray(16)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        fun create(nowMs: Long, ttlMs: Long = WebSetupPolicy.SESSION_MS): WebSetupSession =
            WebSetupSession(
                pin = "%06d".format(random.nextInt(1_000_000)),
                formToken = randomToken(),
                expiresAtMs = nowMs + ttlMs,
                downloadToken = randomToken(),
            )

        /** For tests: a session with a known PIN and token. */
        fun forTest(
            pin: String,
            formToken: String,
            expiresAtMs: Long,
            downloadToken: String = "testdownloadtoken",
        ): WebSetupSession =
            WebSetupSession(pin, formToken, expiresAtMs, downloadToken)
    }
}

/** A response produced by WebSetupCore: HTTP status + body.
 *  HTML pages use the defaults; the detection-log download
 *  overrides [contentType] and [contentDisposition] so the
 *  browser saves the text as a file. The socket layer adds
 *  the transport and security headers. */
data class WebHttpResponse(
    val status: Int,
    val reason: String,
    val html: String,
    val contentType: String = "text/html; charset=utf-8",
    val contentDisposition: String? = null,
)

/** What the edit page shows about the destination setting: the
 *  selected entry's label (null = main chat) and the saved
 *  (id, label) entries to pick from. IDs appear only inside the
 *  authenticated page, like the ICS addresses. */
data class DestinationView(
    val selectedLabel: String? = null,
    val entries: List<Pair<String, String>> = emptyList(),
)

/** What the edit page shows about the slideshow: the photo
 *  count, the stored total, and each photo's stored size (the
 *  list is numbered — file names are never shown). */
data class SlideshowView(
    val sizesBytes: List<Long> = emptyList(),
    val pinnedIndex: Int = -1,
    /** Base64 JPEG thumbnails aligned with [sizesBytes]
     *  (null where one could not be made). Shown only on the
     *  PIN-authenticated edit page. */
    val thumbnailsBase64: List<String?> = emptyList(),
    /** Current switch interval in seconds. */
    val intervalSec: Int = SlideshowPolicy.DEFAULT_INTERVAL_SEC,
) {
    val count: Int get() = sizesBytes.size
    val totalBytes: Long get() = sizesBytes.sum()
}

/** User-facing message for a photo intake outcome. */
fun slideAddMessage(result: SlideAddResult): String = when (result) {
    SlideAddResult.OK -> "已新增照片"
    SlideAddResult.BAD_FORMAT -> "請選擇 JPEG 或 PNG 圖片"
    SlideAddResult.PORTRAIT -> "無法登錄直式照片（請選擇橫式照片）"
    SlideAddResult.TOO_MANY -> "照片最多 ${SlideshowPolicy.MAX_PHOTOS} 張"
    SlideAddResult.TOTAL_TOO_LARGE -> "已達容量上限（總計 30MB）"
    SlideAddResult.DECODE_FAILED -> "無法讀取圖片"
}

/** layout28: camera / security settings shown on the edit
 *  page — three independent quality systems (normal snapshot,
 *  remote capture, security burst) plus the burst and
 *  security-mode numbers. Intervals are tenths of a second. */
data class CameraSettingsView(
    val photoQuality: PhotoQuality = PhotoQuality.MAX,
    val remotePhotoQuality: PhotoQuality = PhotoQuality.HIGH,
    val remoteBurstCount: Int = 5,
    val remoteBurstIntervalTenths: Int = 20,
    val burstPhotoQuality: PhotoQuality = PhotoQuality.MEDIUM,
    val burstCount: Int = 5,
    val burstIntervalTenths: Int = 20,
    val securityStartDelayMin: Int = 5,
    val securityAlarmEnabled: Boolean = true,
    val securitySensitivity: Int = 5,
    val securityCooldownSec: Int = 60,
    val securityDailyLimit: Int = 100,
    /** layout34: read the reply to a normal snapshot photo
     *  aloud on the device (speech.say). */
    val photoReplySpeechEnabled: Boolean = true,
)

/** layout33: night-mode auto schedule shown on the edit page.
 *  Times are minutes of day; the window may wrap midnight. */
data class NightSettingsView(
    val scheduleEnabled: Boolean = false,
    val startMin: Int = 23 * 60,
    val endMin: Int = 7 * 60,
    val nightEnabled: Boolean = false,
)

/**
 * The pure request handler of the web setup page. [saveUrls]
 * persists a validated address list (the runtime's setter,
 * which re-validates); [currentUrlsText] supplies the stored
 * addresses for the post-authentication editor.
 *
 * The destination and slideshow callbacks follow the same
 * shape: reads supply display data only, writes go through the
 * runtime's validated setters, and photo bytes are handed over
 * without ever being reflected into a page or a log.
 *
 * Saving the ICS addresses closes the session (the original
 * one-shot flow). Destination and photo operations instead
 * return to the edit page with a notice, because they are
 * normally done several at a time; the session still ends by
 * expiry, and photo work extends that expiry once (see
 * WebSetupPolicy.PHOTO_SESSION_MS).
 */
class WebSetupCore(
    val session: WebSetupSession,
    private val nowMs: () -> Long,
    private val currentUrlsText: () -> String,
    private val saveUrls: (String) -> Boolean,
    private val newToken: () -> String = { WebSetupSession.randomToken() },
    private val currentDestination: () -> DestinationView = { DestinationView() },
    private val saveDestination: (String, String) -> Boolean = { _, _ -> false },
    private val generateDestination: (String) -> Boolean = { false },
    private val clearDestination: () -> Unit = {},
    private val slideshowInfo: () -> SlideshowView = { SlideshowView() },
    private val addPhoto: (ByteArray, CropAnchor) -> SlideAddResult = { _, _ -> SlideAddResult.BAD_FORMAT },
    private val deletePhotos: (List<Int>) -> Unit = {},
    private val pinPhoto: (Int?) -> Unit = {},
    private val setSlideshowInterval: (Int) -> Boolean = { false },
    /** layout28: current camera / security settings for the
     *  edit page's camera section. */
    private val cameraSettingsInfo: () -> CameraSettingsView = { CameraSettingsView() },
    /** layout28: applies the whole camera settings form
     *  (already range-validated here; the runtime clamps
     *  again in its setters). */
    private val applyCameraSettings: (CameraSettingsView) -> Boolean = { false },
    /** layout33: current night-mode schedule for the edit page. */
    private val nightSettingsInfo: () -> NightSettingsView = { NightSettingsView() },
    /** layout33: applies the night schedule form. */
    private val applyNightSettings: (NightSettingsView) -> Boolean = { false },
    private val detectionLogText: () -> String = { "" },
) {
    val expiresAtMs: Long get() = session.effectiveExpiresAtMs

    fun handle(
        method: String,
        path: String,
        form: Map<String, String>,
        multiForm: Map<String, List<String>> = emptyMap(),
    ): WebHttpResponse {
        if (session.closed) {
            return page(410, "Gone", noticePage("此設定頁面已結束", "請從裝置的設定畫面重新開啟。"))
        }
        if (nowMs() >= session.effectiveExpiresAtMs) {
            session.close("expired")
            return page(410, "Gone", noticePage("已超過限制時間", "請從裝置的設定畫面重新開啟。"))
        }
        return when {
            method == "GET" && path == "/" ->
                if (session.authenticated) {
                    page(200, "OK", editPage(error = null, prefill = currentUrlsText()))
                } else {
                    page(200, "OK", pinPage(error = null))
                }
            method == "GET" && path == "/detection-log" -> handleDetectionLogDownload(form)
            method == "POST" && path == "/auth" -> handleAuth(form)
            method == "POST" && path == "/save" -> handleSave(form)
            method == "POST" && path == "/save-dest" -> handleSaveDestination(form)
            method == "POST" && path == "/background-delete" -> handleDeletePhotos(form, multiForm)
            method == "POST" && path == "/background-pin" -> handlePinPhoto(form)
            method == "POST" && path == "/background-interval" -> handleSlideshowInterval(form)
            method == "POST" && path == "/camera-quality" -> handleCameraQuality(form)
            method == "POST" && path == "/night-schedule" -> handleNightSchedule(form)
            method == "GET" || method == "POST" ->
                page(404, "Not Found", noticePage("找不到頁面", ""))
            else ->
                page(405, "Method Not Allowed", noticePage("無法使用此方法", ""))
        }
    }

    /**
     * Stashes destination values carried by a value-filled link
     * (GET /?dest_id=...&dest_label=...) for the destination
     * form's prefill. Called by the server for GET requests
     * before [handle]. Values are length-capped here and fully
     * validated only when the form is saved; nothing is applied
     * (or logged) at this point.
     */
    fun noteLinkPrefill(query: Map<String, String>) {
        if (session.closed) return
        query["dest_id"]?.take(DestinationPolicy.MAX_ID_CHARS + 32)
            ?.let { session.pendingDestId = it }
        query["dest_label"]?.take(DestinationPolicy.MAX_LABEL_CHARS + 32)
            ?.let { session.pendingDestLabel = it }
    }

    /**
     * The photo upload route (POST /background, multipart). The
     * socket layer routes here instead of [handle] because the
     * body is binary. The same gates apply: open session,
     * PIN-authenticated, and the form's single-use save token
     * travels as a multipart field.
     */
    fun handleUpload(contentType: String?, body: ByteArray): WebHttpResponse {
        if (session.closed) {
            return page(410, "Gone", noticePage("此設定頁面已結束", "請從裝置的設定畫面重新開啟。"))
        }
        if (nowMs() >= session.effectiveExpiresAtMs) {
            session.close("expired")
            return page(410, "Gone", noticePage("已超過限制時間", "請從裝置的設定畫面重新開啟。"))
        }
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("請先輸入 PIN", ""))
        }
        val boundary = multipartBoundary(contentType)
            ?: return page(400, "Bad Request", noticePage("表單無效", "請重新開啟。"))
        val parts = parseMultipartForm(body, boundary)
        val token = parts["token"]?.text() ?: ""
        val expected = session.saveToken
        if (expected == null || !tokensEqual(token, expected)) {
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        // Photo work has begun: the session may now run up to
        // the photo-work limit (see WebSetupPolicy).
        session.extendForPhotoWork(nowMs())
        val photo = parts["photo"]
        if (photo == null || photo.bytes.isEmpty()) {
            return page(200, "OK", editPage(error = "尚未選擇照片", prefill = currentUrlsText()))
        }
        if (photo.bytes.size > SlideshowPolicy.MAX_UPLOAD_BYTES) {
            return page(
                200, "OK",
                editPage(error = "照片太大（每張上限 10MB）", prefill = currentUrlsText()),
            )
        }
        val anchor = CropAnchor.parse(parts["anchor"]?.text())
        val result = addPhoto(photo.bytes, anchor)
        return if (result == SlideAddResult.OK) {
            page(200, "OK", editPage(error = null, notice = slideAddMessage(result), prefill = currentUrlsText()))
        } else {
            page(200, "OK", editPage(error = slideAddMessage(result), prefill = currentUrlsText()))
        }
    }

    /**
     * The detection-log download (GET /detection-log). Two
     * ways in, both inside this session: the PIN-authenticated
     * edit page links here directly, and the QR code on the
     * device screen carries the session's download token as
     * ?t=… so one scan completes the download. The token
     * authorizes only this download. The body is the raw log
     * text (oldest first), served as an attachment.
     * [form] carries the query parameters for GET requests.
     */
    private fun handleDetectionLogDownload(form: Map<String, String>): WebHttpResponse {
        val tokenOk = tokensEqual(form["t"] ?: "", session.downloadToken)
        if (!session.authenticated && !tokenOk) {
            return page(
                403, "Forbidden",
                noticePage(
                    "無法下載",
                    "請掃描裝置畫面上顯示的偵測記錄 QR Code，或先輸入 PIN。",
                ),
            )
        }
        return WebHttpResponse(
            status = 200,
            reason = "OK",
            html = detectionLogText(),
            contentType = "text/plain; charset=utf-8",
            contentDisposition = "attachment; filename=\"echomuse-detection-log.txt\"",
        )
    }

    private fun checkSaveToken(form: Map<String, String>): Boolean {
        val expected = session.saveToken
        val token = form["token"] ?: ""
        return expected != null && tokensEqual(token, expected)
    }

    private fun handleSaveDestination(form: Map<String, String>): WebHttpResponse {
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("請先輸入 PIN", ""))
        }
        if (!checkSaveToken(form)) {
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        val notice: String = when (form["action"]) {
            "save" -> {
                val id = form["dest_id"] ?: ""
                val label = form["dest_label"] ?: ""
                if (saveDestination(id, label)) {
                    session.pendingDestId = null
                    session.pendingDestLabel = null
                    "已儲存目的地"
                } else {
                    return page(
                        200, "OK",
                        editPage(error = "無法儲存目的地（請確認 ID 與名稱）", prefill = currentUrlsText()),
                    )
                }
            }
            "pick" -> {
                val id = form["pick_id"] ?: ""
                val entry = currentDestination().entries.firstOrNull { it.first == id }
                if (entry != null && saveDestination(entry.first, entry.second)) {
                    session.pendingDestId = null
                    session.pendingDestLabel = null
                    "已將目的地切換為「${entry.second}」"
                } else {
                    return page(
                        200, "OK",
                        editPage(error = "無法切換目的地", prefill = currentUrlsText()),
                    )
                }
            }
            "generate" -> {
                val label = form["gen_label"] ?: ""
                if (generateDestination(label)) {
                    "已建立新的目的地"
                } else {
                    return page(
                        200, "OK",
                        editPage(error = "無法建立新的目的地（請確認名稱）", prefill = currentUrlsText()),
                    )
                }
            }
            "clear" -> {
                clearDestination()
                "已將目的地切回主聊天"
            }
            else -> return page(400, "Bad Request", noticePage("表單無效", "請重新開啟。"))
        }
        return page(200, "OK", editPage(error = null, notice = notice, prefill = currentUrlsText()))
    }

    private fun handleDeletePhotos(
        form: Map<String, String>,
        multiForm: Map<String, List<String>>,
    ): WebHttpResponse {
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("請先輸入 PIN", ""))
        }
        if (!checkSaveToken(form)) {
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        session.extendForPhotoWork(nowMs())
        val indices = multiForm["del"].orEmpty()
            .mapNotNull { it.toIntOrNull() }
            .distinct()
        if (indices.isEmpty()) {
            return page(
                200, "OK",
                editPage(error = "尚未選擇要刪除的照片", prefill = currentUrlsText()),
            )
        }
        deletePhotos(indices)
        return page(
            200, "OK",
            editPage(error = null, notice = "已刪除 ${indices.size} 張照片", prefill = currentUrlsText()),
        )
    }

    private fun handlePinPhoto(form: Map<String, String>): WebHttpResponse {
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("請先輸入 PIN", ""))
        }
        if (!checkSaveToken(form)) {
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        session.extendForPhotoWork(nowMs())
        val raw = form["pin_index"] ?: ""
        val notice = if (raw == "none") {
            pinPhoto(null)
            "已解除固定（將回到投影片播放）"
        } else {
            val index = raw.toIntOrNull()
            if (index == null) {
                return page(400, "Bad Request", noticePage("表單無效", "請重新開啟。"))
            }
            pinPhoto(index)
            "已固定照片 ${index + 1}"
        }
        return page(200, "OK", editPage(error = null, notice = notice, prefill = currentUrlsText()))
    }

    private fun handleSlideshowInterval(form: Map<String, String>): WebHttpResponse {
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("請先輸入 PIN", ""))
        }
        if (!checkSaveToken(form)) {
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        session.extendForPhotoWork(nowMs())
        val sec = form["interval_sec"]?.toIntOrNull()
        if (sec == null || sec !in SlideshowPolicy.INTERVAL_CHOICES_SEC ||
            !setSlideshowInterval(sec)
        ) {
            return page(
                200, "OK",
                editPage(error = "無法設定切換間隔", prefill = currentUrlsText()),
            )
        }
        return page(
            200, "OK",
            editPage(
                error = null,
                notice = "已將切換間隔設定為 ${intervalLabel(sec)}",
                prefill = currentUrlsText(),
            ),
        )
    }

    /** layout28: the camera / security settings form — three
     *  independent quality systems plus burst counts,
     *  intervals and the security-mode numbers. Every value
     *  is range-checked here; anything invalid rejects the
     *  whole form without touching the stored settings. */
    private fun handleCameraQuality(form: Map<String, String>): WebHttpResponse {
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("請先輸入 PIN", ""))
        }
        if (!checkSaveToken(form)) {
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        fun quality(name: String): PhotoQuality? =
            PhotoQuality.entries.firstOrNull { it.name == form[name] }
        fun intIn(name: String, range: IntRange): Int? =
            form[name]?.toIntOrNull()?.takeIf { it in range }
        fun intervalTenths(name: String): Int? {
            val sec = form[name]?.toDoubleOrNull() ?: return null
            val tenths = kotlin.math.round(sec * 10).toInt()
            return tenths.takeIf { it in 5..100 }
        }
        val photo = quality("photo_quality")
        val remote = quality("remote_quality")
        val burst = quality("burst_quality")
        val remoteCount = intIn("remote_count", 1..20)
        val remoteInterval = intervalTenths("remote_interval")
        val burstCount = intIn("burst_count", 1..20)
        val burstInterval = intervalTenths("burst_interval")
        val delayMin = intIn("security_delay_min", 0..10)
        val sensitivity = intIn("security_sensitivity", 1..10)
        val cooldown = intIn("security_cooldown_sec", 10..600)
        val dailyLimit = intIn("security_daily_limit", 10..500)
        if (photo == null || remote == null || burst == null ||
            remoteCount == null || remoteInterval == null ||
            burstCount == null || burstInterval == null ||
            delayMin == null || sensitivity == null ||
            cooldown == null || dailyLimit == null
        ) {
            return page(
                200, "OK",
                editPage(error = "相機設定值超出範圍", prefill = currentUrlsText()),
            )
        }
        val view = CameraSettingsView(
            photoQuality = photo,
            remotePhotoQuality = remote,
            remoteBurstCount = remoteCount,
            remoteBurstIntervalTenths = remoteInterval,
            burstPhotoQuality = burst,
            burstCount = burstCount,
            burstIntervalTenths = burstInterval,
            securityStartDelayMin = delayMin,
            securityAlarmEnabled = form["security_alarm"] == "on",
            securitySensitivity = sensitivity,
            securityCooldownSec = cooldown,
            securityDailyLimit = dailyLimit,
            photoReplySpeechEnabled = form["photo_reply_speech"] == "on",
        )
        if (!applyCameraSettings(view)) {
            return page(
                200, "OK",
                editPage(error = "無法儲存相機設定", prefill = currentUrlsText()),
            )
        }
        return page(
            200, "OK",
            editPage(
                error = null,
                notice = "已儲存相機與保全設定",
                prefill = currentUrlsText(),
            ),
        )
    }

    /** layout33: night-mode auto schedule form. Times come
     *  from <input type="time"> ("HH:MM"); invalid values
     *  reject the whole form. */
    private fun handleNightSchedule(form: Map<String, String>): WebHttpResponse {
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("請先輸入 PIN", ""))
        }
        if (!checkSaveToken(form)) {
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        fun parseTime(name: String): Int? {
            val raw = form[name]?.trim() ?: return null
            val m = Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(raw) ?: return null
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (h !in 0..23 || min !in 0..59) return null
            return h * 60 + min
        }
        val start = parseTime("night_start")
        val end = parseTime("night_end")
        if (start == null || end == null) {
            return page(
                200, "OK",
                editPage(error = "夜間模式的時間不正確", prefill = currentUrlsText()),
            )
        }
        val view = NightSettingsView(
            scheduleEnabled = form["night_schedule"] == "on",
            startMin = start,
            endMin = end,
        )
        if (!applyNightSettings(view)) {
            return page(
                200, "OK",
                editPage(error = "無法儲存夜間模式設定", prefill = currentUrlsText()),
            )
        }
        return page(
            200, "OK",
            editPage(
                error = null,
                notice = "已儲存夜間模式的自動切換",
                prefill = currentUrlsText(),
            ),
        )
    }

    private fun handleAuth(form: Map<String, String>): WebHttpResponse {
        val token = form["token"] ?: ""
        if (!tokensEqual(token, session.formToken)) {
            // The form did not come from the page we served (or is
            // stale). The PIN is not even evaluated without it.
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        val pin = form["pin"] ?: ""
        if (!tokensEqual(pin, session.pin)) {
            val attempts = session.recordPinFailure()
            if (attempts >= WebSetupPolicy.MAX_PIN_ATTEMPTS) {
                session.close("attempts")
                return page(
                    403, "Forbidden",
                    noticePage("已達 PIN 嘗試次數上限", "請從裝置的設定畫面重新開啟。"),
                )
            }
            val left = WebSetupPolicy.MAX_PIN_ATTEMPTS - attempts
            return page(200, "OK", pinPage(error = "PIN 不正確（還剩 ${left} 次）"))
        }
        session.markAuthenticated(newToken())
        return page(200, "OK", editPage(error = null, prefill = currentUrlsText()))
    }

    private fun handleSave(form: Map<String, String>): WebHttpResponse {
        if (!session.authenticated) {
            return page(403, "Forbidden", noticePage("請先輸入 PIN", ""))
        }
        val expected = session.saveToken
        val token = form["token"] ?: ""
        if (expected == null || !tokensEqual(token, expected)) {
            return page(403, "Forbidden", noticePage("表單無效", "請重新開啟。"))
        }
        val text = form["urls"] ?: ""
        return when (val v = validateCalendarUrlsText(text)) {
            is IcsUrlsValidation.Ng ->
                page(200, "OK", editPage(error = icsRejectMessage(v.reason), prefill = text))
            is IcsUrlsValidation.Ok -> {
                if (saveUrls(text)) {
                    session.markSaved(v.urls.size)
                    page(
                        200, "OK",
                        noticePage("已儲存", "已將行程行事曆網址更新為 ${v.urls.size} 筆。此頁面可以關閉了。"),
                    )
                } else {
                    page(200, "OK", editPage(error = "無法儲存", prefill = text))
                }
            }
        }
    }

    /** Renders the edit page with a fresh single-use save token.
     *  Every form on the page carries that one token; whichever
     *  form is submitted consumes it, and the re-rendered page
     *  issues the next one. */
    private fun editPage(error: String?, prefill: String, notice: String? = null): String {
        val token = newToken()
        session.rotateSaveToken(token)
        val tok = escapeHtml(token)
        val dest = currentDestination()
        val currentDestLabel = dest.selectedLabel ?: DestinationPolicy.mainLabel()
        // Prefill priority: values from a value-filled link win
        // over the stored ones, so the link flow lands on a form
        // that only needs the save button.
        val destIdValue = session.pendingDestId ?: dest.entries
            .firstOrNull { it.second == dest.selectedLabel }?.first ?: ""
        val destLabelValue = session.pendingDestLabel ?: dest.selectedLabel ?: ""
        val pickOptions = dest.entries.joinToString("") { (id, label) ->
            "<option value=\"${escapeHtml(id)}\">${escapeHtml(label)}</option>"
        }
        val pickForm = if (dest.entries.isEmpty()) {
            ""
        } else {
            """
            <p>從已登錄的目的地中選擇：
            <select name="pick_id">$pickOptions</select>
            <button type="submit" name="action" value="pick">切換</button></p>
            """.trimIndent()
        }
        val show = slideshowInfo()
        val intervalOptions = SlideshowPolicy.INTERVAL_CHOICES_SEC.joinToString("") { sec ->
            val sel = if (sec == show.intervalSec) " selected" else ""
            "<option value=\"$sec\"$sel>${intervalLabel(sec)}</option>"
        }
        val cam = cameraSettingsInfo()
        fun qualityOptions(current: PhotoQuality): String =
            PhotoQuality.entries.joinToString("") { q ->
                val sel = if (q == current) " selected" else ""
                "<option value=\"${q.name}\"$sel>${q.label}（${q.detail}）</option>"
            }
        fun intervalText(tenths: Int): String = "${tenths / 10}.${tenths % 10}"
        val alarmChecked = if (cam.securityAlarmEnabled) " checked" else ""
        val speechChecked = if (cam.photoReplySpeechEnabled) " checked" else ""
        val cameraQualityForm = """
            <form method="post" action="/camera-quality">
            <input type="hidden" name="token" value="$tok">
            <p><strong>一般拍攝</strong>（當場說「拍一張」）<br>
            畫質：<select name="photo_quality">${qualityOptions(cam.photoQuality)}</select><br>
            <label><input name="photo_reply_speech" type="checkbox" value="on"$speechChecked> 在裝置上以 Muse 的聲音播放照片回覆（僅限一般拍攝。保全連拍・遠端拍攝的回覆不會朗讀）</label></p>
            <p><strong>遠端拍攝</strong>（供主手機下指令使用）<br>
            畫質：<select name="remote_quality">${qualityOptions(cam.remotePhotoQuality)}</select><br>
            連拍張數：<input name="remote_count" type="number" min="1" max="20" value="${cam.remoteBurstCount}" size="4"> 張
            間隔：<input name="remote_interval" type="number" min="0.5" max="10" step="0.5" value="${intervalText(cam.remoteBurstIntervalTenths)}" size="4"> 秒</p>
            <p><strong>保全模式連拍</strong><br>
            畫質：<select name="burst_quality">${qualityOptions(cam.burstPhotoQuality)}</select><br>
            連拍張數：<input name="burst_count" type="number" min="1" max="20" value="${cam.burstCount}" size="4"> 張
            間隔：<input name="burst_interval" type="number" min="0.5" max="10" step="0.5" value="${intervalText(cam.burstIntervalTenths)}" size="4"> 秒</p>
            <p><strong>保全模式</strong><br>
            開始前的等待時間：<input name="security_delay_min" type="number" min="0" max="10" value="${cam.securityStartDelayMin}" size="4"> 分鐘（0 為立即開始）<br>
            <label><input name="security_alarm" type="checkbox" value="on"$alarmChecked> 警報語音（連拍中重複播放「正在拍攝照片」。關閉時僅靜默傳送）</label><br>
            偵測靈敏度：<input name="security_sensitivity" type="number" min="1" max="10" value="${cam.securitySensitivity}" size="4">（1〜10，數字越大越靈敏）<br>
            偵測冷卻時間：<input name="security_cooldown_sec" type="number" min="10" max="600" step="10" value="${cam.securityCooldownSec}" size="5"> 秒<br>
            每日傳送上限：<input name="security_daily_limit" type="number" min="10" max="500" step="10" value="${cam.securityDailyLimit}" size="5"> 張</p>
            <p><button type="submit">儲存相機與保全設定</button></p>
            </form>
            """.trimIndent()
        val night = nightSettingsInfo()
        fun nightTimeText(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)
        val nightChecked = if (night.scheduleEnabled) " checked" else ""
        val nightForm = """
            <form method="post" action="/night-schedule">
            <input type="hidden" name="token" value="$tok">
            <p>目前：<strong>${if (night.nightEnabled) "夜間模式 ON" else "夜間模式 OFF"}</strong></p>
            <p><label><input name="night_schedule" type="checkbox" value="on"$nightChecked> 依時間自動切換</label><br>
            開始時間：<input name="night_start" type="time" value="${nightTimeText(night.startMin)}">
            結束時間：<input name="night_end" type="time" value="${nightTimeText(night.endMin)}"></p>
            <p>在開始時間開啟夜間模式，結束時間關閉（可跨日設定）。若手動切換，該狀態將優先維持到下一次自動切換時間。</p>
            <p><button type="submit">儲存夜間模式設定</button></p>
            </form>
            """.trimIndent()
        val intervalForm = """
            <form method="post" action="/background-interval">
            <input type="hidden" name="token" value="$tok">
            <p>切換間隔：
            <select name="interval_sec">$intervalOptions</select>
            <button type="submit">設定間隔</button></p>
            </form>
            """.trimIndent()
        val photoRows = show.sizesBytes.mapIndexed { i, bytes ->
            val kb = (bytes + 1023) / 1024
            val pinMark = if (i == show.pinnedIndex) "（固定中）" else ""
            val thumb = show.thumbnailsBase64.getOrNull(i)
            val img = if (thumb.isNullOrEmpty()) {
                ""
            } else {
                "<img src=\"data:image/jpeg;base64,$thumb\" alt=\"照片 ${i + 1}\" " +
                    "style=\"width:160px;max-width:100%;border-radius:8px;display:block;margin:0.3em 0\">"
            }
            """
            <div style="display:inline-block;vertical-align:top;margin:0 0.8em 1em 0;width:170px">
            $img
            <label><input type="checkbox" name="del" value="$i"> 照片 ${i + 1}（${kb} KB）$pinMark</label><br>
            <button type="submit" form="pinf" name="pin_index" value="$i">固定為這張照片</button>
            </div>
            """.trimIndent()
        }.joinToString("\n")
        val photoSection = if (show.count == 0) {
            "<p>尚未登錄任何照片。</p>"
        } else {
            """
            <p>已登錄 ${show.count} 張（總計 ${(show.totalBytes + 1023) / 1024} KB，上限 ${SlideshowPolicy.MAX_PHOTOS} 張・總計 30MB）。固定中的照片會停止投影片播放並持續顯示。</p>
            <form method="post" action="/background-delete">
            <input type="hidden" name="token" value="$tok">
            $photoRows
            <p><button type="submit">刪除所選照片</button></p>
            </form>
            <form method="post" action="/background-pin" id="pinf">
            <input type="hidden" name="token" value="$tok">
            <p><button type="submit" name="pin_index" value="none">解除固定（回到投影片播放）</button></p>
            </form>
            """.trimIndent()
        }
        return buildPage(
            "Web 設定頁面",
            """
            ${error?.let { "<p class=\"err\">${escapeHtml(it)}</p>" } ?: ""}
            ${notice?.let { "<p><strong>${escapeHtml(it)}</strong></p>" } ?: ""}
            <h2>行程行事曆 (ICS) 設定</h2>
            <form method="post" action="/save">
            <input type="hidden" name="token" value="$tok">
            <p>請貼上要顯示的行事曆 ICS 網址，每行一筆（僅限 https，最多 ${IcsFeedPolicy.MAX_URL_LINES} 筆，每筆 ${IcsFeedPolicy.MAX_URL_LINE_CHARS} 個字元・總計 ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS} 個字元）。儲存後將覆寫目前的登錄內容，此頁面可以關閉了。</p>
            <textarea name="urls" rows="8" cols="60">${escapeHtml(prefill)}</textarea>
            <p><button type="submit">儲存</button></p>
            </form>
            <h2>目的地聊天設定</h2>
            <p>目前的目的地：<strong>${escapeHtml(currentDestLabel)}</strong>（未設定時為主聊天）。儲存通話目的地聊天的 ID 與名稱。ID 只會儲存在裝置內。</p>
            <form method="post" action="/save-dest">
            <input type="hidden" name="token" value="$tok">
            <p>名稱：<input name="dest_label" type="text" value="${escapeHtml(destLabelValue)}" maxlength="80" size="24"></p>
            <p>聊天 ID：<input name="dest_id" type="text" value="${escapeHtml(destIdValue)}" maxlength="160" size="36"></p>
            <p><button type="submit" name="action" value="save">儲存此目的地</button></p>
            $pickForm
            <p>為新的接待聊天核發 ID：名稱 <input name="gen_label" type="text" value="" maxlength="80" size="24">
            <button type="submit" name="action" value="generate">建立新 ID</button></p>
            <p><button type="submit" name="action" value="clear">將目的地切回主聊天</button></p>
            </form>
            <h2>待機背景照片</h2>
            <form method="post" action="/background" enctype="multipart/form-data">
            <input type="hidden" name="token" value="$tok">
            <p>新增照片（JPEG／PNG、僅限橫式、每張上限 10MB）。會依畫面比例裁切，縮小至最長邊 ${SlideshowPolicy.MAX_EDGE_PX}px，並僅儲存在裝置內（不儲存原始圖片）。</p>
            <p><input name="photo" type="file" accept="image/jpeg,image/png"></p>
            <p>裁切位置：
            <label><input type="radio" name="anchor" value="center" checked> 中央</label>
            <label><input type="radio" name="anchor" value="top"> 靠上</label>
            <label><input type="radio" name="anchor" value="bottom"> 靠下</label></p>
            <p><button type="submit">新增照片</button></p>
            </form>
            $intervalForm
            $photoSection
            <h2>相機與保全設定</h2>
            <p>前鏡頭畫質可分別為一般拍攝・遠端拍攝・保全模式連拍選擇。容量僅供參考。</p>
            $cameraQualityForm
            <h2>夜間模式自動切換</h2>
            $nightForm
            <h2>偵測記錄</h2>
            <p>喚醒詞偵測與通話的開始・結束會持續記錄在裝置內（上限 512KB，超出部分將由舊到新刪除）。</p>
            <p><a href="/detection-log">下載偵測記錄（文字檔）</a></p>
            """.trimIndent(),
        )
    }

    private fun pinPage(error: String?): String = buildPage(
        "Web 設定頁面",
        """
        ${error?.let { "<p class=\"err\">${escapeHtml(it)}</p>" } ?: ""}
        <form method="post" action="/auth">
        <input type="hidden" name="token" value="${escapeHtml(session.formToken)}">
        <p>請輸入裝置畫面上顯示的 6 位數 PIN。</p>
        <p><input name="pin" type="text" inputmode="numeric" autocomplete="off" size="8" maxlength="6"></p>
        <p><button type="submit">下一步</button></p>
        </form>
        """.trimIndent(),
    )

    private fun noticePage(title: String, body: String): String =
        buildPage(title, "<p>${escapeHtml(body)}</p>")

    private fun buildPage(title: String, bodyHtml: String): String = """
        <!DOCTYPE html>
        <html lang="zh-Hant">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>${escapeHtml(title)}</title>
        <style>
        body { font-family: sans-serif; margin: 2em auto; max-width: 40em; padding: 0 1em; }
        textarea { width: 100%; box-sizing: border-box; }
        .err { color: #b00020; font-weight: bold; }
        button { font-size: 1.1em; padding: 0.4em 1.2em; }
        input { font-size: 1.2em; }
        </style>
        </head>
        <body>
        <h1>${escapeHtml(title)}</h1>
        $bodyHtml
        </body>
        </html>
    """.trimIndent()

    private fun page(status: Int, reason: String, html: String): WebHttpResponse =
        WebHttpResponse(status, reason, html)

    private fun intervalLabel(sec: Int): String = when {
        sec < 60 -> "${sec}秒"
        sec % 60 == 0 -> "${sec / 60}分鐘"
        else -> "${sec}秒"
    }
}

/** The response head (status line + headers) for one response.
 *  Every response carries the same security headers: scripts
 *  and framing are forbidden, MIME sniffing is off, and nothing
 *  is cached. */
internal fun webResponseHead(
    status: Int,
    reason: String,
    bodyBytes: Int,
    contentType: String = "text/html; charset=utf-8",
    contentDisposition: String? = null,
): String = buildString {
    append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
    append("Content-Type: ").append(contentType).append("\r\n")
    if (contentDisposition != null) {
        append("Content-Disposition: ").append(contentDisposition).append("\r\n")
    }
    append("Content-Length: ").append(bodyBytes).append("\r\n")
    append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; img-src data:; form-action 'self'; base-uri 'none'; frame-ancestors 'none'\r\n")
    append("X-Content-Type-Options: nosniff\r\n")
    append("X-Frame-Options: DENY\r\n")
    append("Referrer-Policy: no-referrer\r\n")
    append("Cache-Control: no-store\r\n")
    append("Connection: close\r\n")
    append("\r\n")
}

/**
 * The socket shell around WebSetupCore: listens on the fixed
 * port until the session closes (saved / expired / attempts /
 * stopped) and serves one connection at a time. Only LAN
 * (non-public) source addresses are accepted. [onClosed] runs
 * once, on the server thread, with the session's close reason.
 */
class WebSetupServer(
    private val core: WebSetupCore,
    private val port: Int = WebSetupPolicy.PORT,
    private val onClosed: (String) -> Unit,
) {
    @Volatile
    private var running = false
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    fun start() {
        if (thread != null) return
        running = true
        thread = Thread({ runLoop() }, "WebSetupServer").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }

    private fun runLoop() {
        var reason = "stopped"
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(port))
            ss.soTimeout = 500
            socket = ss
            try {
                while (running && !core.session.closed &&
                    System.currentTimeMillis() < core.expiresAtMs
                ) {
                    val client = try {
                        ss.accept()
                    } catch (e: SocketTimeoutException) {
                        continue
                    } catch (e: Exception) {
                        break
                    }
                    try {
                        handleClient(client)
                    } catch (e: Exception) {
                        // A broken client must not kill the session.
                    } finally {
                        try {
                            client.close()
                        } catch (_: Exception) {
                        }
                    }
                }
            } finally {
                try {
                    ss.close()
                } catch (_: Exception) {
                }
            }
            reason = core.session.closeReason.ifEmpty {
                if (System.currentTimeMillis() >= core.expiresAtMs) "expired" else "stopped"
            }
        } catch (e: Exception) {
            reason = "error"
        } finally {
            running = false
            socket = null
            onClosed(reason)
        }
    }

    private fun handleClient(client: java.net.Socket) {
        client.soTimeout = 10_000
        // LAN only: a public source address is never a legitimate
        // user of this page (the device sits behind the home NAT).
        val remote = client.inetAddress
        if (remote != null && isPublicInetAddress(remote)) return
        val input = client.getInputStream()
        val output = client.getOutputStream()
        val request = readRequest(input) ?: return
        val response = when {
            request.method == "GET" -> {
                // A value-filled link may carry destination
                // values in the query; they are only stashed for
                // the form's prefill (never applied directly).
                // The query is also passed as the form map: the
                // detection-log download reads its ?t= token
                // from it.
                if (request.query.isNotEmpty()) core.noteLinkPrefill(request.query)
                core.handle(request.method, request.path, request.query)
            }
            request.method == "POST" && request.path == "/background" ->
                core.handleUpload(request.contentType, request.bodyBytes)
            request.method == "POST" -> core.handle(
                request.method,
                request.path,
                parseFormUrlEncoded(request.bodyText),
                parseFormMultiUrlEncoded(request.bodyText),
            )
            else -> core.handle(request.method, request.path, emptyMap())
        }
        writeResponse(output, response)
    }

    private data class RawRequest(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val contentType: String?,
        val bodyBytes: ByteArray,
    ) {
        val bodyText: String get() = bodyBytes.toString(Charsets.UTF_8)
    }

    private fun readRequest(input: InputStream): RawRequest? {
        // Read the header block byte by byte up to CRLFCRLF.
        val header = ArrayList<Byte>()
        var matched = 0
        val terminator = byteArrayOf(13, 10, 13, 10)
        while (header.size < WebSetupPolicy.MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            header.add(b.toByte())
            matched = if (b.toByte() == terminator[matched]) matched + 1 else 0
            if (matched == 4) break
        }
        if (matched != 4) return null
        val headerText = header.toByteArray().toString(Charsets.US_ASCII)
        val lines = headerText.split("\r\n")
        val requestParts = lines[0].split(' ')
        if (requestParts.size < 2) return null
        val method = requestParts[0].uppercase()
        val target = requestParts[1]
        val path = target.substringBefore('?')
        val query = if (target.contains('?')) {
            parseFormUrlEncoded(target.substringAfter('?'))
        } else {
            emptyMap()
        }
        var contentLength = 0
        var contentType: String? = null
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            when {
                name.equals("Content-Length", ignoreCase = true) ->
                    contentLength = value.toIntOrNull() ?: 0
                name.equals("Content-Type", ignoreCase = true) ->
                    contentType = value
            }
        }
        // The photo upload route gets the photo-sized cap; every
        // other route keeps the small form cap.
        val cap = if (method == "POST" && path == "/background") {
            WebSetupPolicy.MAX_PHOTO_REQUEST_BYTES
        } else {
            WebSetupPolicy.MAX_REQUEST_BYTES
        }
        if (contentLength < 0 || contentLength > cap) return null
        val bodyBytes = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = input.read(bodyBytes, read, contentLength - read)
            if (n < 0) return null
            read += n
        }
        return RawRequest(method, path, query, contentType, bodyBytes)
    }

    private fun writeResponse(output: OutputStream, response: WebHttpResponse) {
        val body = response.html.toByteArray(Charsets.UTF_8)
        output.write(
            webResponseHead(
                response.status, response.reason, body.size,
                contentType = response.contentType,
                contentDisposition = response.contentDisposition,
            ).toByteArray(Charsets.US_ASCII),
        )
        output.write(body)
        output.flush()
    }
}
