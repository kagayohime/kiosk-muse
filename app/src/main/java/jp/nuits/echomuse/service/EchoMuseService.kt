package jp.nuits.echomuse.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioRecord
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.CalendarContract
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import android.view.Surface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import jp.nuits.echomuse.L10n
import jp.nuits.echomuse.audio.AndroidMic24kCapture
import jp.nuits.echomuse.board.ActiveWarnings
import jp.nuits.echomuse.board.AnniversarySnapshot
import jp.nuits.echomuse.board.AnniversaryUrls
import jp.nuits.echomuse.board.AreaMaster
import jp.nuits.echomuse.board.BOARD_STALE_MS
import jp.nuits.echomuse.board.BoardRegion
import jp.nuits.echomuse.board.BoardSnapshot
import jp.nuits.echomuse.board.BoardUrls
import jp.nuits.echomuse.board.CalEvent
import jp.nuits.echomuse.board.CalendarFetchStatus
import jp.nuits.echomuse.board.CalendarSource
import jp.nuits.echomuse.board.DeviceCalendarStatus
import jp.nuits.echomuse.board.ChatDestination
import jp.nuits.echomuse.board.CropAnchor
import jp.nuits.echomuse.board.DestinationPolicy
import jp.nuits.echomuse.board.DetectionLogPolicy
import jp.nuits.echomuse.board.FalseAcceptPolicy
import jp.nuits.echomuse.board.IcsFeedPolicy
import jp.nuits.echomuse.board.IcsUrlsValidation
import jp.nuits.echomuse.board.SlideAddResult
import jp.nuits.echomuse.board.SlideEntry
import jp.nuits.echomuse.board.SlideTransition
import jp.nuits.echomuse.board.SlideshowManifest
import jp.nuits.echomuse.board.SlideshowPolicy
import jp.nuits.echomuse.board.checkIcsUrl
import jp.nuits.echomuse.board.isPublicInetAddress
import jp.nuits.echomuse.board.validateCalendarUrlsText
import jp.nuits.echomuse.board.RegionOption
import jp.nuits.echomuse.board.applyBoardStaleness
import jp.nuits.echomuse.board.boardHttpGet
import jp.nuits.echomuse.board.buildPrecipText
import jp.nuits.echomuse.board.infoIntervalMs
import jp.nuits.echomuse.board.intlCityByPrefCode
import jp.nuits.echomuse.board.intlCityOptions
import jp.nuits.echomuse.board.parseOpenMeteoDaily
import jp.nuits.echomuse.board.parseActiveWarnings
import jp.nuits.echomuse.board.parseAnniversaryApiBody
import jp.nuits.echomuse.board.parseAmedasDayExtremes
import jp.nuits.echomuse.board.parseAmedasStationCode
import jp.nuits.echomuse.board.parseCurrentTemp
import jp.nuits.echomuse.board.mergeCalendarEvents
import jp.nuits.echomuse.board.parseIcsEvents
import jp.nuits.echomuse.board.parseAreaMaster
import jp.nuits.echomuse.board.parseForecastAreas
import jp.nuits.echomuse.board.parseGeocode
import jp.nuits.echomuse.board.parseTempPoint
import jp.nuits.echomuse.board.parseWarningCityCodes
import jp.nuits.echomuse.board.parseWeeklyForecast
import jp.nuits.echomuse.board.useAmedasActuals
import jp.nuits.echomuse.BuildConfig
import jp.nuits.echomuse.camera.CameraController
import jp.nuits.echomuse.camera.PhotoQuality
import jp.nuits.muse.protocol.sendImage
import jp.nuits.echomuse.audio.EarconPlayer
import jp.nuits.muse.audio.AndroidPcm24kTrack
import jp.nuits.muse.audio.AndroidSoundPlayer
import jp.nuits.muse.audio.SoundPlayer
import jp.nuits.muse.audio.soundPlayCommand
import jp.nuits.muse.ble.AndroidBlePairingServer
import jp.nuits.muse.protocol.AuthRejectionGate
import jp.nuits.muse.protocol.AvatarAssets
import jp.nuits.muse.protocol.AvatarSync
import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.DeviceDescription
import jp.nuits.muse.protocol.GadgetIdentity
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.LinkOutcome
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.MuseApi
import jp.nuits.muse.protocol.MuseVmEntry
import jp.nuits.muse.protocol.NoiseHeader
import jp.nuits.muse.protocol.Parameter
import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.SavedPairing
import jp.nuits.muse.protocol.ServerHosts
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.protocol.VoicePcmSource
import jp.nuits.muse.rtc.RealtimeVideoCall
import jp.nuits.muse.rtc.VideoCallEvent
import jp.nuits.muse.video.AndroidH264SurfaceDecoder
import jp.nuits.echomuse.ui.MainActivity
import jp.nuits.muse.wakeword.PreRollFrameBuffer
import jp.nuits.muse.wakeword.WakeSensitivity
import jp.nuits.echomuse.web.CameraSettingsView
import jp.nuits.echomuse.web.NightSettingsView
import jp.nuits.echomuse.web.DestinationView
import jp.nuits.echomuse.web.SlideshowView
import jp.nuits.echomuse.web.WebSetupCore
import jp.nuits.echomuse.web.WebSetupPolicy
import jp.nuits.echomuse.web.WebSetupServer
import jp.nuits.echomuse.web.WebSetupSession
import jp.nuits.echomuse.web.pickLanIpv4
import jp.nuits.muse.wakeword.WakeWordDetector
import jp.nuits.echomuse.wakeword.YebaoKwsDetector
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class ScreenStage {
    SETUP,
    STANDBY,
    CALL,
}

enum class CallPhase {
    IDLE,
    CONNECTING,
    WAKING_VM,
    LISTENING,
    THINKING,
    SPEAKING,
}

enum class ErrorSeverity {
    NONE,
    NETWORK_WARNING,
    AUTH_REQUIRED,
}

/** Which wake-word engine listens on standby. HEY_MUSE is the
 *  built-in native model; YEBAO is the sherpa-onnx KWS custom
 *  keyword (夜寶). Only one runs at a time (battery + no double
 *  trigger). */
enum class WakeEngine {
    HEY_MUSE,
    YEBAO,
}

/** Who owns the microphone for wake listening: this app or the
 *  companion helper app. The non-owner stops recording so the
 *  two never fight over AudioRecord. */
enum class MicOwner {
    KIOSK,
    HELPER,
}

data class EchoMuseUiState(
    val initialized: Boolean = false,
    val hasMicPermission: Boolean = false,
    val bleName: String = "MuseGadget------",
    val nodeId: String = "gadget-------",
    val hasSdkToken: Boolean = false,
    val sdkTokenFingerprint: String = "未設定",
    val sdkTokenMasked: String = "",
    val isPaired: Boolean = false,
    val pairedOwnerKey: String = "",
    val pairedUsername: String = "",
    val museName: String = "Muse",
    val linkConnected: Boolean = false,
    val linkStatusText: String = L10n.t("尚未配對", "未ペアリング", "Not paired"),
    val pairingWindowOpen: Boolean = false,
    val pairingRemainingSec: Int = 0,
    val pairingStatusText: String = "",
    val wakeWordEnabled: Boolean = true,
    /** Screen-off wake (default OFF): when on, phone mode keeps
     *  detecting while the activity is backgrounded / screen off.
     *  The foreground service must first be started while the app
     *  is visible (Android 14 microphone FGS rule). */
    val screenOffWakeEnabled: Boolean = false,
    val wakeEngine: WakeEngine = WakeEngine.HEY_MUSE,
    val micOwner: MicOwner = MicOwner.KIOSK,
    val wakeSensitivity: WakeSensitivity = WakeSensitivity.DEFAULT,
    val wakeListeningActive: Boolean = false,
    val hardwareMicMuted: Boolean = false,
    val softwareMicMuted: Boolean = false,
    val micRms: Int = 0,
    val lastWakeScore: Float = 0f,
    val callPhase: CallPhase = CallPhase.IDLE,
    val transcriptText: String = "",
    val hangupSeconds: Int = 0,
    /** Window (seconds) the countdown frame sweeps over: the
     *  smaller of the frame lead setting and the effective
     *  silence limit, so the sweep starts full. 0 = no frame. */
    val hangupWindowSec: Int = 0,
    /** Exact silence-hangup deadline (elapsedRealtime) while the
     *  countdown is published, else 0. The frame sweep derives
     *  its fraction from this fixed deadline instead of
     *  reconstructing an end from the rounded-up whole seconds,
     *  which made the sweep shrink and grow as the rounding
     *  phase drifted between updates. */
    val hangupDeadlineElapsedMs: Long = 0L,
    val sessionLimitSec: Int = 300,
    /** Silence auto-hangup seconds (settings slider); 0 = never. */
    val silenceTimeoutSec: Int = 15,
    /** Countdown frame lead: show the frame from this many
     *  seconds before the silence hangup; 0 = never show it. */
    val countdownFrameLeadSec: Int = 5,
    /** Countdown frame stroke width in dp. */
    val countdownFrameWidthDp: Int = 9,
    /** Countdown frame color (ARGB). */
    val countdownFrameColor: Int = 0xFFFFD38A.toInt(),
    val callEndsAtElapsedMs: Long = 0L,
    val pinnedNotice: String = "",
    val nightDimEnabled: Boolean = false,
    /** layout33: night-mode auto schedule. When enabled, night
     *  dim turns on at [nightStartMin] and off at [nightEndMin]
     *  (minutes of day; the window may wrap past midnight). A
     *  manual toggle wins until the next schedule edge. */
    val nightScheduleEnabled: Boolean = false,
    val nightStartMin: Int = 23 * 60,
    val nightEndMin: Int = 7 * 60,
    /** layout25: front-camera "Muse見て" toggle (top-left
     *  button). Default OFF and persisted; while off the camera
     *  is never opened and camera commands are refused with an
     *  on-screen note. */
    val cameraEnabled: Boolean = false,
    /** layout25: camera preview overlay is up (stage 1 of the
     *  two-stage capture; the shutter is a second request). */
    val cameraPreviewActive: Boolean = false,
    /** layout25: transient camera status line (撮るよ / 撮影中 /
     *  送信中 / 完了 / 失敗 / オフ案内) shown as a banner over
     *  standby and call screens. Empty = hidden. */
    val cameraStatusText: String = "",
    /** layout28: quality step for the normal camera.snapshot
     *  photo. Default MAX (the layout25 behaviour). */
    val photoQuality: PhotoQuality = PhotoQuality.MAX,
    /** layout28/29: quality / burst settings for remote
     *  capture (camera.remote, "take a photo from my main
     *  phone"), independent of the normal snapshot and the
     *  security burst. */
    val remotePhotoQuality: PhotoQuality = PhotoQuality.HIGH,
    val remoteBurstCount: Int = 5,
    /** Burst interval in tenths of a second (20 = 2.0s). */
    val remoteBurstIntervalTenths: Int = 20,
    /** layout28: quality / burst settings for security-mode
     *  motion bursts, independent of the other two. Default
     *  MEDIUM (roughly 200-400 KB per frame), 5 shots, 2.0s
     *  apart. */
    val burstPhotoQuality: PhotoQuality = PhotoQuality.MEDIUM,
    val burstCount: Int = 5,
    val burstIntervalTenths: Int = 20,
    /** layout28 security mode: minutes to wait after starting
     *  before motion detection arms (0 = immediately). */
    val securityStartDelayMin: Int = 5,
    /** layout28: spoken alarm while a security burst is being
     *  captured/sent. Off = silent burst only (pet watching). */
    val securityAlarmEnabled: Boolean = true,
    /** layout28: motion sensitivity 1 (least) .. 10 (most). */
    val securitySensitivity: Int = 5,
    /** layout28: seconds after a burst during which new
     *  motion is ignored. */
    val securityCooldownSec: Int = 60,
    /** layout28: max security photos sent per calendar day. */
    val securityDailyLimit: Int = 100,
    /** layout28: security mode is waiting to arm or watching.
     *  Drives the top-right shield button and the banner. */
    val securityActive: Boolean = false,
    /** layout28: persistent security banner line while active
     *  (開始まであと… / 監視中 / 送信中). Empty = inactive. */
    val securityStatusText: String = "",
    /** layout29: remote-operation banner (遠隔でカメラを
     *  オンにしました / 遠隔撮影中 i/N). Takes precedence
     *  over the security and camera banners so a remote
     *  action is always visible on the device screen.
     *  Empty = hidden. */
    val remoteStatusText: String = "",
    /** layout34: speak the destination chat's reply to a
     *  normal camera.snapshot photo aloud on the device
     *  (speech.say). Default ON; security-burst and
     *  remote-capture replies are never spoken. */
    val photoReplySpeechEnabled: Boolean = true,
    /** UI language: Traditional Chinese (default) / Japanese / English. */
    val uiLang: L10n.Lang = L10n.Lang.ZH,
    /** layout34: banner while a photo reply is being read
     *  aloud (🔊 …読み上げ中). Empty = hidden. Outranks the
     *  other banners so the speaking state is always
     *  visible during the call. */
    val speechStatusText: String = "",
    val kioskEnabled: Boolean = true,
    val wakeDiagLogEnabled: Boolean = true,
    val boardEnabled: Boolean = true,
    /** Selected board region; null = not selected (board stays empty). */
    val boardRegion: BoardRegion? = null,
    val boardPrefOptions: List<RegionOption> = emptyList(),
    val boardAreaOptions: List<RegionOption> = emptyList(),
    val boardCityOptions: List<RegionOption> = emptyList(),
    val board: BoardSnapshot = BoardSnapshot(),
    /** "What day is today" lines (Wikipedia anniversaries /
     *  annual events for the snapshot's date). Not region-bound:
     *  the same list applies everywhere in Japan. The UI shows
     *  the items only while the snapshot's date is today. */
    val anniversaries: AnniversarySnapshot = AnniversarySnapshot(),
    /** Destination chat for voice calls: the label to show on
     *  the standby screen (メイン while unset — the main chat,
     *  as always). The chat ID itself never enters the UI state;
     *  it stays in the runtime's preferences only, exactly like
     *  the ICS addresses. */
    val destLabel: String = DestinationPolicy.mainLabel(),
    /** How many destination entries are saved (settings row). */
    val destEntryCount: Int = 0,
    /** Standby background slideshow: stored photo count. Zero
     *  means no background photos — the standby looks exactly
     *  as it did before the feature. */
    val slideshowCount: Int = 0,
    /** Bumped on every slideshow change so the UI reloads. */
    val slideshowVersion: Int = 0,
    /** Index of the pinned slideshow photo, or -1 while the
     *  show rotates (or no photos are stored). */
    val slideshowPinnedIndex: Int = -1,
    /** Transition pattern between slideshow photos. */
    val slideshowTransition: SlideTransition = SlideTransition.CROSSFADE,
    /** Seconds each slideshow photo stays (web setup page). */
    val slideshowIntervalSec: Int = SlideshowPolicy.DEFAULT_INTERVAL_SEC,
    /** Call caption text scale in percent (settings row). */
    val captionScalePercent: Int = 100,
    /** True when at least one calendar ICS address is configured. */
    val calendarIcsSet: Boolean = false,
    /** Which source(s) feed the calendar card: ICS feeds, the
     *  device's synced calendars, or both merged. */
    val calendarSource: CalendarSource = CalendarSource.ICS,
    /** Read state of the device's synced calendars (settings row;
     *  also drives the card message when it is the only source). */
    val deviceCalendarStatus: DeviceCalendarStatus = DeviceCalendarStatus.UNKNOWN,
    /** Events from the selected source(s), merged and de-duplicated
     *  (display window: today and tomorrow). Cleared when
     *  unconfigured, and when the fetch state turns FAILED (never
     *  succeeded, or the last success is over BOARD_STALE_MS old)
     *  so stale events are never shown next to the 取得失敗 row. */
    val calendarEvents: List<CalEvent> = emptyList(),
    /** Fetch state of the selected source(s); drives the card's
     *  display (hidden when NOT_CONFIGURED or PENDING, 取得失敗 or
     *  [calendarMessage] when FAILED, 今日の予定無し or the events
     *  when OK). PENDING lasts only until the first refresh after
     *  start or a settings change resolves to OK or FAILED. */
    val calendarFetchStatus: CalendarFetchStatus = CalendarFetchStatus.NOT_CONFIGURED,
    /** Explanatory card row for a FAILED state that is not a plain
     *  fetch failure (device permission missing / no calendar). */
    val calendarMessage: String? = null,
    /** Phone mode (set by MainActivity on portrait phones): the
     *  foreground gate below applies and kiosk pinning is skipped. */
    val phoneMode: Boolean = false,
    /** Whether MainActivity is currently in the foreground. Only
     *  gates wake-word detection in phone mode. */
    val appForeground: Boolean = true,
    /** Wake-word detection suspended via the adb admin broadcast
     *  (ACTION_PAUSE_WAKE). In-memory only; not persisted. */
    val wakeAdminSuspended: Boolean = false,
    /** Web setup page session (see WebSetupServer): active only
     *  while the settings screen's Web設定ページ is open. The PIN
     *  is shown only on that screen — never on the standby — and
     *  is never logged. */
    val webSetupActive: Boolean = false,
    val webSetupPin: String = "",
    val webSetupUrl: String = "",
    /** The detection-log download URL for the running web
     *  setup session, carrying the session's one-purpose
     *  download token. The settings screen shows it as a QR
     *  code only — the URL itself (and its token) is never
     *  printed as text or logged. Empty while no session. */
    val webSetupLogUrl: String = "",
    val webSetupRemainingSec: Int = 0,
    /** Last web setup outcome for the settings row / setup screen
     *  (保存されました etc.); empty while nothing has happened. */
    val webSetupStatusText: String = "",
    /** The 音声/映像 setting: the call path for the main chat.
     *  A call with a destination side chat selected ignores it
     *  and always takes the video path (see callUsesVideo). */
    val videoCallEnabled: Boolean = false,
    /** The transport the current call actually uses, decided
     *  once at call start by DestinationPolicy.useVideoCall and
     *  reset when the call ends. The call screen renders from
     *  this, not from the setting, so a destination call in
     *  "audio" setting still shows as a video call. */
    val callUsesVideo: Boolean = false,
    val avatarAssets: AvatarAssets = AvatarAssets(),
    val liveVideoActive: Boolean = false,
    val liveVideoWidth: Int = 0,
    val liveVideoHeight: Int = 0,
    val videoTransport: String = "",
    val errorSeverity: ErrorSeverity = ErrorSeverity.NONE,
    val errorMessage: String = "",
    val setupOverrideStep: Int? = null, // null = automatic, 1 = Token step, 2 = BLE Pairing step
    val postHangupGuardUntilElapsedMs: Long = 0L,
) {
    val effectiveStage: ScreenStage
        get() = when {
            callPhase != CallPhase.IDLE -> ScreenStage.CALL
            setupOverrideStep != null -> ScreenStage.SETUP
            !hasSdkToken || !isPaired -> ScreenStage.SETUP
            else -> ScreenStage.STANDBY
        }

    val effectiveSetupStep: Int
        get() = setupOverrideStep ?: if (!hasSdkToken) 1 else if (!isPaired) 2 else 3
}

@SuppressLint("StaticFieldLeak")
object EchoMuseRuntime {
    private const val TAG = "EchoMuse"
    private val runtimeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled background coroutine exception", throwable)
        // layout35: also leave a CRASH line in the detection
        // log; background-loop failures after an update used
        // to vanish into logcat only, so the settings log
        // viewer showed nothing for a post-update crash.
        recordCrash("background", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + runtimeExceptionHandler)
    private val _state = MutableStateFlow(EchoMuseUiState())
    val state: StateFlow<EchoMuseUiState> = _state.asStateFlow()

    private var appContext: Context? = null
    private var store: GadgetStateStore? = null
    private var storeDir: File? = null
    private val soundPlayerLock = Any()
    private var soundPlayer: SoundPlayer? = null
    internal var soundPlayerFactory: () -> SoundPlayer = ::AndroidSoundPlayer
    private var bleServer: AndroidBlePairingServer? = null
    private var pairingCountdownJob: Job? = null
    private var webSetupServer: WebSetupServer? = null
    private var webSetupCountdownJob: Job? = null

    /** AMeDAS actuals (today's column after 17:00): the resolved
     *  station for the region's temperature point, the last try
     *  time (10-minute throttle), and the finished 3-hour blocks
     *  of the current day, cached in memory. */
    private var amedasStationCode: String? = null
    private var amedasStationPointName: String = ""
    @Volatile
    private var amedasLastTryMs: Long = 0L
    private val amedasBlockCache = HashMap<String, String>()
    private var amedasBlockCacheDate: LocalDate? = null
    private val nextControlSessionSeq = AtomicLong(0L)
    private data class OwnedControlSession(
        val ownerKey: String,
        val session: LinkSession,
        val seq: Long,
    )

    private fun GadgetStateStore.matchesPairing(pairingId: String): Boolean =
        loadPairing()?.pairingId == pairingId

    private fun obtainSoundPlayer(): SoundPlayer = synchronized(soundPlayerLock) {
        val current = soundPlayer
        if (current != null && current.state != SoundPlayer.State.CLOSED) {
            current
        } else {
            soundPlayerFactory().also { soundPlayer = it }
        }
    }

    internal val runtimeSoundPlayer: SoundPlayer = object : SoundPlayer {
        override val state: SoundPlayer.State
            get() = synchronized(soundPlayerLock) {
                soundPlayer?.state?.takeIf { it != SoundPlayer.State.CLOSED } ?: SoundPlayer.State.IDLE
            }

        override suspend fun play(mp3: ByteArray, limitMs: Int): Int =
            obtainSoundPlayer().play(mp3, limitMs)
    }

    internal fun closeSoundPlayer() {
        val current = synchronized(soundPlayerLock) {
            soundPlayer.also { soundPlayer = null }
        }
        try {
            (current as? Closeable)?.close()
        } catch (_: Exception) {
        }
    }

    private var linkLoopJob: Job? = null
    private var linkStopDeferred: CompletableDeferred<Unit>? = null
    private val activeControlLink = AtomicReference<OwnedControlSession?>(null)
    @Volatile
    private var activeLinkOwnerKey: String = ""
    @Volatile
    private var avatarSyncOwnerKey: String = ""
    private var tokenRotateJob: Job? = null
    private var audioLoopJob: Job? = null
    private var diagWatchJob: Job? = null
    private var boardJob: Job? = null
    private var boardRefreshJob: Job? = null
    private var calendarRefreshJob: Job? = null
    @Volatile
    private var calendarLastTryMs: Long = 0L
    @Volatile
    private var calendarLastOkMs: Long = 0L
    /** Per-source calendar results; publishCalendarState merges
     *  the selected ones into the UI state. */
    @Volatile
    private var icsEventsCache: List<CalEvent> = emptyList()
    @Volatile
    private var icsStatusCache: CalendarFetchStatus = CalendarFetchStatus.NOT_CONFIGURED
    @Volatile
    private var deviceEventsCache: List<CalEvent> = emptyList()
    @Volatile
    private var deviceStatusCache: DeviceCalendarStatus = DeviceCalendarStatus.UNKNOWN

    /** Warning result currently published on the board (mirrors the
     *  warning fields of the state snapshot) and the differing raw
     *  result seen once, awaiting a confirming second sighting
     *  (hysteresis against band flapping). */
    private var publishedWarnings: ActiveWarnings = ActiveWarnings()
    private var pendingWarningSig: String? = null
    @Volatile
    private var areaMasterCache: AreaMaster? = null
    @Volatile
    private var lastRegionOptionsLog: String? = null

    private val callLock = Any()
    private var nextCallGen: Long = 0L
    @Volatile
    private var activeCallGen: Long = 0L
    @Volatile
    private var activeCallOwnerKey: String = ""
    private var activeCallJob: Job? = null
    private var activeCallTrack: AndroidPcm24kTrack? = null

    // ---- Detection event log (see DetectionLogPolicy) ----
    // The wall-clock start of the call the log is waiting to
    // see end, and the false-accept probe of a wake-started
    // call. Both are in-memory only: a call that spans a
    // process death simply never gets its CALL_END line.
    private val detectionLogLock = Any()
    @Volatile
    private var callLogStartMs: Long = 0L
    /** Set by the false-accept watchdog just before it hangs
     *  up, so the CALL_END line can carry the call's loudest
     *  mic input. Consumed (and cleared) by recordCallEnd. */
    @Volatile
    private var callEndMaxRms: Int? = null
    @Volatile
    private var falseAcceptProbe: FalseAcceptPolicy.Probe? = null
    @Volatile
    private var falseAcceptProbeGen: Long = 0L
    /** App-owned silence policy inputs (see the watchdog in
     *  startVoiceCall): last mic voice-level frame and last
     *  busy (Muse speaking/thinking) moment, elapsedRealtime. */
    @Volatile
    private var lastCallVoiceMs: Long = 0L
    /** Consecutive voice-level mic frames (40ms each); silence
     *  resets only on sustained voice, not a single click. */
    @Volatile
    private var callVoiceFrameStreak: Int = 0
    @Volatile
    private var lastCallBusyMs: Long = 0L
    /** When the server reported the user started speaking
     *  (elapsedRealtime), or 0. While set, the silence watchdog
     *  treats the user as still talking, so a long utterance
     *  does not run the countdown down mid-speech. Cleared when
     *  the phase leaves LISTENING (turn submitted / Muse busy)
     *  or after a cap, in case no turn ever follows. */
    @Volatile
    private var userSpeechStartedMs: Long = 0L
    @Volatile
    private var lastReplyWasQuestion: Boolean = false

    private data class PendingEndCall(
        val ownerKey: String,
        val callId: String,
        val bodyBytes: ByteArray,
        val createdAtElapsedMs: Long,
        var attempts: Int = 0,
    )
    private val pendingEndCallsLock = Any()
    private val pendingEndCalls = ArrayDeque<PendingEndCall>()
    private val endCallFlushMutex = Mutex()

    private data class CachedVmTarget(
        val ownerKey: String,
        val vmId: String,
        val vmAuthToken: String,
        val noiseHost: String,
        val apiRoot: String,
        val cachedAtElapsedMs: Long,
    )

    private class PrewarmedVoiceLink(
        val target: CachedVmTarget,
        val session: LinkSession,
        val stopSignal: CompletableDeferred<Unit>,
        val job: Job,
        val createdAtElapsedMs: Long,
    )

    private const val VM_CACHE_MAX_AGE_MS = 25 * 60_000L
    private const val PREWARM_MAX_AGE_MS = 25 * 60_000L
    private const val POST_HANGUP_GUARD_MS = 1_000L
    private const val WAKE_CHIME_MUTE_MS = 340L
    private const val READY_CHIME_MUTE_MS = 190L
    private const val PENDING_END_CALL_TTL_MS = 10 * 60_000L
    private const val AVATAR_SYNC_INTERVAL_MS = 10_000L
    private const val CALL_AVATAR_SYNC_INTERVAL_MS = 2_000L

    private val prewarmLock = Any()
    @Volatile
    private var cachedVmTarget: CachedVmTarget? = null
    private var prewarmedVoiceLink: PrewarmedVoiceLink? = null
    private var prewarmLauncherJob: Job? = null

    @Volatile
    private var currentVoiceCall: RealtimeVoiceCall? = null
    @Volatile
    private var currentVideoCall: RealtimeVideoCall? = null
    private var avatarSyncJob: Job? = null
    private var avatarSyncLoopJob: Job? = null
    private val h264Decoder = AndroidH264SurfaceDecoder(
        onFirstFrameRendered = { w, h ->
            Log.i(TAG, "First live H.264 character frame rendered (${w}x${h})")
            _state.update { s ->
                if (isCallActive && s.callPhase != CallPhase.IDLE) {
                    s.copy(liveVideoActive = true, liveVideoWidth = w, liveVideoHeight = h)
                } else s
            }
        },
        onVideoSizeChanged = { w, h ->
            _state.update { s ->
                if (isCallActive && s.callPhase != CallPhase.IDLE) {
                    s.copy(liveVideoWidth = w, liveVideoHeight = h)
                } else s
            }
        },
    )
    private val preRollBuffer = PreRollFrameBuffer()
    private val detectorResetRequested = AtomicBoolean(false)

    private val isCallActive: Boolean
        get() = activeCallGen != 0L

    private fun isCallGenActive(gen: Long): Boolean =
        gen != 0L && activeCallGen == gen

    private const val DEVICE_GUIDE_MD = """# Amazon Echo Show 5 (2nd Gen)

Bedside/desk smart display running Kiosk Muse on LineageOS 18.1, 960x480 touchscreen, dual mics, speaker.

- Voice: hands-free realtime conversation, live captions, Hey Muse wake word.
- `echomuse.health`: sdk_version, uptime, memory, wake-word status. `display.card`: pin/clear a short note on the standby screen. `sound.play`: play an MP3 from this VM (max 512 KiB, 30s).
- Camera "look at this" (only when user wants to show something: 「見て」「これ見て」「撮って」「これ何？」/「看一下」「拍一下」「這是什麼？」): `camera.preview` to frame it, then on 「撮って」/「拍一下」 again `camera.snapshot` (pass question as `message`); photo posts to destination chat. 「やめて」/「取消」=`camera.cancel`. Never open camera uninvited.
- Photo reply voice (照片回覆): reply to a `camera.snapshot` photo goes to destination chat, but this device's voice call cannot see it. So ALSO speak it on device in YOUR OWN Muse voice: check `camera.status` photo_reply_speech_enabled is ON (OFF = do not play), synthesize a Traditional Chinese (Taiwan) MP3 with your TTS at standard speed 100, in your own speaking voice (default; do NOT specify another voice such as Aria), play via `sound.play` (MP3, <=512KiB, <=30s; long reply = short spoken summary, details in chat). Only if synthesis/playback fails, fall back to `speech.say` (device TTS). Normal snapshots only: NEVER speak replies to security-burst (防犯連拍) or `camera.remote` (遠端拍攝) photos.
- Photo search (Google Lens 風): when asked 「調べて」/「查一下」about a snapshot, do not stop at describing it. If product name/model/text is identifiable, web-search or shopping-search it; put price/links/sources in chat with links, speak only a short result. If unidentifiable, say so.
- Security (防犯): 「防犯モードにして」「行ってきます」/「開啟防犯模式」「我出門了」=`security.start` (optional `wait_minutes`); motion sends burst photos to destination chat; watch continues after call ends. 「ただいま」「防犯切って」/「我回來了」=`security.stop`. Works remotely too.
- Remote capture (遠端拍攝): 「部屋の写真送って」/「傳房間照片」from main phone/away = `camera.remote` (silent burst, remote settings; optional `message`/`count`/`interval_seconds`), security on or off. Claim success only after photos arrive.
- Camera-off flow: if preview/snapshot/remote/security.start fails `camera_off`, do NOT silently give up or enable. Ask in Traditional Chinese 「鏡頭現在是關的，要幫你打開嗎？」, wait for OK, then `camera.enable` and retry. User may also press the top-right camera button. Order: confirm -> enable -> execute.
- `camera.enable` / `camera.set_enabled` flip toggle remotely (banner + red button on device). `camera_permission` failure = user must tap camera button on device once first. Never enable without user intent.
- Status: 「キオスクのカメラどうなってる？」/「鏡頭怎樣？」-> `camera.status` first, answer from real values, do not guess.
- Remote settings: `camera.settings.update` with only changed fields (normal/remote/security_quality=最高/高/中/低, remote/security burst_count & interval_seconds, security_start_delay_minutes, security_alarm_enabled, security_sensitivity, security_cooldown_seconds, security_daily_limit). Confirm from returned values.
- Night mode (夜間模式): 「夜間モードにして/切って」/「開/關夜間模式」=`night.set` (enabled); auto on/off schedule = `night.schedule.update` (enabled, start_time/end_time "HH:MM"); 「夜間モードどうなってる？」/「夜間模式怎樣？」=`night.status` first.
- Mic (麥克風): 「マイクオン/オフにして」/「開/關麥克風」=`mic.set` (enabled); 「マイクどうなってる？」/「麥克風怎樣？」=`mic.status` first. Hardware mute cannot be released remotely."""

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        var firstInit = false
        synchronized(this) {
            if (appContext == null) {
                appContext = ctx
                val dir = File(ctx.filesDir, "musegadget")
                storeDir = dir
                store = GadgetStateStore(dir)
                firstInit = true
            }
        }
        installCrashHandler()
        // layout33: initialize() runs on the main thread from
        // both the activity and the foreground service; a disk
        // / prefs failure here used to crash the process on
        // every start. Guard each step and keep going so the
        // background loops still start.
        try {
            refreshStateFromDisk()
        } catch (e: Exception) {
            Log.e(TAG, "refreshStateFromDisk failed", e)
            recordCrash("init-refresh", e)
        }
        try {
            loadPersistedPrefs()
        } catch (e: Exception) {
            Log.e(TAG, "loadPersistedPrefs failed", e)
            recordCrash("init-prefs", e)
        }
        if (firstInit) {
            // Detection log marker: one line per process
            // start, so the log visibly stays alive even in a
            // stretch with no detections at all. Written after
            // the prefs load so it carries the restored
            // sensitivity.
            appendDetectionLog(
                DetectionLogPolicy.serviceStartLine(
                    System.currentTimeMillis(),
                    wakeSensitivityLabel(),
                ),
            )
        }
        try {
            ensureBackgroundLoops()
        } catch (e: Exception) {
            Log.e(TAG, "ensureBackgroundLoops failed", e)
            recordCrash("init-loops", e)
        }
    }

    // Small persisted UI preferences (session limit / wake sensitivity / kiosk),
    // stored in SharedPreferences so they survive process restarts without a rebuild.
    private const val PREFS_NAME = "echomuse_ui_prefs"
    private const val KEY_SESSION_LIMIT_SEC = "session_limit_sec"
    private const val KEY_WAKE_SENSITIVITY = "wake_sensitivity"
    private const val KEY_SCREEN_OFF_WAKE = "screen_off_wake_enabled"
    private const val KEY_WAKE_ENGINE = "wake_engine"
    private const val KEY_MIC_OWNER = "mic_owner"
    private const val KEY_KIOSK_ENABLED = "kiosk_enabled"
    private const val KEY_DIAG_LOG_ENABLED = "diag_log_enabled"
    private const val KEY_NIGHT_SCHEDULE_ENABLED = "night_schedule_enabled"
    private const val KEY_NIGHT_START_MIN = "night_start_min"
    private const val KEY_NIGHT_END_MIN = "night_end_min"
    private const val KEY_BOARD_ENABLED = "board_enabled"
    private const val KEY_BOARD_PREF_CODE = "board_pref_code"
    private const val KEY_BOARD_PREF_NAME = "board_pref_name"
    private const val KEY_BOARD_AREA_CODE = "board_area_code"
    private const val KEY_BOARD_AREA_NAME = "board_area_name"
    private const val KEY_BOARD_CITY_CODE = "board_city_code"
    private const val KEY_BOARD_CITY_NAME = "board_city_name"
    private const val KEY_BOARD_TEMP_CODE = "board_temp_code"
    private const val KEY_BOARD_TEMP_NAME = "board_temp_name"
    private const val KEY_BOARD_LAT = "board_lat"
    private const val KEY_BOARD_LON = "board_lon"
    private const val KEY_BOARD_GEO_CITY = "board_geo_city"
    private const val KEY_CALENDAR_ICS_URLS = "calendar_ics_urls"
    private const val KEY_CALENDAR_SOURCE = "calendar_source"
    private const val KEY_DESTINATION = "destination_chats"
    private const val KEY_SLIDESHOW_MANIFEST = "slideshow_manifest"
    private const val KEY_SLIDESHOW_TRANSITION = "slideshow_transition"
    private const val KEY_SLIDESHOW_INTERVAL_SEC = "slideshow_interval_sec"
    private const val KEY_CAPTION_SCALE_PERCENT = "caption_scale_percent"
    private const val KEY_SILENCE_TIMEOUT_SEC = "silence_timeout_sec"
    private const val KEY_COUNTDOWN_FRAME_LEAD_SEC = "countdown_frame_lead_sec"
    private const val KEY_COUNTDOWN_FRAME_WIDTH_DP = "countdown_frame_width_dp"
    private const val KEY_COUNTDOWN_FRAME_COLOR = "countdown_frame_color"
    private const val KEY_ANNIVERSARY_DATE = "anniversary_date"
    private const val KEY_CAMERA_ENABLED = "camera_enabled"
    private const val KEY_PHOTO_REPLY_SPEECH_ENABLED = "photo_reply_speech_enabled"
    private const val KEY_ENGLISH_UI = "english_ui" // legacy, migrated to KEY_UI_LANG
    private const val KEY_UI_LANG = "ui_lang"
    private const val KEY_CAMERA_PHOTO_QUALITY = "camera_photo_quality"
    private const val KEY_CAMERA_BURST_QUALITY = "camera_burst_photo_quality"
    private const val KEY_CAMERA_REMOTE_QUALITY = "camera_remote_photo_quality"
    private const val KEY_REMOTE_BURST_COUNT = "remote_burst_count"
    private const val KEY_REMOTE_BURST_INTERVAL_TENTHS = "remote_burst_interval_tenths"
    private const val KEY_BURST_COUNT = "security_burst_count"
    private const val KEY_BURST_INTERVAL_TENTHS = "security_burst_interval_tenths"
    private const val KEY_SECURITY_START_DELAY_MIN = "security_start_delay_min"
    private const val KEY_SECURITY_ALARM_ENABLED = "security_alarm_enabled"
    private const val KEY_SECURITY_SENSITIVITY = "security_sensitivity"
    private const val KEY_SECURITY_COOLDOWN_SEC = "security_cooldown_sec"
    private const val KEY_SECURITY_DAILY_LIMIT = "security_daily_limit"
    private const val KEY_SECURITY_SENT_DATE = "security_sent_date"
    private const val KEY_SECURITY_SENT_COUNT = "security_sent_count"
    // layout28 camera / security setting ranges (settings sliders).
    const val BURST_COUNT_MIN = 1
    const val BURST_COUNT_MAX = 20
    const val BURST_INTERVAL_MIN_TENTHS = 5
    const val BURST_INTERVAL_MAX_TENTHS = 100
    const val SECURITY_START_DELAY_MAX_MIN = 10
    const val SECURITY_SENSITIVITY_MIN = 1
    const val SECURITY_SENSITIVITY_MAX = 10
    const val SECURITY_COOLDOWN_MIN_SEC = 10
    const val SECURITY_COOLDOWN_MAX_SEC = 600
    const val SECURITY_DAILY_LIMIT_MIN = 10
    const val SECURITY_DAILY_LIMIT_MAX = 500
    private const val KEY_ANNIVERSARY_ITEMS = "anniversary_items"
    private const val KEY_ANNIVERSARY_LANG = "anniversary_lang"
    // Slider ranges (layout11). The old chip choices (caption
    // 70/85/100/115/130, silence 7/15/30/60/0) all fall inside
    // these ranges, so saved values carry over unchanged.
    const val CAPTION_SCALE_MIN_PERCENT = 50
    const val CAPTION_SCALE_MAX_PERCENT = 200
    const val SILENCE_TIMEOUT_MIN_SEC = 3
    const val SILENCE_TIMEOUT_MAX_SEC = 120
    const val COUNTDOWN_FRAME_LEAD_MAX_SEC = 30
    const val COUNTDOWN_FRAME_WIDTH_MIN_DP = 3
    const val COUNTDOWN_FRAME_WIDTH_MAX_DP = 24
    val COUNTDOWN_FRAME_COLORS = listOf(
        0xFFFFD38A.toInt(), // 黄 (default)
        0xFFF59E0B.toInt(), // 橙
        0xFFEF4444.toInt(), // 赤
        0xFFF472B6.toInt(), // ピンク
        0xFF38BDF8.toInt(), // 青
    )
    private const val AREA_MASTER_FILE = "jma_area_master.json"
    private const val AMEDAS_TABLE_FILE = "jma_amedas_table.json"
    private const val SLIDESHOW_DIR = "standby_photos"
    private const val DETECTION_LOG_FILE = "detection_log.txt"
    private val SESSION_LIMIT_CHOICES_SEC = listOf(300, 600, 900, 1800, 3600)

    private fun prefs() = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun loadPersistedPrefs() {
        val p = prefs() ?: return
        val limit = p.getInt(KEY_SESSION_LIMIT_SEC, 300)
            .takeIf { it in SESSION_LIMIT_CHOICES_SEC } ?: 300
        val silenceTimeout = p.getInt(KEY_SILENCE_TIMEOUT_SEC, 15).let {
            if (it == 0) 0 else it.coerceIn(SILENCE_TIMEOUT_MIN_SEC, SILENCE_TIMEOUT_MAX_SEC)
        }
        val frameLead = p.getInt(KEY_COUNTDOWN_FRAME_LEAD_SEC, 5)
            .coerceIn(0, COUNTDOWN_FRAME_LEAD_MAX_SEC)
        val frameWidth = p.getInt(KEY_COUNTDOWN_FRAME_WIDTH_DP, 9)
            .coerceIn(COUNTDOWN_FRAME_WIDTH_MIN_DP, COUNTDOWN_FRAME_WIDTH_MAX_DP)
        val frameColor = p.getInt(KEY_COUNTDOWN_FRAME_COLOR, COUNTDOWN_FRAME_COLORS[0])
            .takeIf { it in COUNTDOWN_FRAME_COLORS } ?: COUNTDOWN_FRAME_COLORS[0]
        val sensitivity = try {
            WakeSensitivity.valueOf(p.getString(KEY_WAKE_SENSITIVITY, null) ?: WakeSensitivity.DEFAULT.name)
        } catch (_: Exception) {
            WakeSensitivity.DEFAULT
        }
        val screenOffWake = p.getBoolean(KEY_SCREEN_OFF_WAKE, false)
        val wakeEngine = try {
            WakeEngine.valueOf(p.getString(KEY_WAKE_ENGINE, null) ?: WakeEngine.HEY_MUSE.name)
        } catch (_: Exception) {
            WakeEngine.HEY_MUSE
        }
        val micOwner = try {
            MicOwner.valueOf(p.getString(KEY_MIC_OWNER, null) ?: MicOwner.KIOSK.name)
        } catch (_: Exception) {
            MicOwner.KIOSK
        }
        val kiosk = p.getBoolean(KEY_KIOSK_ENABLED, true)
        val diagLog = p.getBoolean(KEY_DIAG_LOG_ENABLED, true)
        val nightSchedule = p.getBoolean(KEY_NIGHT_SCHEDULE_ENABLED, false)
        val nightStart = p.getInt(KEY_NIGHT_START_MIN, 23 * 60).coerceIn(0, 1439)
        val nightEnd = p.getInt(KEY_NIGHT_END_MIN, 7 * 60).coerceIn(0, 1439)
        val board = p.getBoolean(KEY_BOARD_ENABLED, true)
        val camera = p.getBoolean(KEY_CAMERA_ENABLED, false)
        val photoReplySpeech = p.getBoolean(KEY_PHOTO_REPLY_SPEECH_ENABLED, true)
        val uiLang = L10n.fromCode(
            p.getString(KEY_UI_LANG, null)
                ?: if (p.getBoolean(KEY_ENGLISH_UI, false)) "en" else "zh"
        )
        L10n.lang = uiLang
        val photoQuality = PhotoQuality.parse(
            p.getString(KEY_CAMERA_PHOTO_QUALITY, null), PhotoQuality.MAX,
        )
        val burstPhotoQuality = PhotoQuality.parse(
            p.getString(KEY_CAMERA_BURST_QUALITY, null), PhotoQuality.MEDIUM,
        )
        val remotePhotoQuality = PhotoQuality.parse(
            p.getString(KEY_CAMERA_REMOTE_QUALITY, null), PhotoQuality.HIGH,
        )
        val remoteBurstCount = p.getInt(KEY_REMOTE_BURST_COUNT, 5)
            .coerceIn(BURST_COUNT_MIN, BURST_COUNT_MAX)
        val remoteBurstInterval = p.getInt(KEY_REMOTE_BURST_INTERVAL_TENTHS, 20)
            .coerceIn(BURST_INTERVAL_MIN_TENTHS, BURST_INTERVAL_MAX_TENTHS)
        val burstCount = p.getInt(KEY_BURST_COUNT, 5)
            .coerceIn(BURST_COUNT_MIN, BURST_COUNT_MAX)
        val burstInterval = p.getInt(KEY_BURST_INTERVAL_TENTHS, 20)
            .coerceIn(BURST_INTERVAL_MIN_TENTHS, BURST_INTERVAL_MAX_TENTHS)
        val securityDelay = p.getInt(KEY_SECURITY_START_DELAY_MIN, 5)
            .coerceIn(0, SECURITY_START_DELAY_MAX_MIN)
        val securityAlarm = p.getBoolean(KEY_SECURITY_ALARM_ENABLED, true)
        val securitySensitivity = p.getInt(KEY_SECURITY_SENSITIVITY, 5)
            .coerceIn(SECURITY_SENSITIVITY_MIN, SECURITY_SENSITIVITY_MAX)
        val securityCooldown = p.getInt(KEY_SECURITY_COOLDOWN_SEC, 60)
            .coerceIn(SECURITY_COOLDOWN_MIN_SEC, SECURITY_COOLDOWN_MAX_SEC)
        val securityDailyLimit = p.getInt(KEY_SECURITY_DAILY_LIMIT, 100)
            .coerceIn(SECURITY_DAILY_LIMIT_MIN, SECURITY_DAILY_LIMIT_MAX)
        // Board region: absent keys mean "not selected" (the default);
        // the board shows nothing until the user picks a region.
        val prefCode = p.getString(KEY_BOARD_PREF_CODE, null)
        val region = if (prefCode.isNullOrEmpty()) {
            null
        } else {
            BoardRegion(
                prefCode = prefCode,
                prefName = p.getString(KEY_BOARD_PREF_NAME, "") ?: "",
                areaCode = p.getString(KEY_BOARD_AREA_CODE, "") ?: "",
                areaName = p.getString(KEY_BOARD_AREA_NAME, "") ?: "",
                cityCode = p.getString(KEY_BOARD_CITY_CODE, "") ?: "",
                cityName = p.getString(KEY_BOARD_CITY_NAME, "") ?: "",
                tempPointCode = p.getString(KEY_BOARD_TEMP_CODE, "") ?: "",
                tempPointName = p.getString(KEY_BOARD_TEMP_NAME, "") ?: "",
                lat = p.getString(KEY_BOARD_LAT, null)?.toDoubleOrNull() ?: 0.0,
                lon = p.getString(KEY_BOARD_LON, null)?.toDoubleOrNull() ?: 0.0,
            )
        }
        val calendarSet = !p.getString(KEY_CALENDAR_ICS_URLS, null).isNullOrBlank()
        val calendarSource = try {
            CalendarSource.valueOf(p.getString(KEY_CALENDAR_SOURCE, null) ?: CalendarSource.ICS.name)
        } catch (_: Exception) {
            CalendarSource.ICS
        }
        // layout22: restore today's anniversary snapshot from
        // disk so the card survives a process restart (app
        // update) instead of staying hidden until the next
        // Wikipedia fetch completes. Only today's cache is
        // restored; a stale date is dropped, never shown.
        val annivCacheDate = p.getString(KEY_ANNIVERSARY_DATE, "") ?: ""
        val annivCacheItems = if (annivCacheDate == LocalDate.now().toString() &&
            p.getString(KEY_ANNIVERSARY_LANG, "zh") == L10n.code(uiLang)
        ) {
            try {
                val arr = JSONArray(p.getString(KEY_ANNIVERSARY_ITEMS, "[]") ?: "[]")
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { t -> t.isNotEmpty() } }
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        icsStatusCache = if (calendarSet) {
            CalendarFetchStatus.PENDING
        } else {
            CalendarFetchStatus.NOT_CONFIGURED
        }
        _state.update {
            it.copy(sessionLimitSec = limit, silenceTimeoutSec = silenceTimeout, countdownFrameLeadSec = frameLead, countdownFrameWidthDp = frameWidth, countdownFrameColor = frameColor, wakeSensitivity = sensitivity, screenOffWakeEnabled = screenOffWake, wakeEngine = wakeEngine, micOwner = micOwner, kioskEnabled = kiosk, wakeDiagLogEnabled = diagLog, boardEnabled = board, nightScheduleEnabled = nightSchedule, nightStartMin = nightStart, nightEndMin = nightEnd, cameraEnabled = camera, photoReplySpeechEnabled = photoReplySpeech, uiLang = uiLang, photoQuality = photoQuality, burstPhotoQuality = burstPhotoQuality,
                remotePhotoQuality = remotePhotoQuality, remoteBurstCount = remoteBurstCount,
                remoteBurstIntervalTenths = remoteBurstInterval, burstCount = burstCount,
                burstIntervalTenths = burstInterval, securityStartDelayMin = securityDelay,
                securityAlarmEnabled = securityAlarm, securitySensitivity = securitySensitivity,
                securityCooldownSec = securityCooldown, securityDailyLimit = securityDailyLimit,
                boardRegion = region, calendarIcsSet = calendarSet,
                anniversaries = if (annivCacheItems.isNotEmpty() && it.anniversaries.items.isEmpty()) AnniversarySnapshot(annivCacheItems, annivCacheDate) else it.anniversaries,
                calendarSource = calendarSource,
                calendarFetchStatus = when (calendarSource) {
                    CalendarSource.ICS -> icsStatusCache
                    // Resolved by the first refresh (board loop /
                    // foreground); hidden only until then.
                    CalendarSource.DEVICE, CalendarSource.BOTH -> CalendarFetchStatus.PENDING
                })
        }
        // Destination chats + background slideshow. Only counts
        // and the selected label reach the state; IDs stay in the
        // preferences, photo contents stay in their files.
        val (destEntries, destSelectedId) = DestinationPolicy.parse(p.getString(KEY_DESTINATION, null))
        val destSelected = destEntries.firstOrNull { it.id == destSelectedId }
        val manifest = loadSlideshowManifest()
        val transition = SlideTransition.parse(p.getString(KEY_SLIDESHOW_TRANSITION, null))
        val intervalSec = p.getInt(KEY_SLIDESHOW_INTERVAL_SEC, SlideshowPolicy.DEFAULT_INTERVAL_SEC)
            .takeIf { it in SlideshowPolicy.INTERVAL_CHOICES_SEC }
            ?: SlideshowPolicy.DEFAULT_INTERVAL_SEC
        _state.update {
            it.copy(
                destLabel = DestinationPolicy.displayLabel(destSelected),
                destEntryCount = destEntries.size,
                slideshowCount = manifest.entries.size,
                slideshowPinnedIndex = manifest.pinnedIndex(),
                slideshowTransition = transition,
                slideshowIntervalSec = intervalSec,
                captionScalePercent = p.getInt(KEY_CAPTION_SCALE_PERCENT, 100)
                    .coerceIn(CAPTION_SCALE_MIN_PERCENT, CAPTION_SCALE_MAX_PERCENT),
            )
        }
        diagLog(
            "Diag: Destination entries=" + destEntries.size +
                " selected=" + (destSelected != null) +
                ", slideshow photos=" + manifest.entries.size,
        )
        diagLog(
            "Diag: Board region loaded: " + (region?.let {
                "pref=${it.prefCode}(${it.prefName}) area=${it.areaCode}(${it.areaName}) " +
                    "city=${it.cityCode}(${it.cityName})"
            } ?: "not selected")
        )
    }

    private fun persistBoardRegion(region: BoardRegion?) {
        val e = prefs()?.edit() ?: return
        if (region == null) {
            e.remove(KEY_BOARD_PREF_CODE).remove(KEY_BOARD_PREF_NAME)
                .remove(KEY_BOARD_AREA_CODE).remove(KEY_BOARD_AREA_NAME)
                .remove(KEY_BOARD_CITY_CODE).remove(KEY_BOARD_CITY_NAME)
                .remove(KEY_BOARD_TEMP_CODE).remove(KEY_BOARD_TEMP_NAME)
                .remove(KEY_BOARD_LAT).remove(KEY_BOARD_LON)
                .remove(KEY_BOARD_GEO_CITY)
        } else {
            e.putString(KEY_BOARD_PREF_CODE, region.prefCode)
                .putString(KEY_BOARD_PREF_NAME, region.prefName)
                .putString(KEY_BOARD_AREA_CODE, region.areaCode)
                .putString(KEY_BOARD_AREA_NAME, region.areaName)
                .putString(KEY_BOARD_CITY_CODE, region.cityCode)
                .putString(KEY_BOARD_CITY_NAME, region.cityName)
                .putString(KEY_BOARD_TEMP_CODE, region.tempPointCode)
                .putString(KEY_BOARD_TEMP_NAME, region.tempPointName)
                .putString(KEY_BOARD_LAT, region.lat.toString())
                .putString(KEY_BOARD_LON, region.lon.toString())
        }
        e.apply()
    }

    fun refreshPermissions() {
        val ctx = appContext ?: return
        val hasMic = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        _state.update { it.copy(hasMicPermission = hasMic) }
        if (hasMic) {
            ensureAudioLoop()
        }
        // Foreground / permission-result hook: re-read the device
        // calendar so a just-granted READ_CALENDAR (or a just-added
        // account sync) shows up without waiting for the board loop.
        // No permission is ever requested from here.
        if (_state.value.calendarSource != CalendarSource.ICS) {
            launchCalendarRefresh()
        }
    }

    fun attachVideoSurface(surface: Surface?) {
        h264Decoder.attachSurface(surface)
        if (surface != null) {
            currentVideoCall?.requestKeyframe()
        }
    }

    fun toggleVideoCallMode() {
        _state.update { it.copy(videoCallEnabled = !it.videoCallEnabled) }
    }

    internal fun attachStoreForTest(
        testStore: GadgetStateStore?,
        testStoreDir: File? = null,
        initialState: EchoMuseUiState? = null,
    ) {
        closeSoundPlayer()
        linkStopDeferred?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        avatarSyncJob?.cancel()
        avatarSyncJob = null
        clearPrewarmedVoiceLink(clearVmCache = true)
        clearPendingEndCalls()
        activeControlLink.set(null)
        activeLinkOwnerKey = ""
        avatarSyncOwnerKey = ""
        activeCallOwnerKey = ""
        store = testStore
        storeDir = testStoreDir
        if (initialState != null) {
            _state.value = initialState
        }
    }

    fun refreshStateFromDisk() = refreshStateFromDiskInternal(null)

    internal fun refreshStateFromDiskInternal(
        onDuringDiskLoadForTest: (() -> Unit)? = null,
        onBeforeAvatarReconcileForTest: (() -> Unit)? = null,
    ) {
        val st = store ?: return
        val baseDir = storeDir
        val ident = st.loadOrCreateIdentity()
        val token = try { st.loadSdkToken() } catch (_: Exception) { null }
        val initialPairing = st.loadPairing()
        onBeforeAvatarReconcileForTest?.invoke()
        val (reconciledOwner, cachedAvatar) = if (baseDir != null) {
            AvatarSync.reconcileAndLoadCache(baseDir) {
                st.loadPairing()?.pairingId ?: ""
            }
        } else {
            (st.loadPairing()?.pairingId ?: "") to AvatarAssets()
        }
        val pairing = if ((initialPairing?.pairingId ?: "") == reconciledOwner) {
            initialPairing
        } else {
            st.loadPairing()
        }
        val ownerKey = pairing?.pairingId ?: ""
        val effectiveCachedAvatar = if (cachedAvatar.ownerKey == ownerKey) cachedAvatar else AvatarAssets()
        val hasMic = appContext?.let {
            it.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } ?: _state.value.hasMicPermission
        val masked = if (!token.isNullOrBlank() && token.length >= 16) {
            "${token.take(9)}••••${token.takeLast(4)}"
        } else {
            ""
        }
        onDuringDiskLoadForTest?.invoke()

        _state.update { prev ->
            if ((st.loadPairing()?.pairingId ?: "") != ownerKey) {
                return@update prev
            }
            val sameOwner = ownerKey.isNotEmpty() && prev.pairedOwnerKey == ownerKey
            val hasLiveSession = ownerKey.isNotEmpty() && hasLiveControlSession(ownerKey)
            val effectiveConnected = sameOwner && hasLiveSession && prev.linkConnected
            val effectiveName = if (sameOwner) prev.museName else "Muse"
            prev.copy(
                initialized = true,
                hasMicPermission = hasMic,
                bleName = ident.bleName,
                nodeId = ident.nodeId,
                hasSdkToken = !token.isNullOrBlank(),
                sdkTokenFingerprint = GadgetStateStore.sdkTokenFingerprint(token),
                sdkTokenMasked = masked,
                isPaired = pairing != null,
                pairedOwnerKey = ownerKey,
                pairedUsername = pairing?.username ?: "",
                museName = effectiveName,
                linkConnected = effectiveConnected,
                avatarAssets = if (!sameOwner) {
                    effectiveCachedAvatar
                } else if (prev.avatarAssets.ownerKey == ownerKey && prev.avatarAssets.hasAnyMedia) {
                    prev.avatarAssets
                } else if (effectiveCachedAvatar.hasAnyMedia) {
                    effectiveCachedAvatar
                } else {
                    prev.avatarAssets
                },
                pinnedNotice = if (sameOwner) prev.pinnedNotice else "",
                transcriptText = if (sameOwner) prev.transcriptText else "",
                linkStatusText = if (pairing == null) {
                    L10n.t("尚未配對", "未ペアリング", "Not paired")
                } else if (effectiveConnected) {
                    L10n.t("已連線到 $effectiveName", "$effectiveName 接続済み", "Connected to $effectiveName")
                } else {
                    L10n.t("等待連線到 $effectiveName", "$effectiveName 接続待機中", "Waiting to connect to $effectiveName")
                },
                errorSeverity = if (pairing != null && prev.errorSeverity == ErrorSeverity.AUTH_REQUIRED) ErrorSeverity.NONE else prev.errorSeverity,
                errorMessage = if (pairing != null && prev.errorSeverity == ErrorSeverity.AUTH_REQUIRED) "" else prev.errorMessage,
            )
        }
    }

    fun setSdkToken(rawToken: String): Result<Unit> {
        val st = store ?: return Result.failure(IllegalStateException("Not initialized"))
        return try {
            st.saveSdkToken(rawToken)
            refreshStateFromDisk()
            _state.update {
                it.copy(
                    setupOverrideStep = if (!it.isPaired) 2 else it.setupOverrideStep,
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun openSetupStep(step: Int?) {
        _state.update { it.copy(setupOverrideStep = step) }
        if (step == null && _state.value.pairingWindowOpen) {
            stopBlePairing()
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        _state.update { it.copy(wakeWordEnabled = enabled) }
        detectorResetRequested.set(true)
    }

    /** Screen-off wake toggle (settings row, default OFF).
     *  Persisted; the audio loop reads it every frame, so no
     *  restart is needed. Turning it on only takes effect while
     *  the foreground service is already running (started while
     *  the app was visible). */
    fun setScreenOffWakeEnabled(enabled: Boolean) {
        if (_state.value.screenOffWakeEnabled == enabled) return
        _state.update { it.copy(screenOffWakeEnabled = enabled) }
        prefs()?.edit()?.putBoolean(KEY_SCREEN_OFF_WAKE, enabled)?.apply()
        detectorResetRequested.set(true)
        diagLog("Diag: screenOffWake -> " + enabled)
    }

    fun setWakeEngine(engine: WakeEngine) {
        if (_state.value.wakeEngine == engine) return
        _state.update { it.copy(wakeEngine = engine) }
        prefs()?.edit()?.putString(KEY_WAKE_ENGINE, engine.name)?.apply()
        diagLog("Diag: wakeEngine -> " + engine)
        restartAudioLoop()
    }

    /** Mic ownership: HELPER means the companion helper app
     *  listens for the wake word and this app releases the
     *  microphone while no call is active. */
    fun setMicOwner(owner: MicOwner) {
        if (_state.value.micOwner == owner) return
        _state.update { it.copy(micOwner = owner) }
        prefs()?.edit()?.putString(KEY_MIC_OWNER, owner.name)?.apply()
        diagLog("Diag: micOwner -> " + owner)
    }

    /** Helper app heard the wake word: light the screen, bring
     *  the standby up and pin the recognized text as a caption
     *  card. The text itself is sent to Muse by the helper via
     *  the gadget automation broadcast, not from here. */
    fun onHelperWake(text: String) {
        diagLog("Diag: helper wake, textLen=" + text.length)
        if (text.isNotBlank()) {
            _state.update { it.copy(pinnedNotice = text) }
        }
        wakeDisplayAndBringToFront()
    }

    /** Phone mode is declared by MainActivity when it builds the
     *  portrait (phone) layout. In phone mode the app never pins
     *  itself (no kiosk) and wake-word detection runs only while the
     *  activity is in the foreground, so using the phone normally —
     *  or driving it over adb with the app backgrounded — is never
     *  disturbed by a stray wake-up. On the Echo (landscape) the
     *  activity is resident, so neither gate ever engages there. */
    fun setPhoneMode(enabled: Boolean) {
        if (_state.value.phoneMode == enabled) return
        _state.update { it.copy(phoneMode = enabled) }
        diagLog("Diag: phoneMode -> " + enabled)
    }

    fun setAppForeground(foreground: Boolean) {
        if (_state.value.appForeground == foreground) return
        _state.update { it.copy(appForeground = foreground) }
        diagLog("Diag: appForeground -> " + foreground)
    }

    /** Suspends / resumes wake-word detection from the adb admin
     *  broadcast (ACTION_PAUSE_WAKE / ACTION_RESUME_WAKE), e.g. while
     *  the phone is being driven remotely. In-memory only. */
    fun setWakeAdminSuspended(suspended: Boolean) {
        if (_state.value.wakeAdminSuspended == suspended) return
        _state.update { it.copy(wakeAdminSuspended = suspended) }
        diagLog("Diag: wakeAdminSuspended -> " + suspended)
    }

    // ---- Calendar card (ICS feeds / device calendars) ----

    /** The configured ICS addresses (one per line in the settings
     *  dialog). The addresses are secrets (anyone holding one can
     *  read that calendar), so they live only in the on-device
     *  preferences and are never logged. Stored values were
     *  validated on the way in; they are re-checked here so an
     *  entry written by an older version (e.g. an http:// address)
     *  is dropped rather than fetched. */
    fun calendarIcsUrls(): List<String> {
        val raw = prefs()?.getString(KEY_CALENDAR_ICS_URLS, null) ?: return emptyList()
        return raw.split('\n').map { it.trim() }
            .filter { it.isNotEmpty() && checkIcsUrl(it) == null }
    }

    /** Raw multi-line text for the settings dialog's editor. */
    fun calendarIcsUrlsText(): String =
        prefs()?.getString(KEY_CALENDAR_ICS_URLS, "") ?: ""

    /**
     * Replaces the configured ICS addresses after validating the
     * whole input against IcsFeedPolicy (count/size limits, https
     * only, no embedded credentials, no non-public literal hosts).
     * An invalid input is rejected as a whole — the stored
     * addresses are left untouched and false is returned; nothing
     * is ever truncated into compliance. An empty input is valid
     * and clears the configuration. Both the settings dialog and
     * the adb broadcast go through here, so the rules cannot drift.
     */
    fun setCalendarIcsUrls(raw: String): Boolean {
        val urls = when (val v = validateCalendarUrlsText(raw)) {
            is IcsUrlsValidation.Ok -> v.urls
            is IcsUrlsValidation.Ng -> {
                diagLog("Diag: Calendar ICS urls rejected: " + v.reason.name)
                return false
            }
        }
        prefs()?.edit()?.putString(KEY_CALENDAR_ICS_URLS, urls.joinToString("\n"))?.apply()
        calendarLastOkMs = 0L
        calendarLastTryMs = 0L
        icsEventsCache = emptyList()
        icsStatusCache = if (urls.isEmpty()) {
            CalendarFetchStatus.NOT_CONFIGURED
        } else {
            CalendarFetchStatus.PENDING
        }
        publishCalendarState()
        diagLog("Diag: Calendar ICS urls -> " + urls.size + " feed(s)")
        launchCalendarRefresh()
        return true
    }

    /** Selects which calendar source(s) feed the card. Both the
     *  ICS addresses and the device-calendar reading stay
     *  configured either way; BOTH merges with duplicates removed.
     *  Selecting DEVICE/BOTH does not itself request the
     *  READ_CALENDAR permission — the settings screen asks when
     *  the user taps the source or the permission button. */
    fun setCalendarSource(source: CalendarSource) {
        if (_state.value.calendarSource == source) {
            launchCalendarRefresh()
            return
        }
        prefs()?.edit()?.putString(KEY_CALENDAR_SOURCE, source.name)?.apply()
        _state.update { it.copy(calendarSource = source) }
        publishCalendarState()
        diagLog("Diag: Calendar source -> " + source.name)
        launchCalendarRefresh()
    }

    /** Merges the per-source caches for the selected source into
     *  the UI state. One healthy source is enough to show events:
     *  in BOTH mode a missing device permission or a failed ICS
     *  fetch never hides the other source's events (the settings
     *  row still reports each source's state). */
    private fun publishCalendarState() {
        val source = _state.value.calendarSource
        val icsSet = calendarIcsUrls().isNotEmpty()
        var events: List<CalEvent> = emptyList()
        var status = CalendarFetchStatus.NOT_CONFIGURED
        var message: String? = null
        when (source) {
            CalendarSource.ICS -> {
                events = icsEventsCache
                status = icsStatusCache
            }
            CalendarSource.DEVICE -> {
                when (deviceStatusCache) {
                    DeviceCalendarStatus.OK -> {
                        events = deviceEventsCache
                        status = CalendarFetchStatus.OK
                    }
                    DeviceCalendarStatus.UNKNOWN ->
                        status = CalendarFetchStatus.PENDING
                    DeviceCalendarStatus.NO_PERMISSION -> {
                        status = CalendarFetchStatus.FAILED
                        message = L10n.t("需要行事曆權限", "カレンダーの許可が必要です", "Calendar permission needed")
                    }
                    DeviceCalendarStatus.NO_CALENDAR -> {
                        status = CalendarFetchStatus.FAILED
                        message = L10n.t("裝置上沒有行事曆", "端末カレンダーがありません", "No device calendar")
                    }
                    DeviceCalendarStatus.FAILED ->
                        status = CalendarFetchStatus.FAILED
                }
            }
            CalendarSource.BOTH -> {
                val icsOk = icsStatusCache == CalendarFetchStatus.OK
                val deviceOk = deviceStatusCache == DeviceCalendarStatus.OK
                when {
                    icsOk || deviceOk -> {
                        events = mergeCalendarEvents(
                            listOf(
                                if (icsOk) icsEventsCache else emptyList(),
                                if (deviceOk) deviceEventsCache else emptyList(),
                            ),
                        )
                        status = CalendarFetchStatus.OK
                    }
                    icsStatusCache == CalendarFetchStatus.PENDING ||
                        deviceStatusCache == DeviceCalendarStatus.UNKNOWN ->
                        status = CalendarFetchStatus.PENDING
                    else -> {
                        status = CalendarFetchStatus.FAILED
                        message = when {
                            !icsSet &&
                                deviceStatusCache == DeviceCalendarStatus.NO_PERMISSION ->
                                L10n.t("需要行事曆權限", "カレンダーの許可が必要です", "Calendar permission needed")
                            !icsSet &&
                                deviceStatusCache == DeviceCalendarStatus.NO_CALENDAR ->
                                L10n.t("裝置上沒有行事曆", "端末カレンダーがありません", "No device calendar")
                            else -> null
                        }
                    }
                }
            }
        }
        _state.update {
            it.copy(
                calendarIcsSet = icsSet,
                deviceCalendarStatus = deviceStatusCache,
                calendarEvents = events,
                calendarFetchStatus = status,
                calendarMessage = message,
            )
        }
    }

    // ---- Destination side chat ----
    //
    // Voice calls normally land in the main chat. The user can
    // instead point them at one specific side chat: its ID is
    // stored only in the on-device preferences (the same
    // treatment as the ICS addresses — never in code, logs, or
    // this repository), together with a display label the user
    // picks, and the standby screen shows that label. The ID is
    // handed to the SDK at call start as RealtimeVideoCall's
    // threadId; because the v0.1.0 audio call cannot carry one,
    // a call with a destination selected always takes the video
    // path (DestinationPolicy.useVideoCall). Unset selection =
    // the main chat, whose calls follow the 音声/映像 setting.

    private fun loadDestination(): Pair<List<ChatDestination>, String?> =
        DestinationPolicy.parse(prefs()?.getString(KEY_DESTINATION, null))

    /** The currently selected destination, or null for the main
     *  chat. Runtime-internal: the ID must not leak into the UI
     *  state, pages other than the authenticated editor, or logs. */
    internal fun selectedDestination(): ChatDestination? {
        val (entries, selectedId) = loadDestination()
        return entries.firstOrNull { it.id == selectedId }
    }

    /** Saved destination entries (settings dialog / web editor). */
    fun destinationEntries(): List<ChatDestination> = loadDestination().first

    /** The selected destination's ID for the settings dialog's
     *  editor (empty while unset). */
    fun destinationIdText(): String = selectedDestination()?.id ?: ""

    /** The selected destination's label (empty while unset). */
    fun destinationLabelText(): String = selectedDestination()?.label ?: ""

    private fun persistDestination(entries: List<ChatDestination>, selectedId: String?) {
        prefs()?.edit()
            ?.putString(KEY_DESTINATION, DestinationPolicy.serialize(entries, selectedId))
            ?.apply()
        val selected = entries.firstOrNull { it.id == selectedId }
        _state.update {
            it.copy(
                destLabel = DestinationPolicy.displayLabel(selected),
                destEntryCount = entries.size,
            )
        }
    }

    /**
     * Saves (or updates) a destination entry and selects it.
     * Both the ID and the label go through DestinationPolicy;
     * an invalid pair is rejected as a whole and nothing is
     * stored. Every surface (settings dialog, web page, adb)
     * funnels through here.
     */
    fun setDestination(rawId: String, rawLabel: String): Boolean {
        val id = DestinationPolicy.validateId(rawId) ?: return false
        val label = DestinationPolicy.cleanLabel(rawLabel) ?: return false
        val (entries, _) = loadDestination()
        val next = entries.filter { it.id != id } + ChatDestination(id, label)
        persistDestination(next, id)
        diagLog("Diag: Destination saved (entries=" + next.size + ")")
        return true
    }

    /** Creates a destination with a fresh app-generated ID and
     *  the fixed generated label (see DestinationPolicy), and
     *  selects it. Backs the settings row's create button: no
     *  name input on the device — the chat itself is named
     *  later in the Muse app. */
    fun generateDestinationWithFixedLabel(): Boolean =
        generateDestination(DestinationPolicy.nextGeneratedLabel(loadDestination().first))

    /** Creates a destination with a fresh app-generated ID (for
     *  a brand-new reception chat) and selects it. */
    fun generateDestination(rawLabel: String): Boolean {
        val label = DestinationPolicy.cleanLabel(rawLabel) ?: return false
        val (entries, _) = loadDestination()
        val entry = ChatDestination(DestinationPolicy.newId(), label)
        persistDestination(entries + entry, entry.id)
        diagLog("Diag: Destination generated (entries=" + (entries.size + 1) + ")")
        return true
    }

    /** Selects a saved entry by ID; null selects the main chat.
     *  An ID that is not saved is ignored. */
    fun selectDestination(id: String?) {
        val (entries, _) = loadDestination()
        val next = id?.takeIf { sel -> entries.any { it.id == sel } }
        persistDestination(entries, next)
    }

    /** Back to the main chat; the saved entries are kept. */
    fun clearDestination() = selectDestination(null)

    /** Deletes a saved destination entry for good. If it was the
     *  selected one, the selection falls back to the main chat.
     *  (clearDestination only unselects; the entry stays.) */
    fun deleteDestination(id: String) {
        val (entries, selectedId) = loadDestination()
        val next = entries.filter { it.id != id }
        if (next.size == entries.size) return
        persistDestination(next, if (selectedId == id) null else selectedId)
        diagLog("Diag: Destination deleted (entries=" + next.size + ")")
    }

    /** Cycles the selection: main → each saved entry in order →
     *  main. Used by the settings row's switch button. */
    fun cycleDestination() {
        val (entries, selectedId) = loadDestination()
        if (entries.isEmpty()) return
        val idx = entries.indexOfFirst { it.id == selectedId }
        val next = when {
            idx < 0 -> entries.first().id
            idx == entries.lastIndex -> null
            else -> entries[idx + 1].id
        }
        persistDestination(entries, next)
    }

    // ---- Standby background slideshow ----
    //
    // Photos uploaded through the web setup page, cropped to the
    // screen aspect and re-encoded at intake (the originals are
    // never kept), stored only under the app's private files.
    // Nothing about a photo — content, uploaded file name — is
    // logged; the diagnostics below carry counts only.

    private fun slideshowDir(): File? =
        appContext?.let { File(it.filesDir, SLIDESHOW_DIR) }

    /** The stored manifest, reconciled with the files actually
     *  on disk (an entry whose file vanished is dropped, and a
     *  pin pointing at it is cleared). */
    private fun loadSlideshowManifest(): SlideshowManifest {
        val raw = SlideshowManifest.parse(prefs()?.getString(KEY_SLIDESHOW_MANIFEST, null))
        val dir = slideshowDir() ?: return raw
        val existing = raw.entries.filter { File(dir, it.file).isFile }
        val pinConsistent = raw.pinnedFile == null || raw.pinnedIndex() >= 0
        if (existing.size == raw.entries.size && pinConsistent) return raw
        return SlideshowManifest(
            existing,
            raw.pinnedFile?.takeIf { name -> existing.any { it.file == name } },
        )
    }

    private fun persistSlideshow(manifest: SlideshowManifest) {
        prefs()?.edit()
            ?.putString(KEY_SLIDESHOW_MANIFEST, manifest.serialize())
            ?.apply()
        _state.update {
            it.copy(
                slideshowCount = manifest.entries.size,
                slideshowVersion = it.slideshowVersion + 1,
                slideshowPinnedIndex = manifest.pinnedIndex(),
            )
        }
    }

    /** Stored sizes of the slideshow photos, in order (the
     *  settings dialogs label photos by number + size only). */
    fun slideshowEntrySizes(): List<Long> =
        loadSlideshowManifest().entries.map { it.bytes }

    /** The stored photo file for the UI's bitmap decode. */
    fun slideshowPhotoFile(index: Int): File? {
        val entry = loadSlideshowManifest().entries.getOrNull(index) ?: return null
        val file = slideshowDir()?.let { File(it, entry.file) } ?: return null
        return file.takeIf { it.isFile }
    }

    /**
     * Takes one uploaded photo into the slideshow: format sniff,
     * bounds check, portrait refusal, cover-crop to the screen
     * aspect at the chosen anchor, downscale to the stored edge,
     * JPEG re-encode, then the count/total caps judged on the
     * stored size. The outcome is a [SlideAddResult]; the photo's
     * bytes and the uploader's file name are never logged.
     */
    fun addSlideshowPhoto(raw: ByteArray, anchor: CropAnchor): SlideAddResult {
        if (SlideshowPolicy.sniffFormat(raw) == null) return SlideAddResult.BAD_FORMAT
        val dir = slideshowDir() ?: return SlideAddResult.DECODE_FAILED
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return SlideAddResult.DECODE_FAILED
        if (srcW > SlideshowPolicy.MAX_SOURCE_EDGE_PX || srcH > SlideshowPolicy.MAX_SOURCE_EDGE_PX) {
            return SlideAddResult.DECODE_FAILED
        }
        if (SlideshowPolicy.isPortrait(srcW, srcH)) return SlideAddResult.PORTRAIT
        // Decode at a sample size that keeps the crop source at
        // most about twice the stored edge (memory on the Echo
        // is tight; the crop math runs on the decoded size).
        var sample = 1
        while (srcW / (sample * 2) >= SlideshowPolicy.MAX_EDGE_PX * 2 &&
            srcH / (sample * 2) >= SlideshowPolicy.MAX_EDGE_PX * 2
        ) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            raw, 0, raw.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return SlideAddResult.DECODE_FAILED
        return try {
            // Crop to 2:1 regardless of the orientation at
            // upload time: that is the aspect of both surfaces
            // the photo actually fills (the portrait hero card
            // and the landscape canvas). Cropping to a portrait
            // phone screen stored a narrow slice that showed
            // hugely zoomed in the hero and landscape alike
            // (layout17).
            val targetW = 1920
            val targetH = 960
            val rect = SlideshowPolicy.coverCrop(decoded.width, decoded.height, targetW, targetH, anchor)
            val cropped = Bitmap.createBitmap(decoded, rect.x, rect.y, rect.width, rect.height)
            val (scaledW, scaledH) = SlideshowPolicy.scaledSize(cropped.width, cropped.height)
            val scaled = if (scaledW != cropped.width || scaledH != cropped.height) {
                Bitmap.createScaledBitmap(cropped, scaledW, scaledH, true)
            } else {
                cropped
            }
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, SlideshowPolicy.JPEG_QUALITY, out)) {
                return SlideAddResult.DECODE_FAILED
            }
            val encoded = out.toByteArray()
            val manifest = loadSlideshowManifest()
            if (manifest.entries.size >= SlideshowPolicy.MAX_PHOTOS) {
                return SlideAddResult.TOO_MANY
            }
            if (!SlideshowPolicy.canAccept(manifest.entries.size, manifest.totalBytes, encoded.size)) {
                return SlideAddResult.TOTAL_TOO_LARGE
            }
            dir.mkdirs()
            val name = "p_" + UUID.randomUUID().toString().replace("-", "").take(16) + ".jpg"
            File(dir, name).writeBytes(encoded)
            persistSlideshow(
                SlideshowManifest(manifest.entries + SlideEntry(name, encoded.size.toLong()), manifest.pinnedFile),
            )
            diagLog("Diag: Slideshow photo added (count=" + (manifest.entries.size + 1) + ")")
            SlideAddResult.OK
        } catch (e: Exception) {
            Log.w(TAG, "Slideshow photo intake failed", e)
            SlideAddResult.DECODE_FAILED
        }
    }

    /** Deletes the photos at [indices] (invalid ones are
     *  ignored). Deleting the pinned photo clears the pin (see
     *  SlideshowManifest.without). */
    fun deleteSlideshowPhotos(indices: List<Int>) {
        val dir = slideshowDir() ?: return
        val manifest = loadSlideshowManifest()
        val files = indices.mapNotNull { manifest.entries.getOrNull(it)?.file }.toSet()
        if (files.isEmpty()) return
        for (name in files) {
            try {
                File(dir, name).delete()
            } catch (_: Exception) {
            }
        }
        val next = manifest.without(files)
        persistSlideshow(next)
        diagLog("Diag: Slideshow photos deleted (count=" + next.entries.size + ")")
    }

    /** Pins the photo at [index] (the show stops on it), or
     *  unpins with null (the show resumes). */
    fun setSlideshowPinned(index: Int?) {
        val manifest = loadSlideshowManifest()
        val file = index?.let { manifest.entries.getOrNull(it)?.file }
        if (index != null && file == null) return
        persistSlideshow(manifest.copy(pinnedFile = file))
        diagLog("Diag: Slideshow pin -> " + (file != null))
    }

    /** Sets the slideshow transition pattern (settings row). */
    fun setSlideshowTransition(transition: SlideTransition) {
        prefs()?.edit()?.putString(KEY_SLIDESHOW_TRANSITION, transition.name)?.apply()
        _state.update { it.copy(slideshowTransition = transition) }
    }

    /** Sets the slideshow switch interval (web setup page).
     *  Only the listed choices are accepted. */
    fun setSlideshowIntervalSec(sec: Int): Boolean {
        if (sec !in SlideshowPolicy.INTERVAL_CHOICES_SEC) return false
        prefs()?.edit()?.putInt(KEY_SLIDESHOW_INTERVAL_SEC, sec)?.apply()
        _state.update { it.copy(slideshowIntervalSec = sec) }
        return true
    }

    /** Sets the call caption text scale (settings slider). */
    fun setCaptionScalePercent(percent: Int) {
        val clamped = percent.coerceIn(CAPTION_SCALE_MIN_PERCENT, CAPTION_SCALE_MAX_PERCENT)
        if (_state.value.captionScalePercent == clamped) return
        prefs()?.edit()?.putInt(KEY_CAPTION_SCALE_PERCENT, clamped)?.apply()
        _state.update { it.copy(captionScalePercent = clamped) }
    }

    /** Sets when the countdown frame appears (settings slider);
     *  0 = never show the frame. */
    fun setCountdownFrameLeadSec(sec: Int) {
        val clamped = sec.coerceIn(0, COUNTDOWN_FRAME_LEAD_MAX_SEC)
        if (_state.value.countdownFrameLeadSec == clamped) return
        prefs()?.edit()?.putInt(KEY_COUNTDOWN_FRAME_LEAD_SEC, clamped)?.apply()
        _state.update { it.copy(countdownFrameLeadSec = clamped) }
    }

    /** Sets the countdown frame stroke width (settings slider). */
    fun setCountdownFrameWidthDp(dp: Int) {
        val clamped = dp.coerceIn(COUNTDOWN_FRAME_WIDTH_MIN_DP, COUNTDOWN_FRAME_WIDTH_MAX_DP)
        if (_state.value.countdownFrameWidthDp == clamped) return
        prefs()?.edit()?.putInt(KEY_COUNTDOWN_FRAME_WIDTH_DP, clamped)?.apply()
        _state.update { it.copy(countdownFrameWidthDp = clamped) }
    }

    /** Sets the countdown frame color (settings chips). */
    fun setCountdownFrameColor(color: Int) {
        if (color !in COUNTDOWN_FRAME_COLORS) return
        if (_state.value.countdownFrameColor == color) return
        prefs()?.edit()?.putInt(KEY_COUNTDOWN_FRAME_COLOR, color)?.apply()
        _state.update { it.copy(countdownFrameColor = color) }
    }

    /** Base64 JPEG thumbnail (~320px wide) of one stored photo
     *  for the PIN-authenticated web setup page; null on any
     *  failure. Photo bytes never reach logs. */
    fun slideshowThumbnailBase64(index: Int): String? {
        val file = slideshowPhotoFile(index) ?: return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 320) sample *= 2
            val decoded = BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return null
            val scaled = if (decoded.width > 320) {
                val h = maxOf(1, decoded.height * 320 / decoded.width)
                Bitmap.createScaledBitmap(decoded, 320, h, true)
            } else {
                decoded
            }
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)) return null
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    /** Cycles the transition pattern through all choices,
     *  including RANDOM. */
    fun cycleSlideshowTransition() {
        val all = SlideTransition.entries
        val next = all[(all.indexOf(_state.value.slideshowTransition) + 1) % all.size]
        setSlideshowTransition(next)
    }

    private fun launchCalendarRefresh() {
        calendarRefreshJob?.cancel()
        calendarRefreshJob = scope.launch {
            try {
                refreshCalendar(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Calendar refresh failed", e)
            }
        }
    }

    // ---- Web setup page (ICS addresses over the LAN) ----

    /**
     * Starts the short-lived web setup page (see WebSetupServer):
     * a fresh PIN and session are generated, the server listens
     * on the LAN for at most WebSetupPolicy.SESSION_MS, and the
     * state carries the PIN/URL/remaining seconds for the setup
     * screen. The PIN is never written to the log. Saving through
     * the page goes through setCalendarIcsUrls, so the IcsFeedPolicy
     * validation applies exactly as for the dialog and adb paths.
     */
    fun startWebSetup() {
        stopWebSetup()
        val session = WebSetupSession.create(System.currentTimeMillis())
        val url = "http://" + pickLanIpv4Address() + ":" + WebSetupPolicy.PORT + "/"
        val core = WebSetupCore(
            session = session,
            nowMs = { System.currentTimeMillis() },
            currentUrlsText = { calendarIcsUrlsText() },
            saveUrls = { raw -> setCalendarIcsUrls(raw) },
            currentDestination = {
                val entries = destinationEntries()
                DestinationView(
                    selectedLabel = selectedDestination()?.label,
                    entries = entries.map { it.id to it.label },
                )
            },
            saveDestination = { id, label -> setDestination(id, label) },
            generateDestination = { label -> generateDestination(label) },
            clearDestination = { clearDestination() },
            slideshowInfo = {
                val manifest = loadSlideshowManifest()
                SlideshowView(
                    sizesBytes = manifest.entries.map { it.bytes },
                    pinnedIndex = manifest.pinnedIndex(),
                    thumbnailsBase64 = manifest.entries.indices.map {
                        slideshowThumbnailBase64(it)
                    },
                    intervalSec = _state.value.slideshowIntervalSec,
                )
            },
            addPhoto = { bytes, anchor -> addSlideshowPhoto(bytes, anchor) },
            deletePhotos = { indices -> deleteSlideshowPhotos(indices) },
            pinPhoto = { index -> setSlideshowPinned(index) },
            setSlideshowInterval = { sec -> setSlideshowIntervalSec(sec) },
            cameraSettingsInfo = {
                val st = _state.value
                CameraSettingsView(
                    photoQuality = st.photoQuality,
                    remotePhotoQuality = st.remotePhotoQuality,
                    remoteBurstCount = st.remoteBurstCount,
                    remoteBurstIntervalTenths = st.remoteBurstIntervalTenths,
                    burstPhotoQuality = st.burstPhotoQuality,
                    burstCount = st.burstCount,
                    burstIntervalTenths = st.burstIntervalTenths,
                    securityStartDelayMin = st.securityStartDelayMin,
                    securityAlarmEnabled = st.securityAlarmEnabled,
                    securitySensitivity = st.securitySensitivity,
                    securityCooldownSec = st.securityCooldownSec,
                    securityDailyLimit = st.securityDailyLimit,
                    photoReplySpeechEnabled = st.photoReplySpeechEnabled,
                )
            },
            applyCameraSettings = { view ->
                setPhotoQuality(view.photoQuality)
                setRemotePhotoQuality(view.remotePhotoQuality)
                setRemoteBurstCount(view.remoteBurstCount)
                setRemoteBurstIntervalTenths(view.remoteBurstIntervalTenths)
                setBurstPhotoQuality(view.burstPhotoQuality)
                setBurstCount(view.burstCount)
                setBurstIntervalTenths(view.burstIntervalTenths)
                setSecurityStartDelayMin(view.securityStartDelayMin)
                setSecurityAlarmEnabled(view.securityAlarmEnabled)
                setSecuritySensitivity(view.securitySensitivity)
                setSecurityCooldownSec(view.securityCooldownSec)
                setSecurityDailyLimit(view.securityDailyLimit)
                setPhotoReplySpeechEnabled(view.photoReplySpeechEnabled)
                true
            },
            nightSettingsInfo = {
                val st = _state.value
                NightSettingsView(
                    scheduleEnabled = st.nightScheduleEnabled,
                    startMin = st.nightStartMin,
                    endMin = st.nightEndMin,
                    nightEnabled = st.nightDimEnabled,
                )
            },
            applyNightSettings = { view ->
                setNightStartMin(view.startMin)
                setNightEndMin(view.endMin)
                setNightScheduleEnabled(view.scheduleEnabled)
                true
            },
            detectionLogText = { detectionLogText() },
        )
        val server = WebSetupServer(core) { reason -> onWebSetupClosed(reason) }
        webSetupServer = server
        _state.update {
            it.copy(
                webSetupActive = true,
                webSetupPin = session.pin,
                webSetupUrl = url,
                webSetupLogUrl = url + "detection-log?t=" + session.downloadToken,
                webSetupRemainingSec = (WebSetupPolicy.SESSION_MS / 1000L).toInt(),
                webSetupStatusText = L10n.t("接收中", "受付中", "Listening"),
            )
        }
        server.start()
        webSetupCountdownJob?.cancel()
        webSetupCountdownJob = scope.launch {
            // Remaining time is recomputed from the session's
            // effective expiry every second, so the photo-work
            // extension (5 -> 10 minutes) shows up on the device
            // screen as soon as it applies.
            while (isActive && _state.value.webSetupActive) {
                delay(1000L)
                val rem = ((core.expiresAtMs - System.currentTimeMillis()) / 1000L).toInt()
                if (rem <= 0) {
                    stopWebSetup()
                    break
                }
                _state.update { s ->
                    if (s.webSetupActive) s.copy(webSetupRemainingSec = rem) else s
                }
            }
        }
        diagLog("Diag: WebSetup started (port " + WebSetupPolicy.PORT + ")")
    }

    /** Stops the web setup page now (screen closed, or the
     *  countdown reached zero). The server thread's onClosed also
     *  fires; both paths are idempotent. */
    fun stopWebSetup() {
        webSetupCountdownJob?.cancel()
        val server = webSetupServer
        webSetupServer = null
        server?.stop()
        _state.update {
            if (it.webSetupActive) {
                it.copy(
                    webSetupActive = false,
                    webSetupRemainingSec = 0,
                    webSetupStatusText = "",
                )
            } else {
                it
            }
        }
    }

    private fun onWebSetupClosed(reason: String) {
        webSetupCountdownJob?.cancel()
        webSetupServer = null
        val text = when (reason) {
            "saved" -> "已儲存"
            "expired" -> "已逾時結束"
            "attempts" -> "PIN 嘗試次數達上限，已結束"
            "error" -> "無法開始"
            else -> null
        }
        _state.update {
            it.copy(
                webSetupActive = false,
                webSetupRemainingSec = 0,
                webSetupStatusText = text ?: it.webSetupStatusText,
            )
        }
        diagLog("Diag: WebSetup closed: " + reason)
    }

    /** The device's LAN IPv4 address for the setup page URL:
     *  wlan interfaces win; loopback and public addresses are
     *  never used (see pickLanIpv4). */
    private fun pickLanIpv4Address(): String {
        val candidates = ArrayList<Pair<String, String>>()
        try {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { candidates += iface.name to it }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "WebSetup address enumeration failed", e)
        }
        return pickLanIpv4(candidates) ?: "127.0.0.1"
    }

    /**
     * Fetches and re-parses the configured ICS feeds. Runs on the
     * board loop's cadence (and on demand after a settings change).
     * A successful fetch replaces the event list even when it is
     * empty and marks the state OK. On failure the previous list
     * and the OK state are kept only while the last success is
     * within BOARD_STALE_MS; past that — or when no fetch has ever
     * succeeded — the state becomes FAILED and the list is cleared,
     * so the card shows 取得失敗 instead of stale events (unlike
     * the weather board, whose fail-safe is to hide). With no feeds
     * configured the state is NOT_CONFIGURED and nothing is fetched.
     */
    /**
     * Fetches one ICS feed under the IcsFeedPolicy safety rules:
     * the address is re-validated, the host's resolved addresses
     * must all be public (a feed must never steer the fetch at the
     * home LAN or the device itself), redirects are followed
     * manually with the scheme and the resolved addresses
     * re-checked at every hop, and the body is capped at
     * IcsFeedPolicy.MAX_BODY_BYTES. Returns null on any failure.
     * Kept separate from boardHttpGet: the weather board's public
     * endpoints do not need this treatment, the user-supplied
     * calendar addresses do.
     */
    private fun fetchIcsBody(initialUrl: String): String? {
        var current = initialUrl
        var redirects = 0
        while (true) {
            if (checkIcsUrl(current) != null) return null
            val uri = try {
                java.net.URI(current)
            } catch (e: Exception) {
                return null
            }
            val host = uri.host ?: return null
            val addresses = try {
                java.net.InetAddress.getAllByName(host)
            } catch (e: Exception) {
                return null
            }
            if (addresses.isEmpty() || addresses.any { !isPublicInetAddress(it) }) {
                diagLog("Diag: Calendar fetch blocked: non-public resolution")
                return null
            }
            val conn = try {
                (java.net.URL(current).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = IcsFeedPolicy.CONNECT_TIMEOUT_MS
                    readTimeout = IcsFeedPolicy.READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", BoardUrls.BOARD_UA)
                }
            } catch (e: Exception) {
                return null
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return null
                    redirects++
                    if (redirects > IcsFeedPolicy.MAX_REDIRECTS) {
                        diagLog("Diag: Calendar fetch failed: too many redirects")
                        return null
                    }
                    current = try {
                        uri.resolve(location).toString()
                    } catch (e: Exception) {
                        return null
                    }
                    continue
                }
                if (code != 200) return null
                return conn.inputStream.use { input ->
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    var overflow = false
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > IcsFeedPolicy.MAX_BODY_BYTES) {
                            overflow = true
                            break
                        }
                        buf.write(chunk, 0, n)
                    }
                    if (overflow) null else String(buf.toByteArray(), Charsets.UTF_8)
                }
            } catch (e: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
    }

    /** Refreshes the selected calendar source(s) and republishes
     *  the merged card state. ICS fetches keep their 10-minute
     *  throttle unless forced; the device calendar is a local
     *  provider query and is re-read every time. */
    private fun refreshCalendar(force: Boolean = false) {
        val source = _state.value.calendarSource
        if (source != CalendarSource.DEVICE) refreshIcsCalendar(force)
        if (source != CalendarSource.ICS) refreshDeviceCalendar()
        publishCalendarState()
    }

    private fun refreshIcsCalendar(force: Boolean) {
        val urls = calendarIcsUrls()
        if (urls.isEmpty()) {
            icsEventsCache = emptyList()
            icsStatusCache = CalendarFetchStatus.NOT_CONFIGURED
            return
        }
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - calendarLastTryMs < 10 * 60_000L) return
        calendarLastTryMs = nowMs
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val windowStart = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val windowEnd = today.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val merged = ArrayList<CalEvent>()
        var anyOk = false
        for (url in urls) {
            val body = fetchIcsBody(url) ?: continue
            if (!body.contains("BEGIN:VCALENDAR")) {
                // Not an ICS payload (an error page, a login wall,
                // ...): counts as a failed fetch for this feed.
                diagLog("Diag: Calendar fetch failed: not an ICS body")
                continue
            }
            try {
                merged += parseIcsEvents(body, windowStart, windowEnd, zone)
                anyOk = true
            } catch (e: Exception) {
                Log.w(TAG, "Calendar ICS parse failed", e)
            }
        }
        if (anyOk) {
            calendarLastOkMs = nowMs
            icsEventsCache = mergeCalendarEvents(listOf(merged))
            icsStatusCache = CalendarFetchStatus.OK
            diagLog("Diag: Calendar ICS updated events=" + icsEventsCache.size)
        } else if (calendarLastOkMs == 0L ||
            nowMs - calendarLastOkMs > BOARD_STALE_MS
        ) {
            icsEventsCache = emptyList()
            icsStatusCache = CalendarFetchStatus.FAILED
            diagLog("Diag: Calendar fetch failed: card shows failure")
        }
    }

    /**
     * Reads today/tomorrow from the device's synced calendars via
     * CalendarProvider. Instances expands recurring events;
     * BEGIN/END are epoch instants (the provider applies each
     * event's timezone), except all-day events, which are stored
     * as UTC-midnight dates and are re-anchored to local dates
     * here so they line up with the ICS all-day form (and merge
     * de-duplication). Only visible calendars are read. Account
     * names and event titles are never logged — counts only.
     */
    private fun refreshDeviceCalendar() {
        val ctx = appContext
        if (ctx == null) {
            deviceStatusCache = DeviceCalendarStatus.FAILED
            return
        }
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            deviceEventsCache = emptyList()
            deviceStatusCache = DeviceCalendarStatus.NO_PERMISSION
            return
        }
        try {
            val resolver = ctx.contentResolver
            val calendarIds = ArrayList<Long>()
            resolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                CalendarContract.Calendars.VISIBLE + " = 1",
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    calendarIds += cursor.getLong(0)
                }
            } ?: run {
                deviceEventsCache = emptyList()
                deviceStatusCache = DeviceCalendarStatus.FAILED
                return
            }
            if (calendarIds.isEmpty()) {
                deviceEventsCache = emptyList()
                deviceStatusCache = DeviceCalendarStatus.NO_CALENDAR
                diagLog("Diag: Device calendar: no visible calendar")
                return
            }
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val windowStart = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val windowEnd = today.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(windowStart.toString())
                .appendPath(windowEnd.toString())
                .build()
            val placeholders = calendarIds.joinToString(",") { "?" }
            val events = ArrayList<CalEvent>()
            resolver.query(
                uri,
                arrayOf(
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                ),
                CalendarContract.Instances.CALENDAR_ID + " IN (" + placeholders + ")",
                calendarIds.map { it.toString() }.toTypedArray(),
                CalendarContract.Instances.BEGIN + " ASC",
            )?.use { cursor ->
                while (cursor.moveToNext() && events.size < 200) {
                    val title = cursor.getString(0)?.trim().orEmpty()
                    var beginMs = cursor.getLong(1)
                    var endMs = cursor.getLong(2)
                    val allDay = cursor.getInt(3) != 0
                    if (allDay) {
                        val utc = ZoneId.of("UTC")
                        val startDate = java.time.Instant.ofEpochMilli(beginMs)
                            .atZone(utc).toLocalDate()
                        var endDate = java.time.Instant.ofEpochMilli(endMs)
                            .atZone(utc).toLocalDate()
                        if (!endDate.isAfter(startDate)) endDate = startDate.plusDays(1)
                        beginMs = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
                        endMs = endDate.atStartOfDay(zone).toInstant().toEpochMilli()
                    }
                    if (endMs < beginMs) endMs = beginMs
                    events += CalEvent(
                        startMs = beginMs,
                        endMs = endMs,
                        summary = title.ifEmpty { "（無標題）" },
                        allDay = allDay,
                    )
                }
            } ?: run {
                deviceEventsCache = emptyList()
                deviceStatusCache = DeviceCalendarStatus.FAILED
                return
            }
            deviceEventsCache = mergeCalendarEvents(listOf(events))
            deviceStatusCache = DeviceCalendarStatus.OK
            diagLog(
                "Diag: Device calendar updated calendars=" + calendarIds.size +
                    " events=" + deviceEventsCache.size,
            )
        } catch (e: SecurityException) {
            deviceEventsCache = emptyList()
            deviceStatusCache = DeviceCalendarStatus.NO_PERMISSION
        } catch (e: Exception) {
            Log.w(TAG, "Device calendar read failed", e)
            deviceEventsCache = emptyList()
            deviceStatusCache = DeviceCalendarStatus.FAILED
        }
    }

    fun setWakeSensitivity(next: WakeSensitivity) {
        if (_state.value.wakeSensitivity == next) return
        _state.update { it.copy(wakeSensitivity = next) }
        prefs()?.edit()?.putString(KEY_WAKE_SENSITIVITY, next.name)?.apply()
        restartAudioLoop()
    }

    fun setSessionLimitSec(sec: Int) {
        if (sec !in SESSION_LIMIT_CHOICES_SEC) return
        if (_state.value.sessionLimitSec == sec) return
        _state.update { it.copy(sessionLimitSec = sec) }
        prefs()?.edit()?.putInt(KEY_SESSION_LIMIT_SEC, sec)?.apply()
    }

    fun setSilenceTimeoutSec(sec: Int) {
        val clamped = if (sec == 0) 0
            else sec.coerceIn(SILENCE_TIMEOUT_MIN_SEC, SILENCE_TIMEOUT_MAX_SEC)
        if (_state.value.silenceTimeoutSec == clamped) return
        _state.update { it.copy(silenceTimeoutSec = clamped) }
        prefs()?.edit()?.putInt(KEY_SILENCE_TIMEOUT_SEC, clamped)?.apply()
    }

    fun toggleSoftwareMicMuted() {
        setSoftwareMicMuted(!_state.value.softwareMicMuted)
    }

    /** layout33: software mic mute setter shared by the
     *  top-right mic button and the mic.set device command.
     *  The standby mic icon / talk pill follow the state, so
     *  a remote flip is visible on the device screen. */
    fun setSoftwareMicMuted(muted: Boolean) {
        if (_state.value.softwareMicMuted != muted) {
            _state.update { it.copy(softwareMicMuted = muted) }
        }
        diagLog("Diag: softwareMicMuted -> " + _state.value.softwareMicMuted)
    }

    fun setKioskEnabled(enabled: Boolean) {
        if (_state.value.kioskEnabled == enabled) return
        _state.update { it.copy(kioskEnabled = enabled) }
        prefs()?.edit()?.putBoolean(KEY_KIOSK_ENABLED, enabled)?.apply()
    }

    fun setWakeDiagLogEnabled(enabled: Boolean) {
        if (_state.value.wakeDiagLogEnabled == enabled) return
        _state.update { it.copy(wakeDiagLogEnabled = enabled) }
        prefs()?.edit()?.putBoolean(KEY_DIAG_LOG_ENABLED, enabled)?.apply()
    }

    fun setBoardEnabled(enabled: Boolean) {
        if (_state.value.boardEnabled == enabled) return
        _state.update { it.copy(boardEnabled = enabled) }
        prefs()?.edit()?.putBoolean(KEY_BOARD_ENABLED, enabled)?.apply()
        diagLog("Diag: Board enabled -> " + enabled)
        if (enabled) {
            launchBoardRefresh()
        }
    }

    /** One-shot board refresh (cancels any in-flight event refresh). */
    private fun launchBoardRefresh() {
        boardRefreshJob?.cancel()
        boardRefreshJob = scope.launch {
            try {
                refreshBoard()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Board refresh failed", e)
            }
        }
    }

    // ---- Board region selection (settings cycles) ----

    /** Applies a new region: persist, drop the old region's data, refresh. */
    private fun applyBoardRegion(region: BoardRegion?) {
        _state.update { it.copy(boardRegion = region, board = BoardSnapshot()) }
        publishedWarnings = ActiveWarnings()
        pendingWarningSig = null
        persistBoardRegion(region)
        diagLog(
            "Diag: Board region -> " + (region?.let {
                "pref=${it.prefCode}(${it.prefName}) area=${it.areaCode}(${it.areaName}) " +
                    "city=${it.cityCode}(${it.cityName})"
            } ?: "not selected")
        )
        launchBoardRefresh()
    }

    fun cycleBoardRegionPref() {
        val options = _state.value.boardPrefOptions
        if (options.isEmpty()) {
            diagLog("Diag: Board region pref cycle ignored (options not loaded)")
            launchBoardRefresh()
            return
        }
        val current = _state.value.boardRegion
        val idx = options.indexOfFirst { it.code == current?.prefCode }
        // Cycle order: not selected -> options[0] -> ... -> last -> not selected.
        val next: RegionOption? = when {
            idx < 0 && current == null -> options.first()
            idx < 0 -> options.first()
            idx + 1 < options.size -> options[idx + 1]
            else -> null
        }
        selectBoardRegionPref(next)
    }

    /** Selects a prefecture from the settings list (null = not
     *  selected). Area/city reset to the first candidates, the
     *  same defaults the old cycle button used. */
    fun selectBoardRegionPref(option: RegionOption?) {
        if (option == null) {
            if (_state.value.boardRegion != null) applyBoardRegion(null)
            return
        }
        val intl = intlCityByPrefCode(option.code)
        if (intl != null) {
            applyBoardRegion(
                BoardRegion(
                    prefCode = option.code,
                    prefName = option.name,
                    areaCode = option.code,
                    areaName = "",
                    cityCode = intl.code,
                    cityName = L10n.t(intl.nameZh, intl.nameJa, intl.nameEn),
                    lat = intl.lat,
                    lon = intl.lon,
                )
            )
            return
        }
        val master = areaMasterCache
        val areas = master?.officeAreas?.get(option.code).orEmpty()
        val area = areas.firstOrNull() ?: RegionOption(option.code, option.name)
        val cities = master?.areaCities?.get(area.code).orEmpty()
        val city = cities.firstOrNull() ?: RegionOption("", "")
        applyBoardRegion(
            BoardRegion(
                prefCode = option.code,
                prefName = option.name,
                areaCode = area.code,
                areaName = area.name,
                cityCode = city.code,
                cityName = city.name,
            )
        )
    }

    /** Area candidates for the current prefecture, straight from
     *  the area master when loaded so the settings list is correct
     *  immediately after a prefecture change (state options only
     *  refresh with the next board fetch). */
    fun boardAreaOptionsForCurrent(): List<RegionOption> {
        val current = _state.value.boardRegion ?: return emptyList()
        if (current.isInternational) return listOf(RegionOption(current.areaCode, current.prefName))
        return areaMasterCache?.officeAreas?.get(current.prefCode)
            ?: _state.value.boardAreaOptions
    }

    /** City candidates for the current forecast area; see
     *  [boardAreaOptionsForCurrent]. */
    fun boardCityOptionsForCurrent(): List<RegionOption> {
        val current = _state.value.boardRegion ?: return emptyList()
        if (current.isInternational) return listOf(RegionOption(current.cityCode, current.cityName))
        return areaMasterCache?.areaCities?.get(current.areaCode)
            ?: _state.value.boardCityOptions
    }

    /** Kicks a board refresh when the region candidate lists have
     *  not been loaded yet (settings list opened too early). */
    fun ensureBoardRegionOptions() {
        if (_state.value.boardPrefOptions.isEmpty()) launchBoardRefresh()
    }

    fun cycleBoardRegionArea() {
        val current = _state.value.boardRegion ?: return
        val options = _state.value.boardAreaOptions.ifEmpty {
            areaMasterCache?.officeAreas?.get(current.prefCode).orEmpty()
        }
        if (options.size < 2) return
        val idx = options.indexOfFirst { it.code == current.areaCode }
        selectBoardRegionArea(options[(idx + 1) % options.size])
    }

    /** Selects a forecast area from the settings list; the city
     *  resets to that area's first candidate. */
    fun selectBoardRegionArea(option: RegionOption) {
        val current = _state.value.boardRegion ?: return
        val cities = areaMasterCache?.areaCities?.get(option.code).orEmpty()
        val city = cities.firstOrNull() ?: RegionOption("", "")
        applyBoardRegion(
            current.copy(
                areaCode = option.code,
                areaName = option.name,
                cityCode = city.code,
                cityName = city.name,
                lat = 0.0,
                lon = 0.0,
            )
        )
    }

    fun cycleBoardRegionCity() {
        val current = _state.value.boardRegion ?: return
        val options = _state.value.boardCityOptions
        if (options.size < 2) return
        val idx = options.indexOfFirst { it.code == current.cityCode }
        selectBoardRegionCity(options[(idx + 1) % options.size])
    }

    /** Selects a municipality from the settings list. */
    fun selectBoardRegionCity(option: RegionOption) {
        val current = _state.value.boardRegion ?: return
        applyBoardRegion(
            current.copy(
                cityCode = option.code,
                cityName = option.name,
                lat = 0.0,
                lon = 0.0,
            )
        )
    }

    // Diagnostic logging helper. Event/transition points only;
    // unconditional error logs do not go through here. (The
    // persisted wakeDiagLogEnabled flag still gates it; the
    // settings toggle that used to flip it was replaced by the
    // detection log viewer, and the flag defaults to on.)
    fun diagLog(message: String) {
        if (!_state.value.wakeDiagLogEnabled) return
        try {
            Log.i(TAG, message)
        } catch (_: Exception) {
        }
    }

    // ---- Detection event log ----
    // Always-on ring recording of wake-word detections and
    // call starts/ends into a small file (see
    // DetectionLogPolicy for the format and the cap). This is
    // the persistent counterpart of the logcat Diag output
    // above: logcat rotates within minutes, this file is what
    // the settings viewer and the web download serve.

    private fun detectionLogFile(): File? =
        appContext?.let { File(it.filesDir, DETECTION_LOG_FILE) }

    private fun wakeSensitivityLabel(): String = when (_state.value.wakeSensitivity) {
        WakeSensitivity.LOW -> "低"
        WakeSensitivity.HIGH -> "高"
        else -> "標準"
    }

    /** Appends one line to the detection log (with the cap
     *  trim). Event-rate only — a few lines per call — and
     *  fully guarded: a logging failure must never disturb
     *  detection or a call. */
    private fun appendDetectionLog(line: String) {
        try {
            synchronized(detectionLogLock) {
                val file = detectionLogFile() ?: return
                val current = if (file.isFile) file.readText() else ""
                file.writeText(DetectionLogPolicy.appended(current, line))
            }
        } catch (_: Exception) {
        }
    }

    /** layout33: record a caught exception (UI render, clock
     *  tick, command, uncaught) into the detection log with a
     *  short stack trace, so a crash that used to vanish with
     *  the process is diagnosable on-device from the settings
     *  log viewer. Fully guarded; never throws. */
    fun recordCrash(where: String, throwable: Throwable) {
        try {
            val trace = throwable.stackTraceToString()
                .lineSequence().take(12).joinToString(" | ")
                .take(1_500)
            appendDetectionLog(
                "CRASH " + java.time.LocalDateTime.now() +
                    " where=" + where + " " +
                    throwable.javaClass.simpleName + ": " +
                    (throwable.message ?: "") + " " + trace,
            )
        } catch (_: Exception) {
        }
    }

    @Volatile
    private var crashHandlerInstalled = false

    /** layout33: last-resort uncaught-exception capture. The
     *  layout32 process died shortly after connecting with no
     *  on-device trace; record the stack into the detection
     *  log, then delegate to the previous handler so Android
     *  still treats it as a crash (no silent swallowing). */
    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                recordCrash("uncaught:" + thread.name, throwable)
            } catch (_: Exception) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    /** The whole detection log, oldest first ("" while
     *  nothing has been recorded yet). */
    fun detectionLogText(): String = try {
        synchronized(detectionLogLock) {
            val file = detectionLogFile()
            if (file != null && file.isFile) file.readText() else ""
        }
    } catch (_: Exception) {
        ""
    }

    fun detectionLogSizeBytes(): Long = try {
        detectionLogFile()?.takeIf { it.isFile }?.length() ?: 0L
    } catch (_: Exception) {
        0L
    }

    private fun recordCallStart(source: String, callVideo: Boolean) {
        callLogStartMs = System.currentTimeMillis()
        appendDetectionLog(
            DetectionLogPolicy.callStartLine(
                callLogStartMs,
                source,
                if (callVideo) "video" else "audio",
                wakeSensitivityLabel(),
            ),
        )
    }

    /** Writes the CALL_END line for the call [recordCallStart]
     *  opened, if any. [maxRms] is passed only by the
     *  false-accept watchdog, whose end line carries the
     *  loudest input the call ever saw. */
    private fun recordCallEnd(reason: String, maxRms: Int? = null) {
        val startMs = callLogStartMs
        if (startMs <= 0L) return
        callLogStartMs = 0L
        val nowMs = System.currentTimeMillis()
        appendDetectionLog(
            DetectionLogPolicy.callEndLine(
                nowMs,
                reason,
                ((nowMs - startMs) / 1000L).coerceAtLeast(0L),
                maxRms,
            ),
        )
    }

    /** Disarms the false-accept watchdog for [callGen]: a
     *  real exchange is under way (the server is working on
     *  the user's request, or a second response — a reply,
     *  not the greeting — has started), so the call must not
     *  be auto-hung-up even if the mic never crossed the
     *  voice-level threshold (quiet voice / low mic gain). */
    private fun disarmFalseAcceptWatchdog(callGen: Long) {
        if (falseAcceptProbeGen == callGen && falseAcceptProbe != null) {
            diagLog("Diag: False-accept watchdog disarmed (real exchange)")
            falseAcceptProbe = null
            falseAcceptProbeGen = 0L
        }
    }

    /** Mirrors the SDK silence timer's question detection:
     *  a reply ending in a question gets double the silence
     *  allowance (capped), as the old 15s -> 30s did. */
    private fun isQuestionReply(text: String): Boolean {
        val end = text.trimEnd { it.isWhitespace() || it in "。.!！…」』）”" }
        return end.endsWith('?') || end.endsWith('？') || end.endsWith("ですか") ||
            end.endsWith("ますか") || end.endsWith("しょうか") ||
            end.endsWith("嗎") || end.endsWith("呢")
    }

    fun toggleNightDim() {
        setNightDim(!_state.value.nightDimEnabled, manual = true)
    }

    /** layout33 night schedule: the last scheduled on/off value
     *  the auto switch applied (null = not yet evaluated). A
     *  manual toggle only changes [EchoMuseUiState.nightDimEnabled]
     *  and leaves this untouched, so the manual state wins until
     *  the schedule value itself flips at the next start/end
     *  edge — then automation takes over again. */
    @Volatile
    private var nightScheduleApplied: Boolean? = null
    private var nightScheduleJob: Job? = null

    /** Is [nowMin] (minutes of day) inside the night window?
     *  The window may wrap past midnight (23:00-07:00). Equal
     *  start/end means an empty window (never auto-on). */
    internal fun nightWindowContains(nowMin: Int, startMin: Int, endMin: Int): Boolean =
        when {
            startMin == endMin -> false
            startMin < endMin -> nowMin in startMin until endMin
            else -> nowMin >= startMin || nowMin < endMin
        }

    fun setNightDim(enabled: Boolean, manual: Boolean = false) {
        if (_state.value.nightDimEnabled != enabled) {
            _state.update { it.copy(nightDimEnabled = enabled) }
        }
        diagLog(
            "Diag: Night dim -> " + if (enabled) "ON" else "OFF" +
                if (manual) " (manual)" else " (schedule)",
        )
    }

    fun setNightScheduleEnabled(enabled: Boolean) {
        prefs()?.edit()?.putBoolean(KEY_NIGHT_SCHEDULE_ENABLED, enabled)?.apply()
        _state.update { it.copy(nightScheduleEnabled = enabled) }
        // Re-evaluate immediately so turning automation on
        // applies the current window state right away.
        nightScheduleApplied = null
        applyNightSchedule()
        diagLog("Diag: Night schedule -> " + if (enabled) "ON" else "OFF")
    }

    fun setNightStartMin(minutes: Int) {
        val clamped = minutes.coerceIn(0, 1439)
        prefs()?.edit()?.putInt(KEY_NIGHT_START_MIN, clamped)?.apply()
        _state.update { it.copy(nightStartMin = clamped) }
        nightScheduleApplied = null
        applyNightSchedule()
    }

    fun setNightEndMin(minutes: Int) {
        val clamped = minutes.coerceIn(0, 1439)
        prefs()?.edit()?.putInt(KEY_NIGHT_END_MIN, clamped)?.apply()
        _state.update { it.copy(nightEndMin = clamped) }
        nightScheduleApplied = null
        applyNightSchedule()
    }

    /** Applies the schedule if its value changed since the last
     *  evaluation (edge-triggered, so manual toggles in between
     *  are respected). No-op while automation is off. */
    private fun applyNightSchedule() {
        val st = _state.value
        if (!st.nightScheduleEnabled) return
        val now = java.time.LocalTime.now()
        val scheduled = nightWindowContains(
            now.hour * 60 + now.minute, st.nightStartMin, st.nightEndMin,
        )
        if (nightScheduleApplied == scheduled) return
        nightScheduleApplied = scheduled
        setNightDim(scheduled)
    }

    private fun ensureNightScheduleLoop() {
        if (nightScheduleJob?.isActive == true) return
        nightScheduleJob = scope.launch {
            while (isActive) {
                try {
                    applyNightSchedule()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "night schedule tick failed", e)
                    recordCrash("night-schedule", e)
                }
                delay(20_000L)
            }
        }
    }

    /** layout25: top-right camera toggle. Turning it on is the
     *  only path that may lead to the camera opening; the UI
     *  asks for the CAMERA permission first and only calls this
     *  with true once granted. Turning it off also closes any
     *  open preview. */
    fun setCameraEnabled(enabled: Boolean) {
        prefs()?.edit()?.putBoolean(KEY_CAMERA_ENABLED, enabled)?.apply()
        _state.update { it.copy(cameraEnabled = enabled) }
        diagLog("Diag: Camera toggle " + if (enabled) "ON" else "OFF")
        if (!enabled && _state.value.cameraPreviewActive) {
            scope.launch { closeCameraPreview("toggle_off") }
        }
        if (!enabled && _state.value.securityActive) {
            stopSecurityMode("camera_off")
        }
        if (!enabled && remoteBursting) {
            // layout29: turning the camera off (on device or
            // remotely) stops a remote burst at the next shot.
            remoteCancelRequested = true
        }
        showCameraStatus(
            if (enabled) L10n.t("鏡頭已開啟：說「看一下」就會出現預覽", "カメラON：「見て」と言うとプレビューが出るよ", "Camera ON: say \"look\" to open the preview")
            else "鏡頭已關閉",
            3_000L,
        )
    }

    /** layout28: quality step for the normal snapshot photo
     *  (settings row / web setup page). */
    fun setPhotoQuality(quality: PhotoQuality) {
        if (_state.value.photoQuality == quality) return
        prefs()?.edit()?.putString(KEY_CAMERA_PHOTO_QUALITY, quality.name)?.apply()
        _state.update { it.copy(photoQuality = quality) }
        diagLog("Diag: Photo quality -> " + quality.name)
    }

    /** layout34/35: speak the reply to a normal snapshot
     *  photo on the device (Muse-voice MP3 via sound.play,
     *  speech.say TTS as fallback). Turning it off mid-speech
     *  stops the current playback at once. */
    fun setPhotoReplySpeechEnabled(enabled: Boolean) {
        if (_state.value.photoReplySpeechEnabled == enabled) return
        prefs()?.edit()?.putBoolean(KEY_PHOTO_REPLY_SPEECH_ENABLED, enabled)?.apply()
        _state.update { it.copy(photoReplySpeechEnabled = enabled) }
        if (!enabled) {
            stopPhotoReplySpeech("setting_off")
            // layout35: the photo reply is normally an MP3
            // played via sound.play, so stop that player too.
            closeSoundPlayer()
        }
        diagLog("Diag: Photo reply speech -> " + if (enabled) "ON" else "OFF")
    }

    /** UI language switch (Traditional Chinese / Japanese /
     *  English), persisted. Anniversary items are
     *  language-specific, so the cached snapshot is dropped
     *  and refetched in the new language; the board refreshes
     *  so headings/precip text re-render in it too. */
    fun setUiLang(lang: L10n.Lang) {
        if (_state.value.uiLang == lang) return
        L10n.lang = lang
        prefs()?.edit()?.putString(KEY_UI_LANG, L10n.code(lang))?.apply()
        try {
            deviceTts?.setLanguage(L10n.locale())
        } catch (_: Exception) {
        }
        _state.update {
            it.copy(
                uiLang = lang,
                anniversaries = AnniversarySnapshot(),
                // layout37: the default main-chat label
                // (メイン / Main) follows the UI language;
                // user-defined labels stay as-is.
                destLabel = DestinationPolicy.displayLabel(selectedDestination()),
            )
        }
        diagLog("Diag: UI language -> " + L10n.code(lang))
        scope.launch {
            try {
                if (_state.value.boardEnabled) refreshAnniversaries()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Anniversary refresh after language switch failed", e)
            }
        }
        launchBoardRefresh()
    }

    /** layout28: quality step for the future security burst
     *  photos, independent of [setPhotoQuality]. Stored now so
     *  the burst feature reads it when it lands. */
    fun setBurstPhotoQuality(quality: PhotoQuality) {
        if (_state.value.burstPhotoQuality == quality) return
        prefs()?.edit()?.putString(KEY_CAMERA_BURST_QUALITY, quality.name)?.apply()
        _state.update { it.copy(burstPhotoQuality = quality) }
        diagLog("Diag: Burst photo quality -> " + quality.name)
    }

    /** layout28/29: remote-capture quality / burst settings
     *  (read by camera.remote; independent of the normal
     *  snapshot and the security burst). */
    fun setRemotePhotoQuality(quality: PhotoQuality) {
        if (_state.value.remotePhotoQuality == quality) return
        prefs()?.edit()?.putString(KEY_CAMERA_REMOTE_QUALITY, quality.name)?.apply()
        _state.update { it.copy(remotePhotoQuality = quality) }
        diagLog("Diag: Remote photo quality -> " + quality.name)
    }

    fun setRemoteBurstCount(count: Int) {
        val clamped = count.coerceIn(BURST_COUNT_MIN, BURST_COUNT_MAX)
        if (_state.value.remoteBurstCount == clamped) return
        prefs()?.edit()?.putInt(KEY_REMOTE_BURST_COUNT, clamped)?.apply()
        _state.update { it.copy(remoteBurstCount = clamped) }
    }

    fun setRemoteBurstIntervalTenths(tenths: Int) {
        val clamped = tenths.coerceIn(BURST_INTERVAL_MIN_TENTHS, BURST_INTERVAL_MAX_TENTHS)
        if (_state.value.remoteBurstIntervalTenths == clamped) return
        prefs()?.edit()?.putInt(KEY_REMOTE_BURST_INTERVAL_TENTHS, clamped)?.apply()
        _state.update { it.copy(remoteBurstIntervalTenths = clamped) }
    }

    fun setBurstCount(count: Int) {
        val clamped = count.coerceIn(BURST_COUNT_MIN, BURST_COUNT_MAX)
        if (_state.value.burstCount == clamped) return
        prefs()?.edit()?.putInt(KEY_BURST_COUNT, clamped)?.apply()
        _state.update { it.copy(burstCount = clamped) }
    }

    fun setBurstIntervalTenths(tenths: Int) {
        val clamped = tenths.coerceIn(BURST_INTERVAL_MIN_TENTHS, BURST_INTERVAL_MAX_TENTHS)
        if (_state.value.burstIntervalTenths == clamped) return
        prefs()?.edit()?.putInt(KEY_BURST_INTERVAL_TENTHS, clamped)?.apply()
        _state.update { it.copy(burstIntervalTenths = clamped) }
    }

    fun setSecurityStartDelayMin(minutes: Int) {
        val clamped = minutes.coerceIn(0, SECURITY_START_DELAY_MAX_MIN)
        if (_state.value.securityStartDelayMin == clamped) return
        prefs()?.edit()?.putInt(KEY_SECURITY_START_DELAY_MIN, clamped)?.apply()
        _state.update { it.copy(securityStartDelayMin = clamped) }
    }

    /** Alarm on/off is a first-class setting: off means the
     *  burst is captured and sent silently (pet watching). */
    fun setSecurityAlarmEnabled(enabled: Boolean) {
        if (_state.value.securityAlarmEnabled == enabled) return
        prefs()?.edit()?.putBoolean(KEY_SECURITY_ALARM_ENABLED, enabled)?.apply()
        _state.update { it.copy(securityAlarmEnabled = enabled) }
        if (!enabled) stopSecurityAlarm()
        diagLog("Diag: Security alarm -> " + if (enabled) "ON" else "OFF")
    }

    fun setSecuritySensitivity(sensitivity: Int) {
        val clamped = sensitivity.coerceIn(SECURITY_SENSITIVITY_MIN, SECURITY_SENSITIVITY_MAX)
        if (_state.value.securitySensitivity == clamped) return
        prefs()?.edit()?.putInt(KEY_SECURITY_SENSITIVITY, clamped)?.apply()
        _state.update { it.copy(securitySensitivity = clamped) }
        CameraController.setMotionSensitivity(clamped)
    }

    fun setSecurityCooldownSec(sec: Int) {
        val clamped = sec.coerceIn(SECURITY_COOLDOWN_MIN_SEC, SECURITY_COOLDOWN_MAX_SEC)
        if (_state.value.securityCooldownSec == clamped) return
        prefs()?.edit()?.putInt(KEY_SECURITY_COOLDOWN_SEC, clamped)?.apply()
        _state.update { it.copy(securityCooldownSec = clamped) }
    }

    fun setSecurityDailyLimit(limit: Int) {
        val clamped = limit.coerceIn(SECURITY_DAILY_LIMIT_MIN, SECURITY_DAILY_LIMIT_MAX)
        if (_state.value.securityDailyLimit == clamped) return
        prefs()?.edit()?.putInt(KEY_SECURITY_DAILY_LIMIT, clamped)?.apply()
        _state.update { it.copy(securityDailyLimit = clamped) }
    }

    private var cameraStatusJob: Job? = null

    /** Shows the camera banner line for [holdMs] (0 = until
     *  replaced), then clears it if nothing newer replaced it. */
    private fun showCameraStatus(text: String, holdMs: Long) {
        _state.update { it.copy(cameraStatusText = text) }
        cameraStatusJob?.cancel()
        if (holdMs > 0) {
            cameraStatusJob = scope.launch {
                delay(holdMs)
                _state.update {
                    if (it.cameraStatusText == text) it.copy(cameraStatusText = "") else it
                }
            }
        }
    }

    private var remoteStatusJob: Job? = null

    /** layout29: remote-operation banner, shown over the
     *  security/camera banners (see MainActivity) so remote
     *  camera use is always visible on the device screen. */
    private fun showRemoteStatus(text: String, holdMs: Long) {
        _state.update { it.copy(remoteStatusText = text) }
        remoteStatusJob?.cancel()
        if (holdMs > 0) {
            remoteStatusJob = scope.launch {
                delay(holdMs)
                _state.update {
                    if (it.remoteStatusText == text) it.copy(remoteStatusText = "") else it
                }
            }
        }
    }

    private var speechStatusJob: Job? = null

    /** layout34: read-aloud banner (読み上げ中), shown over
     *  every other banner while speech.say is speaking. */
    private fun showSpeechStatus(text: String, holdMs: Long) {
        _state.update { it.copy(speechStatusText = text) }
        speechStatusJob?.cancel()
        if (holdMs > 0) {
            speechStatusJob = scope.launch {
                delay(holdMs)
                _state.update {
                    if (it.speechStatusText == text) it.copy(speechStatusText = "") else it
                }
            }
        }
    }

    private var cameraPreviewTimeoutJob: Job? = null

    private suspend fun closeCameraPreview(reason: String) {
        cameraPreviewTimeoutJob?.cancel()
        cameraPreviewTimeoutJob = null
        CameraController.close()
        _state.update { it.copy(cameraPreviewActive = false) }
        diagLog("Diag: Camera preview closed ($reason)")
    }

    private fun cameraOffFailure(): CommandFailure {
        showCameraStatus(L10n.t("要先開啟鏡頭才能用喔（右上角的鏡頭按鈕）", "カメラをオンにしないと使えないよ（右上のカメラボタン）", "Turn the camera on first (top-right camera button)"), 5_000L)
        return CommandFailure(
            "camera_off",
            "鏡頭目前是關閉的。不要默默結束，也不要擅自開啟；請先向使用者確認：「鏡頭現在是關的，要幫你打開嗎？」使用者同意後，用 camera.enable 開啟，再繼續原本的操作。也請告訴使用者，他也可以自己按裝置右上角的鏡頭按鈕（橫向畫面時點一下螢幕就會出現）。",
        )
    }

    private fun requireCameraOn() {
        if (!_state.value.cameraEnabled) throw cameraOffFailure()
        val ctx = appContext
        if (ctx == null ||
            ctx.checkSelfPermission(android.Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            showCameraStatus(L10n.t("還沒有鏡頭權限喔。請從右上角的鏡頭按鈕開啟", "カメラの許可がないよ。右上のカメラボタンからオンにしてね", "No camera permission. Turn it on with the top-right camera button"), 5_000L)
            throw CommandFailure(
                "camera_permission",
                "沒有鏡頭權限。請告訴使用者，請他按右上角的鏡頭按鈕來允許權限。",
            )
        }
    }

    /** Stage 1 of 「Muse見て」: open the front-camera preview
     *  overlay so the user can frame what they want to show.
     *  Auto-closes after 60s without a shutter/cancel. */
    private suspend fun cameraPreviewCommand(): JSONObject {
        requireCameraOn()
        if (_state.value.securityActive) {
            showCameraStatus(L10n.t("防犯模式進行中喔。請先結束它", "防犯モード中だよ。先に終了してね", "Security mode is on. Stop it first"), 4_000L)
            throw CommandFailure(
                "security_active",
                "因為防犯模式進行中，無法開啟預覽。請告訴使用者先結束防犯模式。",
            )
        }
        val ctx = appContext ?: throw CommandFailure("camera_error", "無法開啟鏡頭")
        if (!_state.value.cameraPreviewActive) {
            // Flip the state first so the UI builds the overlay
            // and binds its TextureView surface; the controller
            // waits for that surface before opening the camera.
            _state.update { it.copy(cameraPreviewActive = true) }
            try {
                CameraController.openPreview(ctx)
            } catch (e: Exception) {
                _state.update { it.copy(cameraPreviewActive = false) }
                showCameraStatus(L10n.t("鏡頭開不起來", "カメラを開けなかったよ", "Could not open the camera"), 4_000L)
                throw CommandFailure("camera_error", "無法開啟鏡頭: ${e.message}")
            }
            diagLog("Diag: Camera preview opened")
        }
        showCameraStatus(L10n.t("● 鏡頭使用中：說「拍一下」拍照，說「取消」關閉", "● カメラ使用中：「撮って」で撮影、「やめて」で閉じるよ", "● Camera in use: say \"take it\" to shoot, \"stop\" to close"), 0L)
        cameraPreviewTimeoutJob?.cancel()
        cameraPreviewTimeoutJob = scope.launch {
            delay(60_000L)
            if (_state.value.cameraPreviewActive) {
                closeCameraPreview("timeout")
                showCameraStatus(L10n.t("已關閉預覽", "プレビューを閉じたよ", "Preview closed"), 3_000L)
            }
        }
        return JSONObject()
            .put("preview", true)
            .put("note", "預覽顯示中。使用者再說一次「拍一下」就呼叫 camera.snapshot，說「取消」就呼叫 camera.cancel。")
    }

    /** Stage 2: shutter + send the photo to the current
     *  destination chat as an image message. Works from the
     *  open preview, or as a one-shot when no preview is up. */
    private suspend fun cameraSnapshotCommand(
        session: LinkSession,
        params: JSONObject,
    ): JSONObject {
        requireCameraOn()
        val ctx = appContext ?: throw CommandFailure("camera_error", "無法開啟鏡頭")
        val caption = params.optString("message", "").trim().take(500)
        cameraPreviewTimeoutJob?.cancel()
        cameraPreviewTimeoutJob = null
        showCameraStatus(L10n.t("● 拍照囉…", "● 撮るよ…", "● Taking photo…"), 0L)
        val photo = try {
            CameraController.captureAndClose(ctx, _state.value.photoQuality)
        } catch (e: Exception) {
            _state.update { it.copy(cameraPreviewActive = false) }
            showCameraStatus(L10n.t("拍照失敗了", "撮影に失敗しちゃった", "Photo failed"), 4_000L)
            throw CommandFailure("camera_error", "拍照失敗: ${e.message}")
        }
        _state.update { it.copy(cameraPreviewActive = false) }
        showCameraStatus(L10n.t("正在傳送照片…", "写真を送信中…", "Sending photo…"), 0L)
        val dest = selectedDestination()
        val message = caption.ifEmpty {
            "（這是用 Kiosk Muse 前鏡頭拍的照片，請看完後回答）"
        }
        try {
            session.sendImage(
                photo.jpeg,
                "image/jpeg",
                dest?.id,
                message,
                "kiosk-muse-camera.jpg",
                false,
            )
        } catch (e: Exception) {
            showCameraStatus(L10n.t("照片傳送失敗了", "写真の送信に失敗しちゃった", "Photo send failed"), 4_000L)
            throw CommandFailure("camera_send_error", "照片傳送失敗: ${e.message}")
        }
        showCameraStatus(L10n.t("照片送出囉", "写真を送ったよ", "Photo sent"), 3_000L)
        diagLog(
            "Diag: Camera photo sent " + photo.width + "x" + photo.height +
                " bytes=" + photo.jpeg.size + " reduced=" + photo.wasReduced +
                " quality=" + _state.value.photoQuality.name +
                " dest=" + (DestinationPolicy.displayLabel(dest)),
        )
        return JSONObject()
            .put("sent", true)
            .put("width", photo.width)
            .put("height", photo.height)
            .put("bytes", photo.jpeg.size)
            .put("destination", DestinationPolicy.displayLabel(dest))
            .put("note", "照片已以圖片訊息傳送到目前的目的地聊天。請看聊天裡收到的圖片後回答。" +
                    "回覆不只寫在目的地聊天裡；如果 camera.status 的 photo_reply_speech_enabled 是 ON，" +
                    "請用你自己的 Muse 聲音（default，不要指定 Aria 等其他聲音）製作繁體中文 MP3（標準速度 100），用 sound.play 在裝置上播放" +
                    "（512KiB、30 秒以內；回覆較長時只唸簡短摘要。只有失敗時才改用 speech.say）。" +
                    "如果使用者說「查一下」，不要只描述外觀就結束；能辨識出商品名、型號或文字時請搜尋，價格、連結、來源放進聊天，語音只唸簡短結果。" +
                    "通話那一側的 Muse 收不到照片和回覆。防犯連拍與遠端拍攝的回覆不要朗讀。")
    }

    /** 「やめて」: close the preview without a photo. */
    private suspend fun cameraCancelCommand(): JSONObject {
        val wasOpen = _state.value.cameraPreviewActive
        closeCameraPreview("cancel")
        if (wasOpen) showCameraStatus(L10n.t("已關閉預覽", "プレビューを閉じたよ", "Preview closed"), 2_500L)
        return JSONObject().put("preview", false).put("was_open", wasOpen)
    }

    // ---- layout29 remote camera operation ----
    // camera.remote captures a silent burst on request from
    // another device / the main chat (「部屋の写真送って」),
    // whether or not security mode is on; camera.enable /
    // camera.set_enabled flip the camera toggle remotely
    // (with an on-screen banner, and only once the CAMERA
    // permission has been granted on the device);
    // camera.status reports the real settings/state so Muse
    // answers from values, not guesses. A remote burst and
    // a security burst never run at the same time: whichever
    // claims first wins, the other is rejected (remote) or
    // deferred to the next motion (security).
    @Volatile
    private var remoteBursting: Boolean = false
    @Volatile
    private var remoteCancelRequested: Boolean = false
    private val burstClaimLock = Any()

    /**
     * camera.enable / camera.set_enabled: flip the camera
     * toggle from another device. Enabling is only possible
     * once the CAMERA permission is already granted on the
     * device (a remote command cannot answer the permission
     * dialog); without it this fails with camera_permission
     * and an on-screen note. Every remote flip is shown on
     * the device screen, and the camera button turns red
     * while on, exactly like a local tap.
     */
    private fun cameraSetEnabledCommand(enabled: Boolean): JSONObject {
        val wasEnabled = _state.value.cameraEnabled
        if (enabled) {
            val ctx = appContext
            if (ctx == null ||
                ctx.checkSelfPermission(android.Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                showRemoteStatus(
                    L10n.t("📷 想遠端開啟鏡頭，但需要先在裝置上允許一次喔", "📷 遠隔でカメラをオンにしようとしたけど、端末で一度許可が必要だよ", "📷 Remote camera-on needs one-time permission on the device"),
                    6_000L,
                )
                throw CommandFailure(
                    "camera_permission",
                    "因為鏡頭權限尚未允許，無法遠端開啟。" +
                        "請告訴使用者，請他按裝置右上角的鏡頭按鈕允許一次。" +
                        "允許之後，之後就能遠端開啟了。",
                )
            }
            if (!wasEnabled) setCameraEnabled(true)
            showRemoteStatus(L10n.t("📷 已遠端開啟鏡頭", "📷 遠隔でカメラをオンにしました", "📷 Camera turned on remotely"), 8_000L)
            diagLog("Diag: Camera enabled remotely (was=" + wasEnabled + ")")
            return JSONObject()
                .put("camera_enabled", true)
                .put("was_enabled", wasEnabled)
                .put(
                    "note",
                    "已遠端開啟鏡頭（裝置畫面上也已顯示）。" +
                        "接著可以用 camera.remote 遠端拍攝，或用 security.start 開始防犯模式。",
                )
        }
        val wasSecurityActive = _state.value.securityActive
        if (wasEnabled) setCameraEnabled(false)
        showRemoteStatus(L10n.t("📷 已遠端關閉鏡頭", "📷 遠隔でカメラをオフにしました", "📷 Camera turned off remotely"), 6_000L)
        diagLog("Diag: Camera disabled remotely (was=" + wasEnabled + ")")
        return JSONObject()
            .put("camera_enabled", false)
            .put("was_enabled", wasEnabled)
            .put("security_stopped", wasSecurityActive)
            .put(
                "note",
                "已遠端關閉鏡頭（裝置畫面上也已顯示）。" +
                    if (wasSecurityActive) "防犯模式也已結束。" else "",
            )
    }

    /**
     * camera.remote: silent burst capture requested from
     * another device / the main chat, using the remote
     * quality / count / interval settings (count and
     * interval_seconds may override per request). Works
     * with security mode off (own camera session, closed
     * afterwards), while it is waiting to arm (own session;
     * arming waits for the burst), and while it is watching
     * (borrows the watch session, monitoring continues).
     * An open preview is closed first. No alarm voice.
     * Fails with camera_off / camera_permission while the
     * toggle is off or permission is missing — enable first
     * with camera.enable (two steps, never auto-enabled).
     */
    private suspend fun cameraRemoteCommand(
        session: LinkSession,
        params: JSONObject,
    ): JSONObject {
        requireCameraOn()
        val ctx = appContext ?: throw CommandFailure("camera_error", "無法開啟鏡頭")
        val st = _state.value
        val count = if (params.has("count")) {
            params.optInt("count", st.remoteBurstCount)
                .coerceIn(BURST_COUNT_MIN, BURST_COUNT_MAX)
        } else {
            st.remoteBurstCount
        }
        val intervalMs = if (params.has("interval_seconds")) {
            (params.optDouble("interval_seconds", st.remoteBurstIntervalTenths / 10.0)
                .coerceIn(0.5, 10.0) * 1_000).toLong()
        } else {
            st.remoteBurstIntervalTenths * 100L
        }
        val caption = params.optString("message", "").trim().take(500)
        synchronized(burstClaimLock) {
            if (remoteBursting || securityBursting) {
                showRemoteStatus(L10n.t("📷 正在拍照，請稍等一下", "📷 撮影中だよ。少し待ってね", "📷 Capturing… please wait"), 4_000L)
                throw CommandFailure(
                    "camera_busy",
                    "另一個拍攝（遠端拍攝或防犯模式連拍）正在進行中。請稍等一下再重試。",
                )
            }
            remoteBursting = true
            remoteCancelRequested = false
        }
        var sent = 0
        var cancelled = false
        var partialError: String? = null
        var borrowed = false
        var openedOwn = false
        var previewClosed = false
        try {
            if (_state.value.cameraPreviewActive) {
                closeCameraPreview("remote_capture")
                previewClosed = true
            }
            borrowed = CameraController.securityOpen
            if (!borrowed) {
                try {
                    CameraController.openRemote(ctx)
                    openedOwn = true
                } catch (e: Exception) {
                    // The security watch armed in the meantime:
                    // borrow its session instead of failing.
                    if (CameraController.securityOpen) {
                        borrowed = true
                    } else {
                        showRemoteStatus(L10n.t("📷 遠端拍攝：鏡頭開不起來", "📷 遠隔撮影：カメラを開けなかったよ", "📷 Remote capture: could not open the camera"), 4_000L)
                        throw CommandFailure(
                            "camera_error",
                            "遠端拍攝無法開啟鏡頭: ${e.message}",
                        )
                    }
                }
            }
            diagLog(
                "Diag: Remote burst start count=" + count +
                    " intervalMs=" + intervalMs +
                    " quality=" + st.remotePhotoQuality.name +
                    " borrowed=" + borrowed,
            )
            val dest = selectedDestination()
            for (i in 1..count) {
                if (remoteCancelRequested || !_state.value.cameraEnabled) {
                    cancelled = true
                    break
                }
                showRemoteStatus(
                    L10n.t("📷 遠端拍攝中（第", "📷 遠隔撮影中（", "📷 Remote capture (") + i + "/" + count + L10n.t("張）● 鏡頭使用中", "枚目）● カメラ使用中", ") ● Camera in use"),
                    0L,
                )
                val photo = try {
                    if (borrowed) {
                        CameraController.captureSecurityStill(ctx, st.remotePhotoQuality)
                    } else {
                        CameraController.captureRemoteStill(ctx, st.remotePhotoQuality)
                    }
                } catch (e: Exception) {
                    if (sent == 0) {
                        showRemoteStatus(L10n.t("📷 遠端拍攝失敗了", "📷 遠隔撮影に失敗しちゃった", "📷 Remote capture failed"), 4_000L)
                        throw CommandFailure(
                            "camera_error",
                            "遠端拍攝失敗: ${e.message}",
                        )
                    }
                    partialError = "拍照失敗: ${e.message}"
                    break
                }
                try {
                    session.sendImage(
                        photo.jpeg,
                        "image/jpeg",
                        dest?.id,
                        if (i == 1) {
                            "📷 遠端拍攝（第" + i + "/" + count + "張）" +
                                if (caption.isEmpty()) {
                                    "。請看照片並說明狀況。"
                                } else {
                                    "：" + caption
                                }
                        } else {
                            "📷 遠端拍攝（第" + i + "/" + count + "張）"
                        },
                        "kiosk-muse-remote.jpg",
                        false,
                    )
                } catch (e: Exception) {
                    if (sent == 0) {
                        showRemoteStatus(L10n.t("📷 遠端照片傳送失敗了", "📷 遠隔写真の送信に失敗しちゃった", "📷 Remote photo send failed"), 4_000L)
                        throw CommandFailure(
                            "camera_send_error",
                            "遠端照片傳送失敗: ${e.message}",
                        )
                    }
                    partialError = "傳送失敗: ${e.message}"
                    break
                }
                sent++
                if (i < count) delay(intervalMs)
            }
            val destLabel = DestinationPolicy.displayLabel(dest)
            showRemoteStatus(
                when {
                    cancelled -> L10n.t("📷 已停止遠端拍攝（已傳送", "📷 遠隔撮影を止めたよ（", "📷 Remote capture stopped (") + sent + "/" + count + L10n.t("張）", "枚送信）", " sent)")
                    partialError != null ->
                        L10n.t("📷 遠端拍攝只完成一部分（已傳送", "📷 遠隔撮影は途中まで（", "📷 Remote capture partial (") + sent + "/" + count + L10n.t("張）", "枚送信）", " sent)")
                    else -> L10n.t("📷 遠端拍攝完成（已傳送", "📷 遠隔撮影完了（", "📷 Remote capture done (") + sent + L10n.t("張）", "枚送ったよ）", " sent)")
                },
                4_000L,
            )
            diagLog(
                "Diag: Remote burst done sent=" + sent + "/" + count +
                    " cancelled=" + cancelled + " error=" + partialError +
                    " dest=" + destLabel,
            )
            return JSONObject()
                .put("sent", sent)
                .put("count", count)
                .put("quality", st.remotePhotoQuality.name)
                .put("interval_ms", intervalMs)
                .put("destination", destLabel)
                .put("security_borrowed", borrowed)
                .put("preview_closed", previewClosed)
                .put("cancelled", cancelled)
                .put("error", partialError ?: JSONObject.NULL)
                .put(
                    "note",
                    "遠端拍攝的照片已以圖片訊息傳送到目前的目的地聊天。" +
                        "請先確認聊天裡實際收到的張數，再說明狀況。",
                )
        } finally {
            if (openedOwn) {
                try {
                    CameraController.closeRemote()
                } catch (_: Exception) {
                }
            }
            synchronized(burstClaimLock) { remoteBursting = false }
        }
    }

    /**
     * camera.status: the real camera / remote / security
     * settings and state, so Muse can answer 「キオスクの
     * カメラどうなってる？」 from values instead of guessing.
     */
    // ---- layout33 night mode voice / remote control ----
    private fun nightTimeText(minutes: Int): String =
        "%02d:%02d".format(minutes / 60, minutes % 60)

    private fun nightStatusJson(): JSONObject {
        val st = _state.value
        return JSONObject()
            .put("night_enabled", st.nightDimEnabled)
            .put("schedule_enabled", st.nightScheduleEnabled)
            .put("start_time", nightTimeText(st.nightStartMin))
            .put("end_time", nightTimeText(st.nightEndMin))
            .put(
                "note",
                "這是目前的實際值。被問到夜間模式狀態時，請用這些值回答（不要猜測）。" +
                    "手動切換時，在下一次自動切換時間之前，以手動狀態為準。",
            )
    }

    private fun nightSetCommand(params: JSONObject): JSONObject {
        if (!params.has("enabled")) {
            throw CommandFailure("invalid_params", "請指定 enabled（true/false）。")
        }
        val enabled = params.optBoolean("enabled", false)
        setNightDim(enabled, manual = true)
        showRemoteStatus(
            if (enabled) L10n.t("🌙 已遠端開啟夜間模式", "🌙 遠隔で夜間モードをオンにしました", "🌙 Night mode turned on remotely")
            else L10n.t("☀ 已遠端關閉夜間模式", "☀ 遠隔で夜間モードをオフにしました", "☀ Night mode turned off remotely"),
            5_000L,
        )
        return nightStatusJson()
    }

    private fun nightScheduleUpdateCommand(params: JSONObject): JSONObject {
        fun parseTime(key: String): Int? {
            if (!params.has(key)) return null
            val raw = params.optString(key, "").trim()
            val m = Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(raw)
                ?: throw CommandFailure(
                    "invalid_time",
                    key + " 請用 \"HH:MM\" 格式指定（例: \"23:00\"）。設定未變更。",
                )
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (h !in 0..23 || min !in 0..59) {
                throw CommandFailure(
                    "invalid_time",
                    key + " 的時間「" + raw + "」超出範圍。設定未變更。",
                )
            }
            return h * 60 + min
        }
        // Validate times first so a bad value applies nothing.
        val start = parseTime("start_time")
        val end = parseTime("end_time")
        val changed = mutableListOf<String>()
        if (params.has("enabled")) {
            setNightScheduleEnabled(params.optBoolean("enabled", false))
            changed.add("enabled")
        }
        start?.let { setNightStartMin(it); changed.add("start_time") }
        end?.let { setNightEndMin(it); changed.add("end_time") }
        if (changed.isEmpty()) {
            throw CommandFailure(
                "no_settings",
                "請指定 enabled / start_time / end_time 其中一項。",
            )
        }
        showRemoteStatus(L10n.t("🌙 已遠端變更夜間模式自動切換", "🌙 遠隔で夜間モードの自動切替を変更しました", "🌙 Night mode schedule changed remotely"), 5_000L)
        diagLog("Diag: Night schedule updated remotely: " + changed.joinToString(","))
        return JSONObject()
            .put("changed", org.json.JSONArray(changed))
            .put("status", nightStatusJson())
    }

    // ---- layout33 mic remote control ----
    private fun micStatusJson(): JSONObject {
        val st = _state.value
        val ctx = appContext
        val permissionGranted = ctx != null &&
            ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        return JSONObject()
            .put("mic_enabled", !st.softwareMicMuted && !st.hardwareMicMuted)
            .put("software_muted", st.softwareMicMuted)
            .put("hardware_muted", st.hardwareMicMuted)
            .put("mic_permission_granted", permissionGranted)
            .put("wake_word_enabled", st.wakeWordEnabled)
            .put("wake_listening_active", st.wakeListeningActive)
            .put(
                "note",
                "這是目前的實際值。被問到麥克風狀態時，請用這些值回答（不要猜測）。" +
                    if (st.hardwareMicMuted) {
                        "因為裝置本體的硬體靜音已啟用，無法遠端開啟。"
                    } else {
                        ""
                    },
            )
    }

    private fun micSetCommand(params: JSONObject): JSONObject {
        if (!params.has("enabled")) {
            throw CommandFailure("invalid_params", "請指定 enabled（true/false）。")
        }
        val enabled = params.optBoolean("enabled", false)
        if (enabled && _state.value.hardwareMicMuted) {
            showRemoteStatus(L10n.t("🎙 裝置本體的麥克風被靜音了喔", "🎙 本体側でマイクがミュートされてるよ", "🎙 Mic is muted on the device"), 6_000L)
            throw CommandFailure(
                "hardware_muted",
                "因為裝置本體的硬體靜音已啟用，無法遠端開啟麥克風。" +
                    "請告訴使用者，請他用裝置本體的麥克風按鈕解除。",
            )
        }
        setSoftwareMicMuted(!enabled)
        showRemoteStatus(
            if (enabled) L10n.t("🎙 已遠端開啟麥克風", "🎙 遠隔でマイクをオンにしました", "🎙 Mic turned on remotely")
            else L10n.t("🎙 已遠端關閉麥克風", "🎙 遠隔でマイクをオフにしました", "🎙 Mic turned off remotely"),
            5_000L,
        )
        diagLog("Diag: Mic " + if (enabled) "enabled" else "disabled" + " remotely")
        return micStatusJson()
    }

    private fun cameraStatusCommand(): JSONObject {
        val st = _state.value
        val ctx = appContext
        val permissionGranted = ctx != null &&
            ctx.checkSelfPermission(android.Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val securityState = when {
            !st.securityActive -> "off"
            securityBursting -> "bursting"
            securityWatching -> "watching"
            else -> "waiting"
        }
        val waitRemainingSec = if (securityState == "waiting") {
            ((securityWaitEndsAtMs - SystemClock.elapsedRealtime()) / 1_000L)
                .coerceAtLeast(0L)
        } else {
            0L
        }
        fun qualityJson(q: PhotoQuality): JSONObject = JSONObject()
            .put("name", q.name)
            .put("label", q.label)
            .put("size_hint", q.sizeHint)
        return JSONObject()
            .put("camera_enabled", st.cameraEnabled)
            .put("camera_permission_granted", permissionGranted)
            .put("preview_active", st.cameraPreviewActive)
            .put("remote_capturing", remoteBursting)
            .put("destination", st.destLabel)
            .put("photo_reply_speech_enabled", st.photoReplySpeechEnabled)
            .put(
                "normal_photo",
                JSONObject().put("quality", qualityJson(st.photoQuality)),
            )
            .put(
                "remote",
                JSONObject()
                    .put("quality", qualityJson(st.remotePhotoQuality))
                    .put("burst_count", st.remoteBurstCount)
                    .put("interval_seconds", st.remoteBurstIntervalTenths / 10.0),
            )
            .put(
                "security",
                JSONObject()
                    .put("state", securityState)
                    .put("wait_remaining_seconds", waitRemainingSec)
                    .put("start_delay_minutes", st.securityStartDelayMin)
                    .put("alarm_enabled", st.securityAlarmEnabled)
                    .put("quality", qualityJson(st.burstPhotoQuality))
                    .put("burst_count", st.burstCount)
                    .put("interval_seconds", st.burstIntervalTenths / 10.0)
                    .put("sensitivity", st.securitySensitivity)
                    .put("cooldown_seconds", st.securityCooldownSec)
                    .put("daily_limit", st.securityDailyLimit)
                    .put("sent_today", securitySentToday()),
            )
            .put(
                "note",
                "這是目前的實際值。被問到鏡頭／遠端／防犯的狀態時，請用這些值回答（不要猜測）。",
            )
    }

    /**
     * camera.settings.update (layout29): partial remote
     * update of the camera / remote / security settings.
     * Only the fields present in [params] change; numeric
     * values are clamped to the settings ranges (the reply
     * carries the clamped result), an unknown quality name
     * is an error and nothing is applied. Changes persist
     * through the same setters the settings screen and web
     * setup use, so both show the new values; while the
     * security watch is running they apply from the next
     * detection (alarm off stops the alarm immediately, as
     * before). The camera toggle itself is NOT part of
     * this command — use camera.enable / camera.set_enabled.
     * Returns the full updated status (camera.status shape).
     */
    private fun cameraSettingsUpdateCommand(params: JSONObject): JSONObject {
        fun parseQuality(key: String): PhotoQuality? {
            if (!params.has(key)) return null
            val raw = params.optString(key, "").trim()
            return when (raw.uppercase()) {
                "MAX", "最高" -> PhotoQuality.MAX
                "HIGH", "高" -> PhotoQuality.HIGH
                "MEDIUM", "中" -> PhotoQuality.MEDIUM
                "LOW", "低" -> PhotoQuality.LOW
                else -> throw CommandFailure(
                    "invalid_quality",
                    key + " 的畫質「" + raw + "」無法辨識。請用最高/高/中/低（MAX/HIGH/MEDIUM/LOW）其中一個指定。設定未變更。",
                )
            }
        }
        // Validate qualities first so a bad value applies nothing.
        val normalQuality = parseQuality("normal_quality")
        val remoteQuality = parseQuality("remote_quality")
        val securityQuality = parseQuality("security_quality")
        val changed = mutableListOf<String>()
        normalQuality?.let { setPhotoQuality(it); changed.add("normal_quality") }
        remoteQuality?.let { setRemotePhotoQuality(it); changed.add("remote_quality") }
        securityQuality?.let { setBurstPhotoQuality(it); changed.add("security_quality") }
        if (params.has("remote_burst_count")) {
            setRemoteBurstCount(params.optInt("remote_burst_count"))
            changed.add("remote_burst_count")
        }
        if (params.has("remote_interval_seconds")) {
            val tenths = Math.round(params.optDouble("remote_interval_seconds") * 10)
                .toInt().coerceIn(BURST_INTERVAL_MIN_TENTHS, BURST_INTERVAL_MAX_TENTHS)
            setRemoteBurstIntervalTenths(tenths)
            changed.add("remote_interval_seconds")
        }
        if (params.has("security_burst_count")) {
            setBurstCount(params.optInt("security_burst_count"))
            changed.add("security_burst_count")
        }
        if (params.has("security_interval_seconds")) {
            val tenths = Math.round(params.optDouble("security_interval_seconds") * 10)
                .toInt().coerceIn(BURST_INTERVAL_MIN_TENTHS, BURST_INTERVAL_MAX_TENTHS)
            setBurstIntervalTenths(tenths)
            changed.add("security_interval_seconds")
        }
        if (params.has("security_start_delay_minutes")) {
            setSecurityStartDelayMin(params.optInt("security_start_delay_minutes"))
            changed.add("security_start_delay_minutes")
        }
        if (params.has("security_alarm_enabled")) {
            setSecurityAlarmEnabled(params.optBoolean("security_alarm_enabled"))
            changed.add("security_alarm_enabled")
        }
        if (params.has("security_sensitivity")) {
            setSecuritySensitivity(params.optInt("security_sensitivity"))
            changed.add("security_sensitivity")
        }
        if (params.has("security_cooldown_seconds")) {
            setSecurityCooldownSec(params.optInt("security_cooldown_seconds"))
            changed.add("security_cooldown_seconds")
        }
        if (params.has("security_daily_limit")) {
            setSecurityDailyLimit(params.optInt("security_daily_limit"))
            changed.add("security_daily_limit")
        }
        if (changed.isEmpty()) {
            throw CommandFailure(
                "no_settings",
                "沒有指定要變更的設定。請指定 normal_quality / remote_quality / security_quality / " +
                    "remote_burst_count / remote_interval_seconds / security_burst_count / " +
                    "security_interval_seconds / security_start_delay_minutes / security_alarm_enabled / " +
                    "security_sensitivity / security_cooldown_seconds / security_daily_limit 其中一項。",
            )
        }
        showRemoteStatus(L10n.t("⚙ 已遠端變更設定", "⚙ 遠隔で設定を変更しました", "⚙ Settings changed remotely"), 5_000L)
        diagLog("Diag: Settings updated remotely: " + changed.joinToString(","))
        return JSONObject()
            .put("changed", org.json.JSONArray(changed))
            .put("status", cameraStatusCommand())
            .put(
                "note",
                "已變更並儲存設定。請先用 status 的實際值（超出範圍的已夾限）確認，再告訴使用者。" +
                    "防犯監視中變更的設定，會從下一次偵測開始生效（警報 OFF 則立即停止）。",
            )
    }

    // ---- layout28 security mode ----
    // Armed from the top-right shield button or the
    // security.start device command ("防犯モードにして").
    // After the configured start delay the front camera
    // watches for motion (frame difference in
    // CameraController); a detection captures the configured
    // burst (count / interval / quality) and sends each frame
    // to the current destination chat, optionally repeating a
    // spoken alarm while it does so. Cooldown and a per-day
    // send cap bound false detections. The watch runs in the
    // background scope, independent of any voice call.
    private var securityJob: Job? = null
    @Volatile
    private var securityWatching: Boolean = false
    @Volatile
    private var securityBursting: Boolean = false
    @Volatile
    private var securityCooldownUntilMs: Long = 0L
    /** layout29: elapsedRealtime when the start-delay wait
     *  ends (camera.status reports the remainder). */
    @Volatile
    private var securityWaitEndsAtMs: Long = 0L
    private var securityAlarmJob: Job? = null
    /** Shared Japanese TTS engine: security alarm (layout28)
     *  and photo-reply read-aloud (layout34, speech.say). */
    private var deviceTts: android.speech.tts.TextToSpeech? = null
    /** null = still initializing, true = Japanese voice
     *  ready, false = unavailable on this device. */
    @Volatile
    private var deviceTtsReady: Boolean? = null

    /** Shield-button tap: start when idle, stop when active. */
    fun toggleSecurityMode() {
        if (_state.value.securityActive) {
            stopSecurityMode("button")
            showCameraStatus(L10n.t("已結束防犯模式", "防犯モードを終了したよ", "Security mode stopped"), 3_000L)
        } else {
            startSecurityMode()
        }
    }

    /**
     * Starts security mode. Returns false (with an on-screen
     * note) when the camera toggle is off or the CAMERA
     * permission is missing: the watch never opens the camera
     * behind the toggle's back.
     */
    fun startSecurityMode(delayOverrideMin: Int? = null): Boolean {
        if (_state.value.securityActive) return true
        val ctx = appContext
        if (!_state.value.cameraEnabled) {
            showCameraStatus(
                L10n.t("要先開啟鏡頭才能用防犯模式喔（右上角的鏡頭按鈕）", "カメラをオンにしないと防犯モードは使えないよ（右上のカメラボタン）", "Turn the camera on to use security mode (top-right camera button)"),
                5_000L,
            )
            return false
        }
        if (ctx == null ||
            ctx.checkSelfPermission(android.Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            showCameraStatus(L10n.t("還沒有鏡頭權限喔。請從右上角的鏡頭按鈕開啟", "カメラの許可がないよ。右上のカメラボタンからオンにしてね", "No camera permission. Turn it on with the top-right camera button"), 5_000L)
            return false
        }
        // layout29: a remote security.start may override the
        // configured start delay for this arming only; the
        // saved setting is left untouched.
        val delayMin = delayOverrideMin?.coerceIn(0, SECURITY_START_DELAY_MAX_MIN)
            ?: _state.value.securityStartDelayMin
        securityWaitEndsAtMs = SystemClock.elapsedRealtime() + delayMin * 60_000L
        _state.update {
            it.copy(
                securityActive = true,
                securityStatusText = if (delayMin > 0) {
                    L10n.t("🛡 防犯模式開始倒數 ${delayMin}:00", "🛡 防犯モード開始まで あと${delayMin}:00", "🛡 Security mode starts in ${delayMin}:00")
                } else {
                    L10n.t("🛡 正在開始防犯模式…", "🛡 防犯モードを開始しています…", "🛡 Starting security mode…")
                },
            )
        }
        diagLog("Diag: Security mode start (delayMin=" + delayMin + ")")
        securityJob?.cancel()
        securityJob = scope.launch {
            try {
                // Close any open preview first: the watch owns
                // the camera while it runs.
                if (_state.value.cameraPreviewActive) {
                    closeCameraPreview("security_start")
                }
                var remainSec = delayMin * 60
                while (remainSec > 0) {
                    _state.update {
                        it.copy(
                            securityStatusText = L10n.t("🛡 防犯模式開始倒數 ", "🛡 防犯モード開始まで あと", "🛡 Security mode starts in ") +
                                (remainSec / 60) + ":" +
                                (remainSec % 60).toString().padStart(2, '0'),
                        )
                    }
                    delay(1_000L)
                    remainSec--
                }
                // layout29: a remote burst may be using the
                // camera; arm only after it finishes (the
                // controller also waits as a safety net).
                while (remoteBursting && isActive) {
                    _state.update {
                        it.copy(
                            securityStatusText =
                                L10n.t("🛡 等待開始防犯模式（遠端拍攝中）", "🛡 防犯モード開始待ち（遠隔撮影中）", "🛡 Security mode waiting (remote capture in progress)"),
                        )
                    }
                    delay(500L)
                }
                CameraController.openSecurity(
                    ctx,
                    _state.value.securitySensitivity,
                ) { onSecurityMotion() }
                securityWatching = true
                _state.update {
                    it.copy(securityStatusText = L10n.t("🛡 防犯模式監視中（偵測到動靜就會連拍傳送喔）", "🛡 防犯モード監視中（動きを検知したら連写して送るよ）", "🛡 Security mode watching (burst photos on motion)"))
                }
                diagLog("Diag: Security watch armed")
                // Park until stopSecurityMode cancels the job.
                while (isActive) delay(60_000L)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                diagLog("Diag: Security watch failed: " + e.message)
                _state.update {
                    it.copy(securityActive = false, securityStatusText = "")
                }
                showCameraStatus(L10n.t("防犯模式開始不了", "防犯モードを開始できなかったよ", "Could not start security mode"), 4_000L)
            }
        }
        return true
    }

    /** Stops security mode from any state (waiting / watching
     *  / bursting). Safe to call when already stopped. */
    fun stopSecurityMode(reason: String) {
        if (!_state.value.securityActive && securityJob == null) return
        securityJob?.cancel()
        securityJob = null
        securityWatching = false
        securityBursting = false
        securityWaitEndsAtMs = 0L
        stopSecurityAlarm()
        _state.update { it.copy(securityActive = false, securityStatusText = "") }
        scope.launch { CameraController.closeSecurity() }
        diagLog("Diag: Security mode stop (" + reason + ")")
    }

    /** Motion callback (camera thread): applies the burst /
     *  cooldown / daily-limit policy on the runtime scope. */
    private fun onSecurityMotion() {
        // layout29: while a remote burst is capturing, motion
        // is left for the next detection after it finishes
        // (the remote photos already cover the scene).
        if (!securityWatching || securityBursting || remoteBursting) return
        val now = SystemClock.elapsedRealtime()
        if (now < securityCooldownUntilMs) return
        if (securitySentToday() >= _state.value.securityDailyLimit) {
            _state.update {
                it.copy(
                    securityStatusText =
                        L10n.t("🛡 防犯模式監視中（已達今天的傳送上限喔）", "🛡 防犯モード監視中（今日の送信上限に達したよ）", "🛡 Security mode watching (daily send limit reached)"),
                )
            }
            // Re-check at most once a minute while capped.
            securityCooldownUntilMs = now + 60_000L
            return
        }
        synchronized(burstClaimLock) {
            if (remoteBursting || securityBursting) return
            securityBursting = true
        }
        scope.launch {
            try {
                runSecurityBurst()
            } finally {
                securityBursting = false
                securityCooldownUntilMs = SystemClock.elapsedRealtime() +
                    _state.value.securityCooldownSec * 1_000L
                if (_state.value.securityActive) {
                    _state.update {
                        it.copy(
                            securityStatusText =
                                L10n.t("🛡 防犯模式監視中（偵測到動靜就會連拍傳送喔）", "🛡 防犯モード監視中（動きを検知したら連写して送るよ）", "🛡 Security mode watching (burst photos on motion)"),
                        )
                    }
                }
            }
        }
    }

    private suspend fun runSecurityBurst() {
        val ctx = appContext ?: return
        val st = _state.value
        val count = st.burstCount
        val intervalMs = st.burstIntervalTenths * 100L
        diagLog(
            "Diag: Security motion -> burst count=" + count +
                " intervalMs=" + intervalMs + " quality=" + st.burstPhotoQuality.name +
                " alarm=" + st.securityAlarmEnabled,
        )
        if (st.securityAlarmEnabled) startSecurityAlarm()
        try {
            for (i in 1..count) {
                if (!_state.value.securityActive) break
                if (securitySentToday() >= _state.value.securityDailyLimit) {
                    diagLog("Diag: Security daily limit reached mid-burst")
                    break
                }
                _state.update {
                    it.copy(
                        securityStatusText =
                            L10n.t("🛡 偵測到動靜：正在傳送照片（第", "🛡 動きを検知：写真を送信中（", "🛡 Motion detected: sending photo (") + i + "/" + count + L10n.t("張）", "枚目）", ")"),
                    )
                }
                val photo = try {
                    CameraController.captureSecurityStill(ctx, st.burstPhotoQuality)
                } catch (e: Exception) {
                    diagLog("Diag: Security capture failed: " + e.message)
                    break
                }
                val session = activeControlLink.get()?.session
                if (session == null || !session.isReadyAndOpen) {
                    diagLog("Diag: Security send skipped (no active link session)")
                    showCameraStatus(L10n.t("防犯照片送不出去（沒有連線）", "防犯写真を送れなかったよ（接続なし）", "Could not send security photo (no connection)"), 4_000L)
                    break
                }
                try {
                    session.sendImage(
                        photo.jpeg,
                        "image/jpeg",
                        selectedDestination()?.id,
                        if (i == 1) {
                            "🛡 防犯模式：偵測到動靜（第" + i + "/" + count +
                                "張）。請看照片並說明狀況。"
                        } else {
                            "🛡 防犯模式連拍（第" + i + "/" + count + "張）"
                        },
                        "kiosk-muse-security.jpg",
                        false,
                    )
                    recordSecuritySent()
                } catch (e: Exception) {
                    diagLog("Diag: Security send failed: " + e.message)
                }
                if (i < count) delay(intervalMs)
            }
        } finally {
            stopSecurityAlarm()
        }
    }

    /** Photos sent today (persisted; resets on date change). */
    private fun securitySentToday(): Int {
        val p = prefs() ?: return 0
        val today = LocalDate.now().toString()
        return if (p.getString(KEY_SECURITY_SENT_DATE, "") == today) {
            p.getInt(KEY_SECURITY_SENT_COUNT, 0)
        } else {
            0
        }
    }

    private fun recordSecuritySent() {
        val p = prefs() ?: return
        val today = LocalDate.now().toString()
        val next = securitySentToday() + 1
        p.edit()
            .putString(KEY_SECURITY_SENT_DATE, today)
            .putInt(KEY_SECURITY_SENT_COUNT, next)
            .apply()
    }

    /**
     * Spoken alarm repeated while a burst is captured/sent
     * ("正在拍照"), as a deterrent. Only when the
     * alarm setting is on; off means a silent burst (pet
     * watching). Falls back to a beep when no Japanese TTS
     * voice is available on the device.
     */
    /** Creates the shared TTS engine on first use (alarm or
     *  read-aloud) and configures the Japanese voice plus
     *  assistant/speech audio attributes, so playback rides
     *  the same output family as the call voice instead of
     *  the alarm stream. Readiness lands in [deviceTtsReady]. */
    private fun ensureDeviceTts() {
        val ctx = appContext ?: return
        if (deviceTts != null) return
        deviceTtsReady = null
        deviceTts = android.speech.tts.TextToSpeech(ctx) { status ->
            if (status == android.speech.tts.TextToSpeech.SUCCESS) {
                val tts = deviceTts
                val result = tts?.setLanguage(L10n.locale())
                try {
                    tts?.setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                } catch (_: Exception) {
                }
                deviceTtsReady = result !=
                    android.speech.tts.TextToSpeech.LANG_MISSING_DATA &&
                    result != android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED
            } else {
                deviceTtsReady = false
            }
            diagLog("Diag: Device TTS ready=" + deviceTtsReady)
        }
        // Utterance callbacks drive the read-aloud banner /
        // audio-focus release (layout34). Alarm utterances use
        // a different ID prefix and are ignored here.
        try {
            deviceTts?.setOnUtteranceProgressListener(
                object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        onSpeechUtteranceFinished(utteranceId)
                    }
                    @Deprecated("deprecated in API 21")
                    override fun onError(utteranceId: String?) {
                        onSpeechUtteranceFinished(utteranceId)
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        onSpeechUtteranceFinished(utteranceId)
                    }
                },
            )
        } catch (_: Exception) {
        }
    }

    private fun startSecurityAlarm() {
        stopSecurityAlarm()
        if (appContext == null) return
        ensureDeviceTts()
        securityAlarmJob = scope.launch {
            while (isActive) {
                val tts = deviceTts
                if (tts != null && deviceTtsReady == true && !speechActive) {
                    tts.speak(
                        "正在拍照",
                        android.speech.tts.TextToSpeech.QUEUE_FLUSH,
                        null,
                        "security-alarm",
                    )
                } else {
                    try {
                        android.media.ToneGenerator(
                            android.media.AudioManager.STREAM_ALARM,
                            100,
                        ).startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 500)
                    } catch (_: Exception) {
                    }
                }
                delay(3_000L)
            }
        }
    }

    private fun stopSecurityAlarm() {
        securityAlarmJob?.cancel()
        securityAlarmJob = null
        // layout34: the TTS engine is shared with the photo-
        // reply read-aloud; stopping the alarm must not cut
        // a read-aloud in progress.
        if (!speechActive) {
            try {
                deviceTts?.stop()
            } catch (_: Exception) {
            }
        }
    }

    // ---- layout34 photo-reply read-aloud (speech.say) ----
    // The reply to a normal camera.snapshot photo is written
    // by the destination chat's Muse, which the voice call
    // on this device never sees. speech.say lets that Muse
    // send the same reply text back to the device to be read
    // aloud with the on-device Japanese TTS, so the user
    // hears the answer in the call. Scope is deliberately
    // narrow (owner request): normal snapshot replies only —
    // security-burst and remote-capture replies are never
    // read aloud (the guide says so; nothing here triggers
    // automatically).
    @Volatile
    private var speechActive: Boolean = false
    @Volatile
    private var speechUtterancesLeft: Int = 0
    private var speechAudioFocusRequest: android.media.AudioFocusRequest? = null

    /** Max characters read aloud; longer replies are cut
     *  with a spoken note to check the chat for the rest. */
    internal val SPEECH_MAX_CHARS = 1200
    /** Per-utterance chunk size (sentence-boundary split). */
    internal val SPEECH_CHUNK_CHARS = 180

    /** Strips markdown / links / emoji so the TTS reads
     *  plain spoken Japanese. Pure; unit-tested. */
    internal fun sanitizeSpeechText(raw: String): String {
        var t = raw
        // Fenced code blocks: drop the fences, keep content
        // only if short (long code read aloud is noise).
        t = t.replace(Regex("(?s)```[^\\n]*\\n(.*?)```")) { m ->
            val body = m.groupValues[1].trim()
            if (body.length <= 80) body else "程式碼請在聊天裡確認喔。"
        }
        // Images / links: keep the visible text only.
        t = t.replace(Regex("""!\[([^\]]*)\]\([^)]*\)"""), "$1")
        t = t.replace(Regex("""\[([^\]]+)\]\([^)]*\)"""), "$1")
        // Bare URLs are unreadable; drop them.
        t = t.replace(Regex("""https?://\S+"""), "")
        // HTML tags.
        t = t.replace(Regex("""<[^>]+>"""), "")
        // Line-leading markdown: headings, quotes, bullets,
        // numbered lists, table rows, rules.
        t = t.lines().joinToString("\n") { line ->
            var l = line.trim()
            l = l.replace(Regex("""^#{1,6}\s*"""), "")
            l = l.replace(Regex("""^>\s*"""), "")
            l = l.replace(Regex("""^[-*+]\s+"""), "")
            l = l.replace(Regex("""^\d+[.)]\s+"""), "")
            if (l.matches(Regex("""^[|:\-\s]+$"""))) "" else l.replace("|", "、")
        }
        // Emphasis / code / strikethrough markers.
        t = t.replace("**", "").replace("__", "").replace("~~", "")
            .replace("`", "").replace("*", "")
        // Emoji / pictographs / variation selectors: TTS
        // would read their names aloud.
        t = t.replace(Regex("""[\u2600-\u27BF\uFE0F]"""), "")
            .replace(Regex("""\p{So}"""), "")
        // Newlines become sentence breaks; collapse spaces.
        t = t.replace(Regex("""[ \t]+"""), " ")
            .replace(Regex("""\n+"""), "。")
            .replace(Regex("""。{2,}"""), "。")
            .replace(Regex("""^[。、\s]+"""), "")
            .trim()
        return t
    }

    /** Splits sanitized text into utterance chunks at
     *  sentence boundaries (hard split as a fallback).
     *  Pure; unit-tested. */
    internal fun chunkSpeechText(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val chunks = mutableListOf<String>()
        var rest = text
        while (rest.length > SPEECH_CHUNK_CHARS) {
            val window = rest.substring(0, SPEECH_CHUNK_CHARS)
            val cut = maxOf(
                window.lastIndexOf('。'),
                window.lastIndexOf('！'),
                window.lastIndexOf('？'),
                window.lastIndexOf('、'),
            )
            val end = if (cut >= SPEECH_CHUNK_CHARS / 3) cut + 1 else SPEECH_CHUNK_CHARS
            chunks.add(rest.substring(0, end).trim())
            rest = rest.substring(end).trim()
        }
        if (rest.isNotEmpty()) chunks.add(rest)
        return chunks.filter { it.isNotEmpty() }
    }

    private fun requestSpeechAudioFocus() {
        val ctx = appContext ?: return
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE)
                as? android.media.AudioManager ?: return
            val attrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            // Transient may-duck: the call voice ducks under
            // the read-aloud instead of competing with it,
            // and focus returns when the speech ends.
            val request = android.media.AudioFocusRequest.Builder(
                android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            ).setAudioAttributes(attrs).build()
            speechAudioFocusRequest = request
            am.requestAudioFocus(request)
        } catch (_: Exception) {
        }
    }

    private fun abandonSpeechAudioFocus() {
        val ctx = appContext ?: return
        val request = speechAudioFocusRequest ?: return
        speechAudioFocusRequest = null
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE)
                as? android.media.AudioManager ?: return
            am.abandonAudioFocusRequest(request)
        } catch (_: Exception) {
        }
    }

    private fun onSpeechUtteranceFinished(utteranceId: String?) {
        if (utteranceId == null || !utteranceId.startsWith("photo-reply-")) return
        speechUtterancesLeft = (speechUtterancesLeft - 1).coerceAtLeast(0)
        if (speechUtterancesLeft == 0 && speechActive) {
            speechActive = false
            abandonSpeechAudioFocus()
            showSpeechStatus(L10n.t("🔊 朗讀完了", "🔊 読み上げ終わったよ", "🔊 Finished reading aloud"), 3_000L)
            diagLog("Diag: Photo reply speech done")
        }
    }

    /** Stops a read-aloud in progress (setting turned off,
     *  or a newer speech.say replacing it). */
    private fun stopPhotoReplySpeech(reason: String) {
        if (!speechActive) return
        speechActive = false
        speechUtterancesLeft = 0
        try {
            deviceTts?.stop()
        } catch (_: Exception) {
        }
        abandonSpeechAudioFocus()
        showSpeechStatus("", 0L)
        diagLog("Diag: Photo reply speech stopped (" + reason + ")")
    }

    /**
     * speech.say device command: read [text] aloud on the
     * device. Returns after queueing (not after speaking),
     * so the destination chat is not blocked for the whole
     * read-aloud; the banner shows progress on the device.
     */
    private suspend fun speechSayCommand(params: JSONObject): JSONObject {
        val raw = params.optString("text", "")
        if (raw.isBlank()) {
            throw CommandFailure("invalid_params", "請指定 text（要朗讀的文字）。")
        }
        if (!_state.value.photoReplySpeechEnabled) {
            return JSONObject()
                .put("spoken", false)
                .put("enabled", false)
                .put(
                    "note",
                    "照片回覆朗讀在裝置設定中是關閉的，所以沒有朗讀。" +
                        "只回覆在目的地聊天就好。如果被問到，請告訴使用者可以在設定裡開啟。",
                )
        }
        val sanitized = sanitizeSpeechText(raw)
        if (sanitized.isEmpty()) {
            throw CommandFailure(
                "invalid_text",
                "沒有可朗讀的文字（可能只有連結或符號）。",
            )
        }
        val truncated = sanitized.length > SPEECH_MAX_CHARS
        val spokenText = if (truncated) {
            sanitized.substring(0, SPEECH_MAX_CHARS) +
                "。以下內容請在聊天裡確認喔。"
        } else {
            sanitized
        }
        val chunks = chunkSpeechText(spokenText)
        ensureDeviceTts()
        // First use may still be initializing; wait briefly
        // so the reply is not lost to engine startup.
        var waitedMs = 0L
        while (deviceTtsReady == null && waitedMs < 5_000L) {
            delay(100L)
            waitedMs += 100L
        }
        val tts = deviceTts
        if (tts == null || deviceTtsReady != true) {
            showSpeechStatus(L10n.t("🔊 無法朗讀（沒有語音引擎）", "🔊 読み上げできなかったよ（音声エンジンなし）", "🔊 Could not read aloud (no speech engine)"), 4_000L)
            return JSONObject()
                .put("spoken", false)
                .put("enabled", true)
                .put(
                    "note",
                    "裝置上沒有繁體中文朗讀引擎，所以無法朗讀。" +
                        "只回覆在目的地聊天就好。",
                )
        }
        // A newer reply replaces any read-aloud in progress.
        stopPhotoReplySpeech("replaced")
        speechActive = true
        speechUtterancesLeft = chunks.size
        requestSpeechAudioFocus()
        showSpeechStatus(L10n.t("🔊 正在朗讀照片回覆…", "🔊 写真の返事を読み上げ中…", "🔊 Reading the photo reply aloud…"), 0L)
        val volume = android.os.Bundle().apply {
            putFloat(android.speech.tts.TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        chunks.forEachIndexed { i, chunk ->
            val mode = if (i == 0) {
                android.speech.tts.TextToSpeech.QUEUE_FLUSH
            } else {
                android.speech.tts.TextToSpeech.QUEUE_ADD
            }
            val result = try {
                tts.speak(chunk, mode, volume, "photo-reply-" + i)
            } catch (_: Exception) {
                android.speech.tts.TextToSpeech.ERROR
            }
            if (result == android.speech.tts.TextToSpeech.ERROR) {
                onSpeechUtteranceFinished("photo-reply-" + i)
            }
        }
        diagLog(
            "Diag: Photo reply speech queued chars=" + spokenText.length +
                " chunks=" + chunks.size + " truncated=" + truncated,
        )
        return JSONObject()
            .put("spoken", true)
            .put("enabled", true)
            .put("chars", spokenText.length)
            .put("chunks", chunks.size)
            .put("truncated", truncated)
            .put(
                "note",
                "已在裝置上開始朗讀（畫面橫幅顯示中）。" +
                    if (truncated) {
                        "因為太長，只朗讀前" + SPEECH_MAX_CHARS +
                            "個字。全文請留在目的地聊天裡。"
                    } else {
                        ""
                    },
            )
    }

    /** security.start device command ("防犯モードにして").
     *  layout29: optional wait_minutes overrides the
     *  configured start delay for this arming only. When the
     *  camera toggle is off this fails with camera_off; the
     *  remote two-step is camera.enable, then security.start. */
    private fun securityStartCommand(params: JSONObject): JSONObject {
        requireCameraOn()
        if (_state.value.securityActive) {
            return JSONObject()
                .put("security_active", true)
                .put("already_active", true)
                .put("status", cameraStatusCommand())
                .put("note", "防犯模式已經啟用了。狀態請用 status 的實際值說明。")
        }
        val delayOverride = if (params.has("wait_minutes")) {
            params.optInt("wait_minutes", _state.value.securityStartDelayMin)
                .coerceIn(0, SECURITY_START_DELAY_MAX_MIN)
        } else {
            null
        }
        val delayMin = delayOverride ?: _state.value.securityStartDelayMin
        val started = startSecurityMode(delayOverride)
        if (!started) {
            throw CommandFailure(
                "camera_off",
                "無法開始防犯模式。可能是鏡頭關閉了。" +
                    "請告訴使用者，要先開啟右上角的鏡頭按鈕才能用喔。",
            )
        }
        return JSONObject()
            .put("security_active", true)
            .put("start_delay_min", delayMin)
            .put(
                "note",
                if (delayMin > 0) {
                    "已接受防犯模式。約" + delayMin +
                        "分鐘後開始監視。通話可以掛斷，守護會在背景繼續。"
                } else {
                    "已開始防犯模式。通話可以掛斷，守護會在背景繼續。"
                },
            )
    }

    /** security.stop device command ("ただいま" etc.). */
    private fun securityStopCommand(): JSONObject {
        val wasActive = _state.value.securityActive
        stopSecurityMode("command")
        return JSONObject()
            .put("security_active", false)
            .put("was_active", wasActive)
            .put("note", "已結束防犯模式。")
    }


    fun startBlePairing(timeoutSec: Int = 600) {
        val ctx = appContext ?: return
        val st = store ?: return
        stopBlePairing()

        val server = AndroidBlePairingServer(
            context = ctx,
            store = st,
            onStatusUpdate = { msg ->
                _state.update { it.copy(pairingStatusText = msg) }
            },
            onProvisionCommitted = {
                handleProvisionCommitted()
            },
            onPairedSuccess = { saved ->
                handlePairingCompleted(expectedOwnerKey = saved.pairingId)
            },
            onClosed = ::handleBleServerClosed,
        )
        try {
            val ident: GadgetIdentity = server.start(timeoutSec)
            bleServer = server
            _state.update {
                it.copy(
                    bleName = ident.bleName,
                    pairingWindowOpen = true,
                    pairingRemainingSec = timeoutSec,
                    pairingStatusText = L10n.t("正在開始 BLE 廣播...", "BLEアドバタイズ開始中...", "Starting BLE advertising..."),
                )
            }
            pairingCountdownJob?.cancel()
            pairingCountdownJob = scope.launch {
                var rem = timeoutSec
                while (rem > 0 && isActive && _state.value.pairingWindowOpen) {
                    delay(1000L)
                    rem -= 1
                    _state.update { s -> if (s.pairingWindowOpen) s.copy(pairingRemainingSec = rem) else s }
                }
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    pairingWindowOpen = false,
                    pairingStatusText = "BLE 開始錯誤: ${e.message}",
                )
            }
        }
    }

    internal fun handleBleServerClosed(reason: String) {
        pairingCountdownJob?.cancel()
        _state.update {
            it.copy(
                pairingWindowOpen = false,
                pairingRemainingSec = 0,
                pairingStatusText = if (reason.isNotEmpty()) reason else it.pairingStatusText,
            )
        }
    }

    fun stopBlePairing() {
        pairingCountdownJob?.cancel()
        bleServer?.stop()
        bleServer = null
        _state.update { it.copy(pairingWindowOpen = false, pairingRemainingSec = 0) }
    }

    private fun prunePendingEndCallsLocked(now: Long = SystemClock.elapsedRealtime()): String {
        val st = store
        if (st != null) {
            val liveOwner = st.loadPairing()?.pairingId ?: ""
            if (liveOwner.isEmpty()) {
                pendingEndCalls.clear()
            } else {
                pendingEndCalls.removeIf {
                    now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS || it.ownerKey != liveOwner
                }
            }
            return liveOwner
        }
        pendingEndCalls.removeIf { now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS }
        return ""
    }

    internal fun pendingEndCallCountForTest(ownerKey: String? = null): Int =
        synchronized(pendingEndCallsLock) {
            if (ownerKey == null) pendingEndCalls.size
            else pendingEndCalls.count { it.ownerKey == ownerKey }
        }

    private fun evictStaleOwnerResources(newOwnerKey: String) {
        if (newOwnerKey.isEmpty() || (activeLinkOwnerKey.isNotEmpty() && activeLinkOwnerKey != newOwnerKey)) {
            closeSoundPlayer()
        }
        if (newOwnerKey.isEmpty() || (avatarSyncOwnerKey.isNotEmpty() && avatarSyncOwnerKey != newOwnerKey)) {
            avatarSyncJob?.cancel()
            avatarSyncJob = null
            avatarSyncOwnerKey = ""
        }
        if (isCallActive && activeCallOwnerKey != newOwnerKey) {
            hangupCall("owner_switched")
        }
        synchronized(pendingEndCallsLock) {
            if (store != null) {
                prunePendingEndCallsLocked()
            } else if (newOwnerKey.isEmpty()) {
                pendingEndCalls.clear()
            } else {
                pendingEndCalls.removeIf { it.ownerKey != newOwnerKey }
            }
        }
        val liveOwner = store?.loadPairing()?.pairingId ?: newOwnerKey
        val cachedOwner = cachedVmTarget?.ownerKey
        val prewarmOwner = synchronized(prewarmLock) { prewarmedVoiceLink?.target?.ownerKey }
        if (liveOwner.isEmpty() ||
            (cachedOwner != null && cachedOwner != liveOwner) ||
            (prewarmOwner != null && prewarmOwner != liveOwner)
        ) {
            clearPrewarmedVoiceLink(clearVmCache = true)
        }
    }

    private fun hasLiveControlSession(ownerKey: String? = null): Boolean {
        val cur = activeControlLink.get() ?: return false
        if (!cur.session.isReadyAndOpen) {
            activeControlLink.compareAndSet(cur, null)
            return false
        }
        return ownerKey == null || cur.ownerKey == ownerKey
    }

    internal fun handleProvisionCommitted() {
        val ownerKey = store?.loadPairing()?.pairingId ?: return
        evictStaleOwnerResources(ownerKey)
        activeControlLink.updateAndGet { cur ->
            val liveOwner = store?.loadPairing()?.pairingId ?: ""
            if (liveOwner.isNotEmpty() && cur?.ownerKey == liveOwner && cur.session.isReadyAndOpen) cur else null
        }
        refreshStateFromDisk()
        if (store?.matchesPairing(ownerKey) != true) return
        val alreadyConnected = hasLiveControlSession(ownerKey)
        if (!alreadyConnected && (activeLinkOwnerKey != ownerKey || linkLoopJob?.isActive != true)) {
            restartLinkLoop(forOwnerKey = ownerKey, clearVmCache = cachedVmTarget?.ownerKey != ownerKey)
        }
    }

    internal fun handlePairingCompleted(
        expectedOwnerKey: String? = null,
        onDuringDiskLoadForTest: (() -> Unit)? = null,
    ) {
        val st = store
        val current = st?.loadPairing() ?: return
        val ownerKey = current.pairingId
        if (ownerKey.isEmpty() || (expectedOwnerKey != null && expectedOwnerKey != ownerKey)) return
        evictStaleOwnerResources(ownerKey)
        activeControlLink.updateAndGet { cur ->
            val liveOwner = st.loadPairing()?.pairingId ?: ""
            if (liveOwner.isNotEmpty() && cur?.ownerKey == liveOwner && cur.session.isReadyAndOpen) cur else null
        }
        refreshStateFromDiskInternal(onDuringDiskLoadForTest)
        if (!st.matchesPairing(ownerKey)) return
        _state.update { prev ->
            if (!prev.isPaired || prev.pairedOwnerKey != ownerKey || !st.matchesPairing(ownerKey)) {
                prev
            } else {
                prev.copy(
                    pairingWindowOpen = false,
                    pairingRemainingSec = 0,
                    setupOverrideStep = 3,
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
        }
        if (!st.matchesPairing(ownerKey)) return
        val alreadyConnected = hasLiveControlSession(ownerKey)
        if (!alreadyConnected && (activeLinkOwnerKey != ownerKey || linkLoopJob?.isActive != true)) {
            restartLinkLoop(forOwnerKey = ownerKey, clearVmCache = cachedVmTarget?.ownerKey != ownerKey)
        }
    }

    fun unpairDevice() {
        hangupCall("unpair")
        stopBlePairing()
        closeSoundPlayer()
        activeControlLink.set(null)
        activeLinkOwnerKey = ""
        linkStopDeferred?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        avatarSyncJob?.cancel()
        avatarSyncJob = null
        avatarSyncOwnerKey = ""
        val st = store
        st?.unpair()
        val baseDir = storeDir ?: appContext?.let { File(it.filesDir, "musegadget") }
        if (st != null) {
            synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
            if (baseDir != null) {
                AvatarSync.reconcileAndLoadCache(baseDir) { st.loadPairing()?.pairingId ?: "" }
            }
        } else {
            clearPendingEndCalls()
            if (baseDir != null) AvatarSync.clearCache(baseDir)
        }
        clearPrewarmedVoiceLink(clearVmCache = true)
        refreshStateFromDisk()
        _state.update { prev ->
            if (st != null && st.loadPairing() != null) prev
            else prev.copy(
                isPaired = false,
                pairedOwnerKey = "",
                pairedUsername = "",
                linkConnected = false,
                linkStatusText = L10n.t("尚未配對", "未ペアリング", "Not paired"),
                museName = "Muse",
                avatarAssets = AvatarAssets(),
                pinnedNotice = "",
                transcriptText = "",
                setupOverrideStep = 2,
            )
        }
    }

    fun reconnectNow() {
        _state.update { it.copy(errorSeverity = ErrorSeverity.NONE, errorMessage = "") }
        restartLinkLoop()
    }

    fun applyUiPreview(mode: String) {
        when (mode) {
            "standby" -> {
                hangupCall("ui_preview")
                _state.update {
                    it.copy(
                        hasSdkToken = true,
                        isPaired = true,
                        linkConnected = true,
                        linkStatusText = L10n.t("Muse 已連線", "Muse 接続済み", "Muse connected"),
                        wakeWordEnabled = true,
                        callPhase = CallPhase.IDLE,
                        hangupSeconds = 0,
                        hangupWindowSec = 0,
                        hangupDeadlineElapsedMs = 0L,
                        setupOverrideStep = null,
                        errorSeverity = ErrorSeverity.NONE,
                    )
                }
            }
            "speaking" -> _state.update {
                it.copy(
                    callPhase = CallPhase.SPEAKING,
                    transcriptText = "早安。今天台北晴天，最高溫 28 度。上午 10 點有設計檢討的安排。有需要先準備的資料或確認事項嗎？",
                )
            }
            "listening" -> _state.update {
                it.copy(
                    callPhase = CallPhase.LISTENING,
                    transcriptText = "",
                    micRms = 1100,
                )
            }
            "reset" -> {
                hangupCall("ui_preview")
                _state.update {
                    it.copy(
                        callPhase = CallPhase.IDLE,
                        hangupSeconds = 0,
                        hangupWindowSec = 0,
                        hangupDeadlineElapsedMs = 0L,
                        transcriptText = "",
                        setupOverrideStep = null,
                        errorSeverity = ErrorSeverity.NONE,
                        errorMessage = "",
                    )
                }
                refreshStateFromDisk()
            }
        }
    }

    /** Starts a call. [source] is how it was triggered —
     *  "wake" (wake word), "tap" (the on-screen button) or
     *  "adb" (the admin broadcast) — and is what the
     *  detection log records; only wake-started calls are
     *  subject to the false-accept watchdog. */
    fun startVoiceCall(source: String = "tap") {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed < _state.value.postHangupGuardUntilElapsedMs) {
            return
        }
        val st = store ?: return
        val pairing = st.loadPairing()
        if (pairing == null) {
            _state.update { it.copy(setupOverrideStep = if (it.hasSdkToken) 2 else 1) }
            return
        }
        if (!_state.value.hasMicPermission) {
            _state.update {
                it.copy(
                    errorSeverity = ErrorSeverity.NETWORK_WARNING,
                    errorMessage = L10n.t("尚未允許麥克風權限", "マイク権限が許可されていません", "Microphone permission not granted"),
                )
            }
            return
        }

        val callGen: Long
        synchronized(callLock) {
            if (activeCallGen != 0L) {
                return
            }
            if (SystemClock.elapsedRealtime() < _state.value.postHangupGuardUntilElapsedMs) {
                return
            }
            callGen = ++nextCallGen
            activeCallGen = callGen
            activeCallOwnerKey = pairing.pairingId
        }

        closeSoundPlayer()

        // Discard pre-wake audio so the spoken "Hey Muse" wake phrase (and local wake chime)
        // is never transmitted to Muse as a user chat utterance.
        preRollBuffer.startCapture(
            includePreRoll = false,
            muteUntilElapsedMs = SystemClock.elapsedRealtime() + WAKE_CHIME_MUTE_MS,
        )
        detectorResetRequested.set(true)
        wakeDisplayAndBringToFront()
        EarconPlayer.playWakeChime()

        // The transport for this call, decided once here: a
        // selected destination forces the video path (the only
        // one that can carry the thread ID in SDK v0.1.0); the
        // main chat follows the 音声/映像 setting. Kept in the
        // state as callUsesVideo so the call screen renders the
        // path actually used. The destination ID itself is
        // never logged — only that one is set.
        val destSelected = selectedDestination() != null
        val callVideo = DestinationPolicy.useVideoCall(destSelected, _state.value.videoCallEnabled)

        _state.update { s ->
            if (isCallGenActive(callGen)) {
                s.copy(
                    callPhase = CallPhase.CONNECTING,
                    hangupSeconds = 0,
                    hangupWindowSec = 0,
                    hangupDeadlineElapsedMs = 0L,
                    callEndsAtElapsedMs = SystemClock.elapsedRealtime() + s.sessionLimitSec * 1000L,
                    transcriptText = "",
                    callUsesVideo = callVideo,
                    liveVideoActive = false,
                    videoTransport = "",
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            } else s
        }
        diagLog("Diag: Call start sessionLimitSec=" + _state.value.sessionLimitSec)
        diagLog(
            "Diag: Call path: " + when {
                callVideo && destSelected -> "video (destination set; the video path carries the thread_id)"
                callVideo -> "video (main chat, video setting)"
                else -> "audio (main chat, audio setting)"
            },
        )
        lastCallVoiceMs = SystemClock.elapsedRealtime()
        lastCallBusyMs = lastCallVoiceMs
        userSpeechStartedMs = 0L
        lastReplyWasQuestion = false
        recordCallStart(source, callVideo)
        if (source == "wake") {
            // False-accept watchdog (wake-started calls
            // only): once the call connects, if the mic never
            // picks up a person speaking toward the device
            // within FalseAcceptPolicy.WINDOW_MS, the wake is
            // judged a false accept and the call is hung up.
            // The audio loop feeds the probe frame by frame.
            val probe = FalseAcceptPolicy.Probe()
            falseAcceptProbe = probe
            falseAcceptProbeGen = callGen
            scope.launch {
                // Count only time spent LISTENING toward the
                // window. Wall-clock from connect cut real
                // calls mid-reply: the greeting plus a long
                // answer easily exceeds 12s while the user is
                // still just listening and has had no chance
                // to speak yet (Rakuten Hand 5G, 2026-12-31).
                // While Muse speaks or thinks, the window
                // pauses; a false accept still gets hung up
                // after 12s of actual listening with no
                // voice-level input.
                var listeningMs = 0L
                while (isCallGenActive(callGen)) {
                    if (falseAcceptProbe !== probe) return@launch
                    if (probe.heardVoice) return@launch
                    if (_state.value.callPhase == CallPhase.LISTENING) {
                        listeningMs += 200L
                    }
                    if (probe.shouldAutoHangup(listeningMs)) {
                        diagLog(
                            "Diag: False-accept watchdog: no voice-level input" +
                                " (maxRms=" + probe.maxRms.toInt() + "), auto hangup",
                        )
                        callEndMaxRms = probe.maxRms.toInt()
                        hangupCall("auto_false_accept")
                        return@launch
                    }
                    delay(200L)
                }
            }
        }

        val launchedJob = scope.launch {
            val pm = appContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "echomuse:voicecall")?.apply {
                acquire()
            }
            @Suppress("DEPRECATION")
            val screenWl = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "echomuse:callscreen",
            )?.apply {
                acquire()
            }
            var track: AndroidPcm24kTrack? = null
            var voiceLinkStop: CompletableDeferred<Unit>? = null
            val callStartMs = SystemClock.elapsedRealtime()
            var finishedReason: String? = null
            try {
                val ownerKey = pairing.pairingId
                val apiRoot = ServerHosts.apiRoot(pairing.apiUrlV2)
                flushPendingEndCalls(ownerKey)

                suspend fun openFreshVoiceSession(allowCache: Boolean): Pair<LinkSession, CompletableDeferred<Unit>>? {
                    if (!isCallGenActive(callGen)) return null
                    var targetVmId = ""
                    var targetToken = ""
                    var targetNoiseHost = ServerHosts.noiseHost(pairing.noiseHost)

                    val cached = cachedVmTarget
                    if (allowCache &&
                        cached != null &&
                        cached.ownerKey == ownerKey &&
                        (SystemClock.elapsedRealtime() - cached.cachedAtElapsedMs) < VM_CACHE_MAX_AGE_MS
                    ) {
                        targetVmId = cached.vmId
                        targetToken = cached.vmAuthToken
                        targetNoiseHost = cached.noiseHost
                        Log.i(TAG, "startVoiceCall: using cached VM target $targetVmId (skip GET /vms)")
                    } else {
                        var (vms, status) = MuseApi.fetchVmsWithStatus(pairing.accessToken, apiRoot)
                        if (!isCallGenActive(callGen)) return null
                        if (status == 401) {
                            val (updated, _) = rotateDeviceTokenWithStatus(pairing)
                            if (!isCallGenActive(callGen) || !st.matchesPairing(ownerKey)) return null
                            if (!updated) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen)) s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = L10n.t("無法更新 token。請稍後再試一次。", "トークンを更新できませんでした。しばらくして再試行してください。", "Could not refresh the token. Please retry later."),
                                    ) else s
                                }
                                return null
                            }
                            val refreshed = st.loadPairing()?.takeIf { it.pairingId == ownerKey } ?: return null
                            val retry = MuseApi.fetchVmsWithStatus(refreshed.accessToken, apiRoot)
                            vms = retry.first
                            status = retry.second
                        }
                        if (!isCallGenActive(callGen)) return null
                        if (vms.isEmpty()) {
                            _state.update { s ->
                                if (isCallGenActive(callGen)) {
                                    s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = if (isNetworkOnline()) "無法取得 Muse VM 清單 (HTTP ${status ?: "連線失敗"})" else L10n.t("Wi-Fi 已中斷", "Wi-Fiが切断されています", "Wi-Fi is disconnected"),
                                    )
                                } else s
                            }
                            return null
                        }
                        val targetVm: MuseVmEntry = MuseApi.selectVm(vms, pairing.preferredVmId) ?: vms.first()
                        targetVmId = MuseApi.vmSessionId(targetVm)
                        targetToken = targetVm.vmAuthToken
                        if (targetVmId.isEmpty()) {
                            _state.update { s ->
                                if (isCallGenActive(callGen)) {
                                    s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = L10n.t("無法解析要連線的 Muse VM ID", "接続先Muse VM IDが解決できませんでした", "Could not resolve the Muse VM ID"),
                                    )
                                } else s
                            }
                            return null
                        }
                        cacheVmTarget(ownerKey, targetVmId, targetToken, targetNoiseHost, apiRoot)
                    }

                    val dummyDesc = buildDeviceDescription(pairing.nodeId)
                    for (attempt in 1..2) {
                        if (!isCallGenActive(callGen)) return null
                        val stopDef = CompletableDeferred<Unit>()
                        val candidate = LinkSession(
                            noiseHost = targetNoiseHost,
                            vmId = targetVmId,
                            vmAuthToken = targetToken,
                            device = dummyDesc,
                            registerDevice = false,
                            appId = "hatch-web",
                            ownerGuard = { st.matchesPairing(ownerKey) },
                        )
                        val sessJob = launch {
                            val outcome = candidate.run(stopDef)
                            if (outcome == LinkOutcome.UNREACHABLE && attempt == 1 && isCallGenActive(callGen)) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                        s.copy(callPhase = CallPhase.WAKING_VM)
                                    } else s
                                }
                                st.wake(pairing, targetVmId)
                            }
                        }
                        try {
                            candidate.waitTransportReady(20_000L)
                            if (!isCallGenActive(callGen)) {
                                stopDef.complete(Unit)
                                sessJob.cancel()
                                return null
                            }
                            return candidate to stopDef
                        } catch (e: CancellationException) {
                            stopDef.complete(Unit)
                            sessJob.cancel()
                            throw e
                        } catch (_: Exception) {
                            stopDef.complete(Unit)
                            sessJob.join()
                            if (!isCallGenActive(callGen)) return null
                            if (attempt == 1) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                        s.copy(callPhase = CallPhase.WAKING_VM)
                                    } else s
                                }
                                delay(4000L)
                                if (!isCallGenActive(callGen)) return null
                                val latestAccess = st.loadPairing()?.takeIf { it.pairingId == ownerKey }?.accessToken ?: return null
                                val refreshedVms = MuseApi.fetchVmsWithStatus(latestAccess, apiRoot).first
                                val updated = MuseApi.selectVm(refreshedVms, targetVmId)
                                if (updated != null) {
                                    targetVmId = MuseApi.vmSessionId(updated).ifEmpty { targetVmId }
                                    targetToken = updated.vmAuthToken
                                    cacheVmTarget(ownerKey, targetVmId, targetToken, targetNoiseHost, apiRoot)
                                }
                            }
                        }
                    }
                    _state.update { s ->
                        if (isCallGenActive(callGen)) {
                            s.copy(
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = L10n.t("連線 Muse VM 逾時。請稍後再試一次。", "Muse VMへの接続がタイムアウトしました。しばらくして再試行してください。", "Connection to the Muse VM timed out. Please retry later."),
                            )
                        } else s
                    }
                    return null
                }

                if (!isCallGenActive(callGen)) return@launch
                val createdTrack = AndroidPcm24kTrack()
                synchronized(callLock) {
                    if (!isCallGenActive(callGen)) {
                        createdTrack.close()
                        return@launch
                    }
                    track = createdTrack
                    activeCallTrack = createdTrack
                }

                val pcmSource = object : VoicePcmSource {
                    override suspend fun nextFrame(): ByteArray? {
                        while (isCallGenActive(callGen)) {
                            val frame = preRollBuffer.pollTriggeredFrame()
                            if (frame != null) return frame
                            delay(10L)
                        }
                        return null
                    }

                    override fun backlogBytes(): Int? {
                        val b = preRollBuffer.backlogBytes()
                        return if (b > RealtimeVoiceCall.FRAME_BYTES) b else null
                    }
                }

                // The SDK's CallSilenceTimer has fixed internal
                // timeouts (7s initial / 15s / 30s after a
                // question) with no setter, and the SDK exposes
                // no "user started speaking" event: the server's
                // input_audio_buffer.speech_started only reaches
                // silenceTimer.speech() inside the SDK. The app
                // therefore owns the silence policy (settings:
                // 無音で終了) and hangs up itself at the chosen
                // limit (0 = never), while using the SDK timer
                // as a speech-started detector:
                //
                // primeSilenceTimer() parks the SDK timer in its
                // last-5s display state (displayed = 5, 4.9s
                // left) and re-parks it every 2s so it never
                // expires on its own. When the SDK then calls
                // speech() — on speech_started, on sustained
                // mic level, or on turn_started — its next
                // watchdog tick recomputes a full 15s remaining
                // and publishes onCountdown(0). That 0, seen
                // while LISTENING and not right after Muse was
                // busy (busy ticks publish the same 0), means
                // the user just started talking: clear the
                // app countdown at once instead of waiting for
                // the utterance to end. Mic-RMS detection in
                // the capture loop stays as a second input;
                // on the Rakuten Hand its 120 RMS bar is rarely
                // crossed, which is why the countdown used to
                // stop only when speech ended.
                // When primeSilenceTimer last parked the SDK
                // timer (kept for diagnostics). layout35 removed
                // the anti-artifact guard windows that used it:
                // they swallowed genuine speech starts and the
                // countdown ran mid-speech (see below). A busy
                // tick right after a park can still publish
                // onCountdown(0) as an artifact, but the 10s
                // hold cap in the watchdog bounds that.
                val lastPrimeMs = java.util.concurrent.atomic.AtomicLong(0L)
                val silenceTimer = CallSilenceTimer { seconds ->
                    if (seconds == 0 && isCallGenActive(callGen) &&
                        _state.value.callPhase == CallPhase.LISTENING
                    ) {
                        val nowMs = SystemClock.elapsedRealtime()
                        // layout35: no prime/busy guard window
                        // here. The old guards (400ms after a
                        // re-park, 700ms after Muse was busy)
                        // swallowed this one-shot display flip
                        // for genuine speech starts in those
                        // windows (e.g. a quick reply right
                        // after Muse finished); displayed was
                        // already 0 afterwards and every later
                        // re-park re-published inside the prime
                        // window, so the flip was never accepted
                        // while the user kept talking — the
                        // yellow frame swept down mid-speech and
                        // only stopped at utterance end (turn ->
                        // busy). Accepting a rare busy-tick
                        // artifact instead only holds the
                        // countdown for the capped 10s below and
                        // resumes from holdUntil, the safe side.
                        lastCallVoiceMs = nowMs
                        userSpeechStartedMs = nowMs
                        _state.update { st ->
                            if (isCallGenActive(callGen)) {
                                st.copy(
                                    hangupSeconds = 0,
                                    hangupWindowSec = 0,
                                    hangupDeadlineElapsedMs = 0L,
                                )
                            } else st
                        }
                    }
                }
                fun primeSilenceTimer() {
                    lastPrimeMs.set(SystemClock.elapsedRealtime())
                    silenceTimer.speech()
                    // Park 10.1s into the 15s timeout: 4.9s
                    // remain, so the published display is 5.
                    silenceTimer.expired(
                        false,
                        System.nanoTime() / 1_000_000L - 10_100L,
                    )
                }
                launch {
                    while (isCallGenActive(callGen)) {
                        primeSilenceTimer()
                        delay(2_000L)
                    }
                }
                launch {
                    var prevPhase = CallPhase.IDLE
                    while (isCallGenActive(callGen)) {
                        delay(200L)
                        if (!isCallGenActive(callGen)) break
                        val nowMs = SystemClock.elapsedRealtime()
                        val phase = _state.value.callPhase
                        if (phase != CallPhase.LISTENING) {
                            lastCallBusyMs = nowMs
                            userSpeechStartedMs = 0L
                        } else {
                            if (prevPhase != CallPhase.LISTENING) {
                                // Re-arm speech-started detection
                                // right away; busy ticks will
                                // have cleared the parked display.
                                primeSilenceTimer()
                            }
                            val speechStartMs = userSpeechStartedMs
                            if (speechStartMs != 0L) {
                                // The user is mid-utterance (or
                                // was, with no turn following):
                                // keep the silence clock at zero
                                // until the phase leaves LISTENING,
                                // but only for 10s past the speech
                                // start. A genuine utterance ends
                                // in a turn (phase leaves LISTENING)
                                // well inside that; a stray
                                // speech_started (echo, busy-tick
                                // artifact) must not suppress the
                                // countdown for a minute, which is
                                // what layout14 did on device: the
                                // frame never appeared. On expiry
                                // the silence clock resumes from
                                // speechStart+10s, not from now, so
                                // the frame still comes up promptly.
                                val holdUntilMs = speechStartMs + 10_000L
                                if (nowMs <= holdUntilMs) {
                                    lastCallVoiceMs = nowMs
                                } else {
                                    if (lastCallVoiceMs < holdUntilMs) {
                                        lastCallVoiceMs = holdUntilMs
                                    }
                                    userSpeechStartedMs = 0L
                                }
                            }
                        }
                        prevPhase = phase
                        val chosenSec = _state.value.silenceTimeoutSec
                        var showSec = 0
                        var windowSec = 0
                        var deadlineMs = 0L
                        if (chosenSec > 0 && phase == CallPhase.LISTENING) {
                            val effectiveSec = if (lastReplyWasQuestion) {
                                minOf(chosenSec * 2, 240)
                            } else {
                                chosenSec
                            }
                            val lastActivityMs = maxOf(lastCallVoiceMs, lastCallBusyMs)
                            val remainingMs = effectiveSec * 1000L - (nowMs - lastActivityMs)
                            if (remainingMs <= 0L) {
                                diagLog(
                                    "Diag: Silence timeout (" + effectiveSec +
                                        "s, setting=" + chosenSec + "s), auto hangup",
                                )
                                hangupCall("idle_timeout")
                                break
                            }
                            // Publish the countdown from the frame
                            // lead (settings) or the last 5s for
                            // the header text, whichever is
                            // earlier; the header text follows the
                            // same lead so frame and text start
                            // together. The frame window never
                            // exceeds the effective limit, so a
                            // lead longer than the silence setting
                            // just shows the frame for the whole
                            // listening stretch, sweeping from full.
                            val leadSec = _state.value.countdownFrameLeadSec
                            val publishSec = maxOf(leadSec, 5)
                            if (remainingMs <= publishSec * 1000L) {
                                showSec = ((remainingMs + 999L) / 1000L).toInt()
                                windowSec = if (leadSec > 0) {
                                    minOf(leadSec, effectiveSec)
                                } else {
                                    0
                                }
                                deadlineMs = lastActivityMs + effectiveSec * 1000L
                            }
                        }
                        if (_state.value.hangupSeconds != showSec ||
                            _state.value.hangupWindowSec != windowSec ||
                            _state.value.hangupDeadlineElapsedMs != deadlineMs
                        ) {
                            _state.update {
                                if (isCallGenActive(callGen)) {
                                    it.copy(
                                        hangupSeconds = showSec,
                                        hangupWindowSec = windowSec,
                                        hangupDeadlineElapsedMs = deadlineMs,
                                    )
                                } else {
                                    it
                                }
                            }
                        }
                    }
                }
                var activeRespId: String? = null
                val transcriptBuilder = StringBuilder()
                var readyReceived = false

                fun buildCall(session: LinkSession, usedPrewarmed: Boolean): RealtimeVoiceCall =
                    RealtimeVoiceCall(
                        session = session,
                        deviceId = pairing.nodeId,
                        screen = true,
                        halfDuplex = true,
                        silenceTimer = silenceTimer,
                        overallTimeoutSec = _state.value.sessionLimitSec.toDouble(),
                        onRemoteCleanupFailed = { failedCallId, bodyBytes ->
                            enqueuePendingEndCall(ownerKey, failedCallId, bodyBytes)
                        },
                        onEvent = { ev ->
                            if (!isCallGenActive(callGen)) return@RealtimeVoiceCall
                            when (ev) {
                                is VoiceCallEvent.Ready -> {
                                    readyReceived = true
                                    val elapsed = SystemClock.elapsedRealtime() - callStartMs
                                    Log.i(TAG, "VoiceCall READY in ${elapsed}ms (prewarmed=$usedPrewarmed)")
                                    preRollBuffer.muteUntil(SystemClock.elapsedRealtime() + READY_CHIME_MUTE_MS)
                                    EarconPlayer.playReadyChime()
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.LISTENING)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.WorkingChanged -> {
                                    if (ev.working) {
                                        disarmFalseAcceptWatchdog(callGen)
                                        lastCallBusyMs = SystemClock.elapsedRealtime()
                                        userSpeechStartedMs = 0L
                                    }
                                    _state.update { s ->
                                        if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                        else if (ev.working) s.copy(callPhase = CallPhase.THINKING)
                                        else if (!ev.working && s.callPhase == CallPhase.THINKING) s.copy(callPhase = CallPhase.LISTENING)
                                        else s
                                    }
                                }
                                is VoiceCallEvent.TranscriptDelta -> {
                                    val cleaned = sanitizeDisplayText(ev.text)
                                    if (ev.responseId != activeRespId) {
                                        if (activeRespId != null && ev.responseId != null) {
                                            disarmFalseAcceptWatchdog(callGen)
                                        }
                                        activeRespId = ev.responseId
                                        if (transcriptBuilder.isNotEmpty()) transcriptBuilder.append("\n\n")
                                    }
                                    transcriptBuilder.append(cleaned)
                                    silenceTimer.reply(transcriptBuilder.takeLast(32).toString())
                                    lastCallBusyMs = SystemClock.elapsedRealtime()
                                    lastReplyWasQuestion = isQuestionReply(
                                        transcriptBuilder.takeLast(32).toString(),
                                    )
                                    val textNow = transcriptBuilder.toString().takeLast(2400)
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.SPEAKING, transcriptText = textNow)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.TranscriptDone -> {
                                    val cleaned = sanitizeDisplayText(ev.text)
                                    if (cleaned.isNotEmpty()) {
                                        silenceTimer.reply(cleaned)
                                        lastCallBusyMs = SystemClock.elapsedRealtime()
                                        lastReplyWasQuestion = isQuestionReply(cleaned)
                                        if (transcriptBuilder.isEmpty()) {
                                            transcriptBuilder.append(cleaned)
                                        }
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                                s.copy(transcriptText = transcriptBuilder.toString().takeLast(2400))
                                            } else s
                                        }
                                    }
                                }
                                is VoiceCallEvent.AudioLevel -> {
                                    _state.update { s ->
                                        if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                        else {
                                            if (ev.speaking) {
                                                lastCallBusyMs = SystemClock.elapsedRealtime()
                                            }
                                            val nextPhase = when {
                                                ev.speaking -> CallPhase.SPEAKING
                                                s.callPhase == CallPhase.SPEAKING -> CallPhase.LISTENING
                                                else -> s.callPhase
                                            }
                                            s.copy(micRms = ev.micRms, callPhase = nextPhase)
                                        }
                                    }
                                }
                                is VoiceCallEvent.PlaybackFlushed -> {
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.LISTENING)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.InputSuppressed -> {
                                    userSpeechStartedMs = 0L
                                }
                            }
                        },
                    )

                val useVideoCall = callVideo
                h264Decoder.resetSession()

                suspend fun runOnSession(session: LinkSession, usedPrewarmed: Boolean) {
                    if (!isCallGenActive(callGen)) return
                    if (useVideoCall) {
                        val vcall = RealtimeVideoCall(
                            session = session,
                            deviceId = pairing.nodeId,
                            videoSink = h264Decoder,
                            // Destination side chat: the SDK's
                            // video call carries the thread ID
                            // into the join (see docs/
                            // destination-chat.md). The ID value
                            // itself is never logged.
                            threadId = selectedDestination()?.id,
                            halfDuplex = true,
                            silenceTimer = silenceTimer,
                            overallTimeoutSec = _state.value.sessionLimitSec.toDouble(),
                            onRemoteCleanupFailed = { failedCallId, bodyBytes ->
                                enqueuePendingEndCall(ownerKey, failedCallId, bodyBytes)
                            },
                            onEvent = { ev ->
                                if (!isCallGenActive(callGen)) return@RealtimeVideoCall
                                when (ev) {
                                    is VideoCallEvent.Connected -> {
                                        readyReceived = true
                                        val elapsed = SystemClock.elapsedRealtime() - callStartMs
                                        Log.i(TAG, "VideoCall READY in ${elapsed}ms via ${ev.transport} (prewarmed=$usedPrewarmed)")
                                        preRollBuffer.muteUntil(SystemClock.elapsedRealtime() + READY_CHIME_MUTE_MS)
                                        EarconPlayer.playReadyChime()
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                                s.copy(callPhase = CallPhase.LISTENING, videoTransport = ev.transport)
                                            } else s
                                        }
                                    }
                                    is VideoCallEvent.VideoFrame -> {
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) &&
                                                s.callPhase != CallPhase.IDLE &&
                                                (s.liveVideoWidth != ev.width || s.liveVideoHeight != ev.height)
                                            ) {
                                                s.copy(liveVideoWidth = ev.width, liveVideoHeight = ev.height)
                                            } else s
                                        }
                                    }
                                    is VideoCallEvent.AudioLevel -> {
                                        _state.update { s ->
                                            if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                            else {
                                                if (ev.speaking) {
                                                lastCallBusyMs = SystemClock.elapsedRealtime()
                                            }
                                            val nextPhase = if (ev.speaking) CallPhase.SPEAKING else CallPhase.LISTENING
                                                s.copy(micRms = ev.micRms, callPhase = nextPhase)
                                            }
                                        }
                                    }
                                }
                            },
                        )
                        synchronized(callLock) {
                            if (!isCallGenActive(callGen)) return
                            currentVideoCall = vcall
                        }
                        val reason = vcall.run(pcmSource, track!!)
                        finishedReason = reason
                        Log.i(TAG, "Call finished: $reason")
                    } else {
                        val vcall = buildCall(session, usedPrewarmed)
                        synchronized(callLock) {
                            if (!isCallGenActive(callGen)) return
                            currentVoiceCall = vcall
                        }
                        val reason = vcall.run(pcmSource, track!!)
                        finishedReason = reason
                        Log.i(TAG, "Call finished: $reason")
                    }
                }

                val prewarmed = takePrewarmedVoiceLink(ownerKey)
                if (prewarmed != null) {
                    voiceLinkStop = prewarmed.stopSignal
                    Log.i(TAG, "startVoiceCall: fast-path prewarmed Noise session (${SystemClock.elapsedRealtime() - callStartMs}ms, video=$useVideoCall)")
                    try {
                        runOnSession(prewarmed.session, usedPrewarmed = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (readyReceived || !isCallGenActive(callGen)) throw e
                        Log.w(TAG, "Prewarmed session failed before Ready (${e.message}); retrying with fresh session")
                        synchronized(callLock) {
                            if (isCallGenActive(callGen)) {
                                currentVoiceCall = null
                                currentVideoCall = null
                            }
                        }
                        voiceLinkStop?.complete(Unit)
                        voiceLinkStop = null
                        cachedVmTarget = null
                        val fresh = openFreshVoiceSession(allowCache = false) ?: return@launch
                        voiceLinkStop = fresh.second
                        runOnSession(fresh.first, usedPrewarmed = false)
                    }
                } else {
                    val fresh = openFreshVoiceSession(allowCache = true) ?: return@launch
                    voiceLinkStop = fresh.second
                    Log.i(TAG, "startVoiceCall: fresh Noise transport ready in ${SystemClock.elapsedRealtime() - callStartMs}ms (video=$useVideoCall)")
                    runOnSession(fresh.first, usedPrewarmed = false)
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                if (isCallGenActive(callGen)) {
                    _state.update {
                        it.copy(
                            errorSeverity = ErrorSeverity.NETWORK_WARNING,
                            errorMessage = L10n.t("通話錯誤: ${e.message ?: "已中斷"}", "通話エラー: ${e.message ?: "切断されました"}", "Call error: ${e.message ?: "disconnected"}"),
                        )
                    }
                }
            } finally {
                var endedAsActiveCall = false
                synchronized(callLock) {
                    if (activeCallGen == callGen) {
                        endedAsActiveCall = true
                        activeCallGen = 0L
                        activeCallOwnerKey = ""
                        activeCallJob = null
                        currentVoiceCall = null
                        currentVideoCall = null
                        activeCallTrack = null
                    }
                }
                voiceLinkStop?.complete(Unit)
                try {
                    track?.close()
                } catch (_: Exception) {
                }
                if (endedAsActiveCall) {
                    h264Decoder.resetSession()
                    preRollBuffer.reset()
                    detectorResetRequested.set(true)
                    EarconPlayer.playEndChime()
                    _state.update {
                        it.copy(
                            callPhase = CallPhase.IDLE,
                            hangupSeconds = 0,
                            hangupWindowSec = 0,
                            hangupDeadlineElapsedMs = 0L,
                            callEndsAtElapsedMs = 0L,
                            micRms = 0,
                            callUsesVideo = false,
                            liveVideoActive = false,
                            videoTransport = "",
                            postHangupGuardUntilElapsedMs = SystemClock.elapsedRealtime() + POST_HANGUP_GUARD_MS,
                        )
                    }
                    if (_state.value.isPaired && _state.value.linkConnected) {
                        ensurePrewarmedVoiceLink(delayMs = 500L)
                        triggerAvatarSync(delayMs = 1_500L)
                    }
                    // Carry the SDK's own end reason
                    // (idle_timeout / overall_timeout /
                    // ready_timeout / ...) into the detection
                    // log instead of a generic "finished", so
                    // a cut call can be told apart from a
                    // false-accept auto-hangup afterwards.
                    recordCallEnd(
                        finishedReason?.replace(' ', '_')?.takeIf { it.isNotBlank() }
                            ?: "finished",
                        callEndMaxRms,
                    )
                    callEndMaxRms = null
                    falseAcceptProbe = null
                    falseAcceptProbeGen = 0L
                    diagLog("Diag: Call end (call job finished)")
                }
                try {
                    if (screenWl?.isHeld == true) screenWl.release()
                } catch (_: Exception) {
                }
                try {
                    if (wl?.isHeld == true) wl.release()
                } catch (_: Exception) {
                }
            }
        }
        synchronized(callLock) {
            if (activeCallGen == callGen) {
                activeCallJob = launchedJob
            } else {
                launchedJob.cancel()
            }
        }
    }

    private fun wakeDisplayAndBringToFront() {
        val ctx = appContext ?: return
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            @Suppress("DEPRECATION")
            val pulse = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "echomuse:wakeword_wakeup",
            )
            pulse?.acquire(10_000L)
        } catch (_: Exception) {
        }
        try {
            val launch = Intent(ctx, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
            ctx.startActivity(launch)
        } catch (_: Exception) {
        }
    }

    fun bargeInCall() {
        val voice = currentVoiceCall
        val video = currentVideoCall
        if (voice == null && video == null) return
        scope.launch {
            try {
                voice?.bargeIn()
                video?.bargeIn()
            } catch (_: Exception) {
            }
        }
    }

    /** layout35: clean shutdown for the settings "アプリを終了"
     *  button, so the owner can stop the app before an
     *  overwrite install instead of updating it while it runs.
     *  Stops call / security watch / camera preview / speech /
     *  web setup. Pairing and settings on disk are untouched,
     *  so the next launch comes up paired as usual. The
     *  activity stops the foreground service and finishes. */
    fun shutdownForExit() {
        diagLog("Diag: Shutdown for exit requested")
        try { hangupCall("app_exit") } catch (_: Exception) {}
        try { stopSecurityMode("app_exit") } catch (_: Exception) {}
        try { stopPhotoReplySpeech("app_exit") } catch (_: Exception) {}
        try { closeSoundPlayer() } catch (_: Exception) {}
        try { stopWebSetup() } catch (_: Exception) {}
        scope.launch {
            try { CameraController.close() } catch (_: Exception) {}
            try { CameraController.closeSecurity() } catch (_: Exception) {}
        }
    }

    fun hangupCall(reason: String = "user_hangup") {
        diagLog("Diag: hangupCall reason=" + reason)
        var jobToCancel: Job? = null
        var voiceToStop: RealtimeVoiceCall? = null
        var videoToStop: RealtimeVideoCall? = null
        var trackToRelease: AndroidPcm24kTrack? = null
        var wasActive = false
        val guardUntil = SystemClock.elapsedRealtime() + POST_HANGUP_GUARD_MS

        synchronized(callLock) {
            if (activeCallGen != 0L || _state.value.callPhase != CallPhase.IDLE) {
                wasActive = true
                activeCallGen = 0L
                activeCallOwnerKey = ""
                jobToCancel = activeCallJob
                activeCallJob = null
                voiceToStop = currentVoiceCall
                currentVoiceCall = null
                videoToStop = currentVideoCall
                currentVideoCall = null
                trackToRelease = activeCallTrack
                activeCallTrack = null
            }
        }

        preRollBuffer.reset()
        detectorResetRequested.set(true)
        h264Decoder.resetSession()

        _state.update {
            it.copy(
                callPhase = CallPhase.IDLE,
                hangupSeconds = 0,
                hangupWindowSec = 0,
                hangupDeadlineElapsedMs = 0L,
                callEndsAtElapsedMs = 0L,
                micRms = 0,
                callUsesVideo = false,
                liveVideoActive = false,
                videoTransport = "",
                postHangupGuardUntilElapsedMs = guardUntil,
            )
        }

        if (wasActive) {
            recordCallEnd(reason, callEndMaxRms)
            callEndMaxRms = null
            falseAcceptProbe = null
            falseAcceptProbeGen = 0L
            EarconPlayer.playEndChime()
        }

        val tr = trackToRelease
        if (tr != null) {
            scope.launch {
                try {
                    tr.close()
                } catch (_: Exception) {
                }
            }
        }
        voiceToStop?.requestHangup(reason)
        videoToStop?.requestHangup(reason)
        jobToCancel?.cancel()

        if (wasActive && _state.value.isPaired && _state.value.linkConnected) {
            ensurePrewarmedVoiceLink(delayMs = 700L)
            triggerAvatarSync(delayMs = 1_500L)
        }
    }

    private fun clearPendingEndCalls() {
        synchronized(pendingEndCallsLock) {
            pendingEndCalls.clear()
        }
    }

    internal fun enqueuePendingEndCall(
        ownerKey: String,
        callId: String,
        bodyBytes: ByteArray,
        autoFlush: Boolean = true,
    ) {
        if (ownerKey.isEmpty()) return
        val st = store
        if (st != null && !st.matchesPairing(ownerKey)) return
        val now = SystemClock.elapsedRealtime()
        val queued = synchronized(pendingEndCallsLock) {
            if (st != null && !st.matchesPairing(ownerKey)) {
                pendingEndCalls.removeIf { it.ownerKey != (st.loadPairing()?.pairingId ?: "") }
                false
            } else {
                pendingEndCalls.removeIf {
                    now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS ||
                        it.ownerKey != ownerKey ||
                        it.callId == callId
                }
                while (pendingEndCalls.size >= 4) {
                    pendingEndCalls.removeFirst()
                }
                pendingEndCalls.addLast(
                    PendingEndCall(
                        ownerKey = ownerKey,
                        callId = callId,
                        bodyBytes = bodyBytes,
                        createdAtElapsedMs = now,
                    )
                )
                true
            }
        }
        if (!queued) return
        Log.w(TAG, "Queued fallback /voice/end-call cleanup for call_id=$callId")
        if (autoFlush) {
            scope.launch {
                flushPendingEndCalls(ownerKey)
            }
        }
    }

    internal suspend fun flushPendingEndCalls(
        ownerKey: String,
        onBeforeSnapshotLockForTest: (() -> Unit)? = null,
        requestTimeoutMs: Long = 5_000L,
    ) = endCallFlushMutex.withLock {
        if (ownerKey.isEmpty()) return@withLock
        val st = store
        if (st != null && !st.matchesPairing(ownerKey)) {
            synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
            return@withLock
        }
        val link = activeControlLink.get() ?: return@withLock
        if (link.ownerKey != ownerKey) return@withLock
        val ctrlSession = link.session
        if (!ctrlSession.isReadyAndOpen) return@withLock
        onBeforeSnapshotLockForTest?.invoke()
        val now = SystemClock.elapsedRealtime()
        val snapshot = synchronized(pendingEndCallsLock) {
            val liveOwner = prunePendingEndCallsLocked(now)
            if (st != null && liveOwner != ownerKey) {
                emptyList()
            } else {
                pendingEndCalls.filter { it.ownerKey == ownerKey }
            }
        }
        for (item in snapshot) {
            if (item.ownerKey != link.ownerKey) continue
            if (st != null && !st.matchesPairing(ownerKey)) break
            if (activeControlLink.get() !== link || !ctrlSession.isReadyAndOpen) break
            var done = false
            try {
                val (status, resp) = ctrlSession.request(
                    method = "POST",
                    path = "/voice/end-call",
                    body = item.bodyBytes,
                    headers = listOf(NoiseHeader("Content-Type", "application/json")),
                    timeoutMs = requestTimeoutMs,
                )
                if (status in 200..299) {
                    val json = runCatching { JSONObject(String(resp, Charsets.UTF_8)) }.getOrNull()
                    val res = json?.optJSONObject("result")
                    if (json?.optBoolean("ok", false) == true && res?.optBoolean("ok", false) == true) {
                        done = true
                        Log.i(TAG, "Fallback /voice/end-call acknowledged for call_id=${item.callId}")
                    }
                } else if (status in 400..499) {
                    done = true
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Fallback /voice/end-call timed out for call_id=${item.callId}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Fallback /voice/end-call retry failed for call_id=${item.callId}: ${e.message}")
            }
            synchronized(pendingEndCallsLock) {
                prunePendingEndCallsLocked()
                val match = pendingEndCalls.firstOrNull { it.callId == item.callId && it.ownerKey == ownerKey }
                if (match != null) {
                    if (done || match.attempts + 1 >= 3) {
                        pendingEndCalls.remove(match)
                    } else {
                        match.attempts += 1
                    }
                }
            }
        }
    }

    private fun sanitizeDisplayText(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                if (ch == '\n' || ch == '\t' || ch.code >= 0x20) append(ch)
            }
        }

    private fun ensureBackgroundLoops() {
        ensureLinkLoop()
        ensureTokenRotationLoop()
        ensureAvatarSyncLoop()
        ensureDiagWatch()
        ensureBoardLoop()
        ensureNightScheduleLoop()
        if (_state.value.hasMicPermission) {
            ensureAudioLoop()
        }
    }

    // Diag: watch link / pairing-window state transitions and log them once per change.
    private fun ensureDiagWatch() {
        if (diagWatchJob?.isActive == true) return
        diagWatchJob = scope.launch {
            var prevLink: Boolean? = null
            var prevPairing: Boolean? = null
            _state.collect { st ->
                val pl = prevLink
                if (pl != null && pl != st.linkConnected) {
                    diagLog("Diag: linkConnected -> " + st.linkConnected + " (" + st.linkStatusText + ")")
                }
                prevLink = st.linkConnected
                val pp = prevPairing
                if (pp != null && pp != st.pairingWindowOpen) {
                    diagLog("Diag: pairingWindow -> " + if (st.pairingWindowOpen) "open" else "closed")
                }
                prevPairing = st.pairingWindowOpen
            }
        }
    }

    // Standby board (weather / warnings). Fetching follows the tablet
    // boards' cadence: warnings and the precipitation sentence ride the
    // info cadence (15 min from 04:30 to 10:00, hourly otherwise); the
    // forecast refreshes hourly. Fetches are skipped while a call is
    // active; failures keep the last values, but only for up to
    // BOARD_STALE_MS (3h) — past that the element is hidden rather
    // than shown stale. With no region selected, only the region
    // candidate lists are maintained and the board itself stays empty.
    private fun ensureBoardLoop() {
        if (boardJob?.isActive == true) return
        boardJob = scope.launch {
            while (isActive) {
                val cycleMs = infoIntervalMs(LocalDateTime.now())
                // layout22: anniversaries first. The snapshot is
                // in-memory only, so after a process restart
                // (app update) the card stays hidden until this
                // fetch lands; running it after refreshBoard's
                // many weather fetches left the card missing for
                // minutes on the real device (layout21).
                try {
                    if (_state.value.boardEnabled && _state.value.callPhase == CallPhase.IDLE) {
                        refreshAnniversaries()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Anniversary refresh failed", e)
                }
                try {
                    if (_state.value.boardEnabled && _state.value.callPhase == CallPhase.IDLE) {
                        refreshBoard()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Board refresh failed", e)
                }
                try {
                    refreshCalendar()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Calendar refresh failed", e)
                }
                // layout22: while today's anniversaries are
                // still missing (fetch failed / not yet run),
                // retry soon instead of waiting out the whole
                // board cycle (hourly at night).
                val annivMissing = _state.value.boardEnabled &&
                    _state.value.anniversaries.let {
                        it.dateIso != LocalDate.now().toString() || it.items.isEmpty()
                    }
                delay(if (annivMissing) minOf(cycleMs, 60_000L) else cycleMs)
            }
        }
    }

    /**
     * "What day is today" (今日はなんの日): the anniversary /
     * annual-event lines of today's Japanese Wikipedia date
     * article. Fetched on the board loop's cadence, but only
     * when the stored snapshot is not already today's — so in
     * practice once a day, plus retries after failures. A failed
     * fetch keeps nothing: items from a previous day are dropped
     * as soon as the date no longer matches, never shown stale
     * (the UI also hides snapshots whose date is not today).
     */
    private fun refreshAnniversaries() {
        val today = LocalDate.now()
        val todayIso = today.toString()
        val current = _state.value.anniversaries
        if (current.dateIso == todayIso && current.items.isNotEmpty()) return
        val lang = _state.value.uiLang
        val body = boardHttpGet(AnniversaryUrls.apiUrl(today, lang), 15_000, BoardUrls.BOARD_UA)
        val items = if (body != null) {
            try {
                parseAnniversaryApiBody(body, lang)
            } catch (e: Exception) {
                Log.w(TAG, "Anniversary parse failed", e)
                null
            }
        } else {
            null
        }
        if (items != null) {
            _state.update { it.copy(anniversaries = AnniversarySnapshot(items, todayIso)) }
            // layout22: persist for restart survival (see
            // loadPersistedPrefs).
            try {
                prefs()?.edit()
                    ?.putString(KEY_ANNIVERSARY_DATE, todayIso)
                    ?.putString(KEY_ANNIVERSARY_LANG, L10n.code(lang))
                    ?.putString(KEY_ANNIVERSARY_ITEMS, JSONArray(items).toString())
                    ?.apply()
            } catch (_: Exception) {
            }
            diagLog("Diag: Anniversaries updated date=$todayIso count=${items.size}")
        } else if (current.dateIso != todayIso && current.items.isNotEmpty()) {
            _state.update { it.copy(anniversaries = AnniversarySnapshot()) }
            diagLog("Diag: Anniversaries cleared (fetch failed on a new day)")
        }
    }

    /** JMA area master: memory -> disk cache -> network (and re-cache). */
    private fun loadAreaMaster(): AreaMaster? {
        areaMasterCache?.let { return it }
        val ctx = appContext ?: return null
        val file = File(ctx.filesDir, AREA_MASTER_FILE)
        if (file.isFile) {
            try {
                val parsed = parseAreaMaster(file.readText(Charsets.UTF_8))
                areaMasterCache = parsed
                return parsed
            } catch (e: Exception) {
                Log.w(TAG, "Board area master cache parse failed", e)
            }
        }
        val body = boardHttpGet(BoardUrls.JMA_AREA_MASTER, 20_000, BoardUrls.BOARD_UA)
            ?: return null
        return try {
            val parsed = parseAreaMaster(body)
            areaMasterCache = parsed
            try {
                file.writeText(body, Charsets.UTF_8)
            } catch (_: Exception) {
            }
            diagLog("Diag: Board area master loaded offices=" + parsed.offices.size)
            parsed
        } catch (e: Exception) {
            Log.w(TAG, "Board area master parse failed", e)
            null
        }
    }

    /** True while [region] is still the selected one (same pref/area/city). */
    private fun regionStillCurrent(region: BoardRegion): Boolean {
        val cur = _state.value.boardRegion ?: return false
        return cur.prefCode == region.prefCode &&
            cur.areaCode == region.areaCode &&
            cur.cityCode == region.cityCode
    }

    private fun updateRegionOptions(
        prefOptions: List<RegionOption>,
        areaOptions: List<RegionOption>,
        cityOptions: List<RegionOption>,
    ) {
        val st = _state.value
        if (st.boardPrefOptions == prefOptions &&
            st.boardAreaOptions == areaOptions &&
            st.boardCityOptions == cityOptions
        ) {
            return
        }
        _state.update {
            it.copy(
                boardPrefOptions = prefOptions,
                boardAreaOptions = areaOptions,
                boardCityOptions = cityOptions,
            )
        }
        val sig = "prefs=${prefOptions.size} areas=${areaOptions.size} cities=${cityOptions.size}"
        if (sig != lastRegionOptionsLog) {
            lastRegionOptionsLog = sig
            diagLog("Diag: Board region options $sig")
        }
    }

    /** Identity of a warning result for the publish hysteresis. */
    private fun warningSignature(w: ActiveWarnings): String =
        w.codes.joinToString(",") + "|" + w.level + "|" + w.special + "|" + (w.text ?: "")

    private fun refreshBoard() {
        val master = loadAreaMaster()
        // layout36: overseas cities follow the prefectures.
        val prefOptions = (master?.offices ?: _state.value.boardPrefOptions
            .filter { !it.code.startsWith(BoardRegion.INTL_PREFIX) }) + intlCityOptions()
        val region = _state.value.boardRegion
        if (region != null && region.isInternational) {
            refreshBoardIntl(region, prefOptions)
            return
        }
        if (region == null) {
            updateRegionOptions(prefOptions, emptyList(), emptyList())
            if (_state.value.board != BoardSnapshot()) {
                _state.update { it.copy(board = BoardSnapshot()) }
            }
            return
        }
        var areaOptions = _state.value.boardAreaOptions
        var cityOptions = _state.value.boardCityOptions

        // Freshness: hide elements whose source has not been refreshed
        // successfully for over BOARD_STALE_MS instead of showing stale
        // data (e.g. during a JMA outage or after a feed format
        // change). A success later in this same pass brings them back.
        val stale = applyBoardStaleness(_state.value.board, System.currentTimeMillis())
        if (stale.hidWeekly || stale.hidPrecip || stale.hidWarnings) {
            _state.update { it.copy(board = stale.board) }
            if (stale.hidWarnings) {
                publishedWarnings = ActiveWarnings()
                pendingWarningSig = null
            }
            if (stale.hidWeekly) diagLog("Diag: Board stale: weekly forecast hidden")
            if (stale.hidPrecip) diagLog("Diag: Board stale: precip hidden")
            if (stale.hidWarnings) diagLog("Diag: Board stale: warnings hidden")
        }

        val nowMs = System.currentTimeMillis()
        if (nowMs - _state.value.board.forecastFetchedAtMs >= 55 * 60_000L) {
            val body = boardHttpGet(region.forecastUrl, 15_000, BoardUrls.BOARD_UA)
            if (body != null && regionStillCurrent(region)) {
                try {
                    // The feed's temperature point drives the heading;
                    // adopt it before parsing so temps resolve at once.
                    var effective = region
                    val point = parseTempPoint(body)
                    if (point != null &&
                        (point.code != region.tempPointCode || point.name != region.tempPointName)
                    ) {
                        effective = region.copy(
                            tempPointCode = point.code,
                            tempPointName = point.name,
                        )
                        _state.update { it.copy(boardRegion = effective) }
                        persistBoardRegion(effective)
                        diagLog("Diag: Board temp point -> " + point.code + "(" + point.name + ")")
                    }
                    val days = parseWeeklyForecast(body, LocalDate.now(), effective)
                    if (days.isNotEmpty() && regionStillCurrent(effective)) {
                        _state.update {
                            it.copy(
                                board = it.board.copy(
                                    weekly = days,
                                    forecastFetchedAtMs = System.currentTimeMillis(),
                                )
                            )
                        }
                        diagLog("Diag: Board forecast updated days=" + days.size)
                    }
                    if (master != null) {
                        val valid = master.officeAreas[region.prefCode]
                            .orEmpty().map { it.code }.toSet() + region.prefCode
                        val feedAreas = parseForecastAreas(body, region.prefCode, valid)
                        if (feedAreas.isNotEmpty()) areaOptions = feedAreas
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Board forecast parse failed", e)
                }
            }
        }
        // AMeDAS actuals for today's column: from 17:00 the
        // short-term forecast no longer carries today's
        // temperatures, so the day's observed extremes at the
        // region's temperature point take their place (rendered
        // in light orange via BoardDay.tempsActual). Any failure
        // leaves the forecast-parsed values untouched — after
        // 17:00 those are null, so the column shows "—" rather
        // than anything stale, per the board's fail-safe rule.
        if (useAmedasActuals(LocalDateTime.now()) && region.tempPointName.isNotEmpty()) {
            val weeklyNow = _state.value.board.weekly
            if (weeklyNow.isNotEmpty() && nowMs - amedasLastTryMs >= 10 * 60_000L) {
                amedasLastTryMs = nowMs
                val extremes = fetchAmedasTodayExtremes(region.tempPointName)
                if (extremes != null && regionStillCurrent(region)) {
                    _state.update { s ->
                        val days = s.board.weekly
                        if (days.isEmpty()) {
                            s
                        } else {
                            val first = days[0].copy(
                                tempMax = extremes.first,
                                tempMin = extremes.second,
                                tempsActual = true,
                            )
                            s.copy(board = s.board.copy(weekly = listOf(first) + days.drop(1)))
                        }
                    }
                    diagLog("Diag: Board AMeDAS actuals applied to today's column")
                }
            }
        }
        val warnBody = boardHttpGet(region.warningUrl, 15_000, BoardUrls.BOARD_UA)
        if (warnBody != null && regionStillCurrent(region)) {
            try {
                val w = parseActiveWarnings(
                    warnBody, region.cityCode, region.areaCode, region.cityName,
                )
                // Hysteresis: a raw result that differs from the
                // published one is published only after the same raw
                // result is seen twice in a row, so a transient feed
                // reordering cannot flap the band. The fetch itself
                // succeeded either way, so the info timestamp (the
                // freshness clock for the band) always advances.
                val rawSig = warningSignature(w)
                val publish = when {
                    rawSig == warningSignature(publishedWarnings) -> {
                        pendingWarningSig = null
                        false
                    }
                    rawSig == pendingWarningSig -> {
                        publishedWarnings = w
                        pendingWarningSig = null
                        true
                    }
                    else -> {
                        pendingWarningSig = rawSig
                        false
                    }
                }
                _state.update {
                    var b = it.board.copy(
                        infoFetchedAtMs = System.currentTimeMillis(),
                    )
                    if (publish) {
                        b = b.copy(
                            warningText = w.text,
                            warningLevel = w.level,
                            specialWarning = w.special,
                        )
                    }
                    it.copy(board = b)
                }
                diagLog(
                    "Diag: Board warnings raw level=" + w.level + " codes=" + w.codes +
                        " published level=" + publishedWarnings.level +
                        " codes=" + publishedWarnings.codes +
                        when {
                            publish -> " (published)"
                            pendingWarningSig != null -> " (change pending)"
                            else -> ""
                        }
                )
            } catch (e: Exception) {
                Log.w(TAG, "Board warning parse failed", e)
            }
            if (master != null) {
                val feedCodes = parseWarningCityCodes(warnBody).toSet()
                val masterCities = master.areaCities[region.areaCode].orEmpty()
                val filtered = masterCities.filter { it.code in feedCodes }
                cityOptions = filtered.ifEmpty { masterCities }
            }
        }
        // Resolve the municipality coordinates (for the precipitation
        // sentence) whenever they are missing or belong to another city.
        var effectiveRegion = _state.value.boardRegion
        if (effectiveRegion != null && regionStillCurrent(region) &&
            (effectiveRegion.lat == 0.0 && effectiveRegion.lon == 0.0 ||
                prefs()?.getString(KEY_BOARD_GEO_CITY, null) != effectiveRegion.cityCode) &&
            effectiveRegion.cityName.isNotEmpty()
        ) {
            val geoBody = boardHttpGet(
                BoardUrls.geocodeUrl(effectiveRegion.cityName), 15_000, BoardUrls.BOARD_UA,
            )
            val coords = geoBody?.let {
                try {
                    parseGeocode(it, effectiveRegion.prefName)
                } catch (e: Exception) {
                    Log.w(TAG, "Board geocode parse failed", e)
                    null
                }
            }
            if (coords != null && regionStillCurrent(region)) {
                val updated = effectiveRegion.copy(lat = coords.first, lon = coords.second)
                _state.update { it.copy(boardRegion = updated) }
                persistBoardRegion(updated)
                prefs()?.edit()?.putString(KEY_BOARD_GEO_CITY, updated.cityCode)?.apply()
                diagLog(
                    "Diag: Board geocode " + updated.cityName +
                        " -> " + coords.first + "," + coords.second
                )
                effectiveRegion = updated
            }
        }
        val meteoRegion = effectiveRegion
        if (meteoRegion != null && regionStillCurrent(region) &&
            !(meteoRegion.lat == 0.0 && meteoRegion.lon == 0.0)
        ) {
            val meteoBody = boardHttpGet(
                BoardUrls.openMeteoUrl(meteoRegion.lat, meteoRegion.lon),
                15_000, BoardUrls.BOARD_UA,
            )
            if (meteoBody != null && regionStillCurrent(region)) {
                try {
                    val tempC = try {
                        parseCurrentTemp(meteoBody)
                    } catch (_: Exception) {
                        null
                    }
                    if (tempC != null && tempC != _state.value.board.currentTempC) {
                        _state.update {
                            it.copy(board = it.board.copy(currentTempC = tempC))
                        }
                    }
                    val text = buildPrecipText(meteoBody, LocalDateTime.now())
                    if (text != null) {
                        // The fetch succeeded: advance the freshness
                        // clock even when the sentence is unchanged.
                        val changed = text != _state.value.board.precipText
                        _state.update {
                            it.copy(
                                board = it.board.copy(
                                    precipText = text,
                                    precipFetchedAtMs = System.currentTimeMillis(),
                                )
                            )
                        }
                        if (changed) diagLog("Diag: Board precip: " + text)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Board precip parse failed", e)
                }
            }
        }
        updateRegionOptions(prefOptions, areaOptions, cityOptions)
    }

    /** layout36: overseas-city board refresh. Daily forecast,
     *  current temperature and the precipitation sentence all
     *  come from Open-Meteo at the city's preset coordinates;
     *  there are no JMA warnings. The precip sentence is built
     *  against the city's own clock (utc_offset_seconds). */
    private fun refreshBoardIntl(region: BoardRegion, prefOptions: List<RegionOption>) {
        val stale = applyBoardStaleness(_state.value.board, System.currentTimeMillis())
        if (stale.hidWeekly || stale.hidPrecip || stale.hidWarnings) {
            _state.update { it.copy(board = stale.board) }
        }
        val nowMs = System.currentTimeMillis()
        if (_state.value.board.weekly.isEmpty() ||
            nowMs - _state.value.board.forecastFetchedAtMs >= 55 * 60_000L
        ) {
            val body = boardHttpGet(
                BoardUrls.openMeteoDailyUrl(region.lat, region.lon),
                15_000, BoardUrls.BOARD_UA,
            )
            if (body != null && regionStillCurrent(region)) {
                try {
                    val days = parseOpenMeteoDaily(body)
                    if (days.isNotEmpty()) {
                        _state.update {
                            it.copy(
                                board = it.board.copy(
                                    weekly = days,
                                    forecastFetchedAtMs = System.currentTimeMillis(),
                                )
                            )
                        }
                        diagLog("Diag: Board intl forecast updated days=" + days.size)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Board intl forecast parse failed", e)
                }
            }
        }
        val meteoBody = boardHttpGet(
            BoardUrls.openMeteoUrl(region.lat, region.lon, timezone = "auto"),
            15_000, BoardUrls.BOARD_UA,
        )
        if (meteoBody != null && regionStillCurrent(region)) {
            try {
                val tempC = try {
                    parseCurrentTemp(meteoBody)
                } catch (_: Exception) {
                    null
                }
                if (tempC != null && tempC != _state.value.board.currentTempC) {
                    _state.update {
                        it.copy(board = it.board.copy(currentTempC = tempC))
                    }
                }
                val offsetSec = try {
                    org.json.JSONObject(meteoBody).optLong("utc_offset_seconds", 0L)
                } catch (_: Exception) {
                    0L
                }
                val cityNow = java.time.LocalDateTime.ofEpochSecond(
                    System.currentTimeMillis() / 1000 + offsetSec, 0, java.time.ZoneOffset.UTC,
                )
                val text = buildPrecipText(meteoBody, cityNow)
                if (text != null) {
                    _state.update {
                        it.copy(
                            board = it.board.copy(
                                precipText = text,
                                precipFetchedAtMs = System.currentTimeMillis(),
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Board intl precip parse failed", e)
            }
        }
        updateRegionOptions(
            prefOptions,
            listOf(RegionOption(region.areaCode, region.prefName)),
            listOf(RegionOption(region.cityCode, region.cityName)),
        )
    }

    /** Resolves (and caches) the AMeDAS station code for a
     *  temperature point name. The station table is cached on
     *  disk like the area master and only fetched when the point
     *  is unknown; a name with no temperature-observing station
     *  resolves to null and is retried on the next board pass. */
    private fun resolveAmedasStationCode(pointName: String): String? {
        if (amedasStationCode != null && amedasStationPointName == pointName) {
            return amedasStationCode
        }
        val ctx = appContext ?: return null
        val file = File(ctx.filesDir, AMEDAS_TABLE_FILE)
        if (file.isFile) {
            try {
                val code = parseAmedasStationCode(file.readText(Charsets.UTF_8), pointName)
                if (code != null) {
                    amedasStationCode = code
                    amedasStationPointName = pointName
                    return code
                }
            } catch (e: Exception) {
                Log.w(TAG, "AMeDAS table cache parse failed", e)
            }
        }
        val body = boardHttpGet(BoardUrls.JMA_AMEDAS_TABLE, 20_000, BoardUrls.BOARD_UA)
            ?: return null
        val code = try {
            parseAmedasStationCode(body, pointName)
        } catch (e: Exception) {
            Log.w(TAG, "AMeDAS table parse failed", e)
            null
        } ?: return null
        try {
            file.writeText(body, Charsets.UTF_8)
        } catch (_: Exception) {
        }
        amedasStationCode = code
        amedasStationPointName = pointName
        diagLog("Diag: Board AMeDAS station resolved for the temperature point")
        return code
    }

    /**
     * Today's AMeDAS temperature extremes at the region's
     * temperature point, or null on any failure (unknown point,
     * fetch failure, no usable records). Finished 3-hour blocks
     * are cached in memory for the day; the block still in
     * progress is always refetched so the extremes stay current.
     */
    private fun fetchAmedasTodayExtremes(pointName: String): Pair<Int, Int>? {
        val code = resolveAmedasStationCode(pointName) ?: return null
        val now = LocalDateTime.now()
        val today = now.toLocalDate()
        if (amedasBlockCacheDate != today) {
            amedasBlockCache.clear()
            amedasBlockCacheDate = today
        }
        val bodies = ArrayList<String>()
        for (blockHour in listOf(0, 3, 6, 9, 12, 15, 18, 21)) {
            if (blockHour > now.hour) break
            val key = "$today/$blockHour"
            // The block covering [blockHour, blockHour+3) is
            // complete once the clock passes its end.
            val complete = now.hour >= blockHour + 3
            val cached = if (complete) amedasBlockCache[key] else null
            if (cached != null) {
                bodies += cached
                continue
            }
            val body = boardHttpGet(
                BoardUrls.amedasPointUrl(code, today, blockHour), 15_000, BoardUrls.BOARD_UA,
            ) ?: continue
            if (complete) amedasBlockCache[key] = body
            bodies += body
        }
        if (bodies.isEmpty()) return null
        return try {
            parseAmedasDayExtremes(bodies)
        } catch (e: Exception) {
            Log.w(TAG, "AMeDAS extremes parse failed", e)
            null
        }
    }

    private fun ensureAvatarSyncLoop() {
        if (avatarSyncLoopJob?.isActive == true) return
        avatarSyncLoopJob = scope.launch {
            // Interrupt the standby delay on call entry, not on every mic level or phase change.
            state.map { it.callPhase != CallPhase.IDLE }.distinctUntilChanged().collectLatest { inCall ->
                val interval = if (inCall) CALL_AVATAR_SYNC_INTERVAL_MS else AVATAR_SYNC_INTERVAL_MS
                while (isActive) {
                    delay(interval)
                    val current = state.value
                    if (current.isPaired && current.linkConnected) triggerAvatarSync()
                }
            }
        }
    }

    @Synchronized
    private fun triggerAvatarSync(delayMs: Long = 0L) {
        val st = store ?: return
        val baseDir = storeDir ?: return
        if (appContext == null) return
        if (avatarSyncJob?.isActive == true) return
        avatarSyncJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            val pairing = st.loadPairing() ?: return@launch
            val link = activeControlLink.get() ?: return@launch
            val ownerKey = pairing.pairingId
            val session = link.session
            if (link.ownerKey != ownerKey || !session.isReadyAndOpen) return@launch
            avatarSyncOwnerKey = ownerKey
            val synced = AvatarSync.sync(session, baseDir, ownerKey) { updated ->
                if (st.matchesPairing(ownerKey)) {
                    _state.update { s ->
                        if (s.pairedOwnerKey == ownerKey || s.pairedOwnerKey.isEmpty()) s.copy(avatarAssets = updated) else s
                    }
                }
            }
            if (st.matchesPairing(ownerKey) && _state.value.avatarAssets != synced) {
                _state.update { s ->
                    if (s.pairedOwnerKey == ownerKey || s.pairedOwnerKey.isEmpty()) s.copy(avatarAssets = synced) else s
                }
            }
        }
    }

    private fun restartLinkLoop(forOwnerKey: String = store?.loadPairing()?.pairingId ?: "", clearVmCache: Boolean = false) {
        clearPrewarmedVoiceLink(clearVmCache = clearVmCache)
        val oldStop = linkStopDeferred
        linkStopDeferred = null
        oldStop?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        activeControlLink.set(null)
        _state.update { s ->
            if (s.isPaired && s.linkConnected) {
                s.copy(
                    linkConnected = false,
                    linkStatusText = L10n.t("${s.museName} 重新連線中...", "${s.museName} 再接続中...", "Reconnecting to ${s.museName}..."),
                )
            } else {
                s
            }
        }
        activeLinkOwnerKey = forOwnerKey
        ensureLinkLoop()
    }

    private fun cacheVmTarget(
        ownerKey: String,
        vmId: String,
        vmAuthToken: String,
        noiseHost: String,
        apiRoot: String,
    ) {
        cachedVmTarget = CachedVmTarget(
            ownerKey = ownerKey,
            vmId = vmId,
            vmAuthToken = vmAuthToken,
            noiseHost = noiseHost,
            apiRoot = apiRoot,
            cachedAtElapsedMs = SystemClock.elapsedRealtime(),
        )
    }

    private fun clearPrewarmedVoiceLink(clearVmCache: Boolean) {
        synchronized(prewarmLock) {
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = null
            prewarmedVoiceLink?.let { link ->
                link.stopSignal.complete(Unit)
                link.job.cancel()
            }
            prewarmedVoiceLink = null
            if (clearVmCache) {
                cachedVmTarget = null
            }
        }
    }

    private fun takePrewarmedVoiceLink(ownerKey: String): PrewarmedVoiceLink? {
        synchronized(prewarmLock) {
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = null
            val existing = prewarmedVoiceLink ?: return null
            prewarmedVoiceLink = null
            val ageMs = SystemClock.elapsedRealtime() - existing.createdAtElapsedMs
            if (existing.target.ownerKey == ownerKey &&
                ageMs < PREWARM_MAX_AGE_MS &&
                existing.session.isReadyAndOpen
            ) {
                return existing
            }
            existing.stopSignal.complete(Unit)
            existing.job.cancel()
            return null
        }
    }

    private fun ensurePrewarmedVoiceLink(delayMs: Long = 0L) {
        val st = store ?: return
        val pairing = st.loadPairing() ?: return
        val target = cachedVmTarget ?: return
        if (isCallActive || !isNetworkOnline()) return
        if (target.ownerKey != pairing.pairingId) return

        synchronized(prewarmLock) {
            val existing = prewarmedVoiceLink
            if (existing != null &&
                existing.target.ownerKey == target.ownerKey &&
                existing.target.vmId == target.vmId &&
                existing.job.isActive &&
                (SystemClock.elapsedRealtime() - existing.createdAtElapsedMs) < PREWARM_MAX_AGE_MS
            ) {
                return
            }
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = scope.launch {
                if (delayMs > 0L) delay(delayMs)
                if (isCallActive || !isNetworkOnline()) return@launch
                val curTarget = cachedVmTarget ?: return@launch
                val curPairing = st.loadPairing() ?: return@launch
                val ownerKey = curPairing.pairingId
                if (curTarget.ownerKey != ownerKey) return@launch

                val stopDef = CompletableDeferred<Unit>()
                val candidate = LinkSession(
                    noiseHost = curTarget.noiseHost,
                    vmId = curTarget.vmId,
                    vmAuthToken = curTarget.vmAuthToken,
                    device = buildDeviceDescription(curPairing.nodeId),
                    registerDevice = false,
                    appId = "hatch-web",
                    ownerGuard = { st.matchesPairing(ownerKey) },
                )
                val startedAt = SystemClock.elapsedRealtime()
                lateinit var holder: PrewarmedVoiceLink
                val runJob = scope.launch(start = CoroutineStart.LAZY) {
                    val outcome = candidate.run(stopDef)
                    var shouldRewarm = false
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                            shouldRewarm = outcome == LinkOutcome.CLOSED &&
                                _state.value.linkConnected &&
                                !isCallActive &&
                                (SystemClock.elapsedRealtime() - startedAt) >= 15_000L
                        }
                    }
                    if (shouldRewarm) {
                        ensurePrewarmedVoiceLink(delayMs = 5_000L)
                    }
                }
                holder = PrewarmedVoiceLink(
                    target = curTarget,
                    session = candidate,
                    stopSignal = stopDef,
                    job = runJob,
                    createdAtElapsedMs = startedAt,
                )
                synchronized(prewarmLock) {
                    prewarmedVoiceLink?.let { prev ->
                        prev.stopSignal.complete(Unit)
                        prev.job.cancel()
                    }
                    prewarmedVoiceLink = holder
                }
                runJob.start()
                try {
                    candidate.waitTransportReady(20_000L)
                    Log.i(TAG, "Voice Noise session prewarmed in ${SystemClock.elapsedRealtime() - startedAt}ms (vm=${curTarget.vmId})")
                } catch (e: CancellationException) {
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                        }
                    }
                    stopDef.complete(Unit)
                    runJob.cancel()
                    throw e
                } catch (_: Exception) {
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                        }
                    }
                    stopDef.complete(Unit)
                    runJob.cancel()
                }
            }
        }
    }

    internal fun handleControlRegistered(
        ownerKey: String,
        pairingUsername: String,
        vmId: String,
        vmAuthToken: String,
        noiseHost: String,
        apiRoot: String,
        session: LinkSession,
        resolvedMuseName: String?,
        sessionSeq: Long = nextControlSessionSeq.incrementAndGet(),
    ) {
        val st = store
        if (ownerKey.isEmpty() || !session.isReadyAndOpen) return
        if (st != null && !st.matchesPairing(ownerKey)) return
        val link = activeControlLink.updateAndGet { cur ->
            when {
                cur == null -> OwnedControlSession(ownerKey, session, sessionSeq)
                cur.ownerKey == ownerKey && cur.session === session -> cur
                cur.ownerKey == ownerKey && cur.session.isReadyAndOpen && cur.seq > sessionSeq -> cur
                else -> OwnedControlSession(ownerKey, session, sessionSeq)
            }
        }
        if (link == null || link.session !== session || !session.isReadyAndOpen) {
            if (link?.session === session && !session.isReadyAndOpen) {
                activeControlLink.compareAndSet(link, null)
            }
            return
        }
        if (st != null && !st.matchesPairing(ownerKey)) {
            activeControlLink.compareAndSet(link, null)
            return
        }
        cacheVmTarget(ownerKey, vmId, vmAuthToken, noiseHost, apiRoot)
        val baseDir = storeDir
        val diskAvatar = if (st != null && baseDir != null) {
            val (liveOwner, loaded) = AvatarSync.reconcileAndLoadCache(baseDir) {
                st.loadPairing()?.pairingId ?: ""
            }
            if (liveOwner == ownerKey) loaded else return
        } else {
            AvatarAssets()
        }
        val name = resolvedMuseName?.takeIf { it.isNotBlank() } ?: "Muse"
        _state.update { prev ->
            if (activeControlLink.get() !== link || !session.isReadyAndOpen || (st != null && !st.matchesPairing(ownerKey))) {
                prev
            } else {
                val sameOwner = prev.pairedOwnerKey == ownerKey
                prev.copy(
                    isPaired = true,
                    pairedOwnerKey = ownerKey,
                    pairedUsername = pairingUsername,
                    museName = name,
                    linkConnected = true,
                    linkStatusText = L10n.t("已連線到 $name", "$name 接続済み", "Connected to $name"),
                    avatarAssets = if (!sameOwner) {
                        diskAvatar
                    } else if (prev.avatarAssets.ownerKey == ownerKey && prev.avatarAssets.hasAnyMedia) {
                        prev.avatarAssets
                    } else {
                        diskAvatar
                    },
                    pinnedNotice = if (sameOwner) prev.pinnedNotice else "",
                    transcriptText = if (sameOwner) prev.transcriptText else "",
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
        }
        val hasPendingEndCalls = synchronized(pendingEndCallsLock) {
            pendingEndCalls.any { it.ownerKey == ownerKey }
        }
        if (hasPendingEndCalls) {
            scope.launch {
                flushPendingEndCalls(ownerKey)
            }
        }
        if (!isCallActive) ensurePrewarmedVoiceLink()
        triggerAvatarSync()
    }

    private fun ensureLinkLoop() {
        if (appContext == null) return
        if (linkLoopJob?.isActive == true) return
        linkLoopJob = scope.launch {
            var backoffMs = 2000L
            val authGate = AuthRejectionGate()
            while (isActive) {
                val st = store
                val pairing = st?.loadPairing()
                if (st == null || pairing == null) {
                    activeLinkOwnerKey = ""
                    _state.update { it.copy(linkConnected = false, linkStatusText = L10n.t("尚未配對", "未ペアリング", "Not paired")) }
                    delay(3000L)
                    continue
                }
                val ownerKey = pairing.pairingId
                activeLinkOwnerKey = ownerKey
                if (!isNetworkOnline()) {
                    if (st.matchesPairing(ownerKey)) {
                        _state.update {
                            it.copy(
                                linkConnected = false,
                                linkStatusText = L10n.t("Wi-Fi 未連線", "Wi-Fi未接続", "Wi-Fi not connected"),
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = L10n.t("Wi-Fi 已中斷", "Wi-Fiが切断されています", "Wi-Fi is disconnected"),
                            )
                        }
                    }
                    delay(4000L)
                    continue
                }

                val apiRoot = ServerHosts.apiRoot(pairing.apiUrlV2)
                val (vms, status) = MuseApi.fetchVmsWithStatus(pairing.accessToken, apiRoot)
                if (!isActive || !st.matchesPairing(ownerKey)) continue
                if (authGate.onFetchStatus(ownerKey, status)) {
                    val rotResult = rotateDeviceTokenWithStatus(pairing)
                    val waitMs = authGate.delayAfterRefreshMs(ownerKey, rotResult.first, rotResult.second)
                    if (isActive && waitMs > 0L && st.matchesPairing(ownerKey)) {
                        _state.update {
                            it.copy(
                                linkConnected = false,
                                linkStatusText = L10n.t("等待更新驗證", "認証更新待機中", "Waiting for auth refresh"),
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = if (rotResult.first) {
                                    "伺服器拒絕了 token。稍後會再試一次。"
                                } else {
                                    "token 更新暫時失敗。會再試一次。"
                                },
                            )
                        }
                        delay(waitMs)
                    }
                    continue
                }
                val chosen = MuseApi.selectVm(vms, pairing.preferredVmId)
                val vmId = chosen?.let { MuseApi.vmSessionId(it) } ?: ""
                if (chosen == null || vmId.isEmpty()) {
                    if (st.matchesPairing(ownerKey)) {
                        _state.update { it.copy(linkConnected = false, linkStatusText = L10n.t("等待取得 VM", "VM取得待機中", "Waiting for VM")) }
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
                    continue
                }

                val stopDef = CompletableDeferred<Unit>()
                linkStopDeferred = stopDef
                val noiseHost = ServerHosts.noiseHost(pairing.noiseHost)
                val sessionStartMs = SystemClock.elapsedRealtime()
                val sessionSeq = nextControlSessionSeq.incrementAndGet()
                lateinit var session: LinkSession
                session = LinkSession(
                    noiseHost = noiseHost,
                    vmId = vmId,
                    vmAuthToken = chosen.vmAuthToken,
                    device = buildDeviceDescription(pairing.nodeId),
                    registerDevice = true,
                    ownerGuard = { st.matchesPairing(ownerKey) },
                    onRegistered = { resolvedMuseName ->
                      try {
                        handleControlRegistered(
                            ownerKey = ownerKey,
                            pairingUsername = pairing.username,
                            vmId = vmId,
                            vmAuthToken = chosen.vmAuthToken,
                            noiseHost = noiseHost,
                            apiRoot = apiRoot,
                            session = session,
                            resolvedMuseName = resolvedMuseName,
                            sessionSeq = sessionSeq,
                        )
                      } catch (e: Exception) {
                        Log.e(TAG, "handleControlRegistered failed", e)
                        recordCrash("on-registered", e)
                      }
                    },
                    commands = { buildDeviceCommands(this, ownerKey, runtimeSoundPlayer) },
                    crashReports = st.crashReports,
                )

                // layout33: a session-construction / run failure
                // (e.g. the layout29 guide-length throw) must not
                // kill the link loop job; record it and fall
                // through to the normal backoff/reconnect path.
                val outcome = try {
                    runControlSession(ownerKey, session, stopDef)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "control session failed", e)
                    recordCrash("link-session", e)
                    LinkOutcome.CLOSED
                }
                if (!isActive) break
                if (!st.matchesPairing(ownerKey)) continue

                when (outcome) {
                    LinkOutcome.UNPAIRED -> {
                        if (st.unpairIfOwner(ownerKey)) {
                            handleAuthUnpaired("remote_unpair", "Muse 那邊已解除配對")
                        }
                    }
                    LinkOutcome.UNREACHABLE -> {
                        st.wake(pairing, vmId)
                        delay(5000L)
                    }
                    LinkOutcome.STOPPED -> delay(500L)
                    else -> {
                        val livedMs = SystemClock.elapsedRealtime() - sessionStartMs
                        backoffMs = if (livedMs >= 30_000L) 1500L else (backoffMs * 2).coerceAtMost(60_000L)
                        delay(backoffMs)
                    }
                }
            }
        }
    }

    private fun ensureTokenRotationLoop() {
        if (tokenRotateJob?.isActive == true) return
        tokenRotateJob = scope.launch {
            while (isActive) {
                delay(60_000L)
                val pairing = store?.loadPairing() ?: continue
                val ageSec = (System.currentTimeMillis() / 1000L) - pairing.accessTokenSavedAt
                if (ageSec >= 3 * 3600L && isNetworkOnline()) {
                    rotateDeviceTokenWithStatus(pairing)
                }
            }
        }
    }

    internal suspend fun runControlSession(
        ownerKey: String,
        session: LinkSession,
        stopDef: CompletableDeferred<Unit>,
    ): LinkOutcome {
        val st = store
        val outcome = try {
            session.run(stopDef)
        } finally {
            closeSoundPlayer()
            activeControlLink.updateAndGet { cur ->
                if (cur != null && (cur.session === session || !cur.session.isReadyAndOpen)) null else cur
            }
        }
        if (!currentCoroutineContext().isActive) return outcome
        if (st != null && !st.matchesPairing(ownerKey)) return outcome
        _state.update { s ->
            if (hasLiveControlSession(ownerKey)) s
            else s.copy(
                linkConnected = false,
                linkStatusText = if (s.isPaired) "${s.museName} 重新連線中..." else L10n.t("尚未配對", "未ペアリング", "Not paired"),
            )
        }
        return outcome
    }

    internal fun handleAuthUnpaired(hangupReason: String, message: String) {
        val st = store
        val stillPaired = st?.loadPairing() != null
        if (!stillPaired) {
            stopBlePairing()
            closeSoundPlayer()
            linkStopDeferred?.complete(Unit)
            activeControlLink.set(null)
            val baseDir = storeDir ?: appContext?.let { File(it.filesDir, "musegadget") }
            if (st != null) {
                synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
                if (baseDir != null) {
                    AvatarSync.reconcileAndLoadCache(baseDir) { st.loadPairing()?.pairingId ?: "" }
                }
            } else {
                clearPendingEndCalls()
                if (baseDir != null) AvatarSync.clearCache(baseDir)
            }
            clearPrewarmedVoiceLink(clearVmCache = true)
            avatarSyncJob?.cancel()
            avatarSyncJob = null
            avatarSyncOwnerKey = ""
            hangupCall(hangupReason)
        }
        refreshStateFromDisk()
        _state.update { s ->
            if (s.isPaired || st?.loadPairing() != null) s else s.copy(
                pairedOwnerKey = "",
                pairedUsername = "",
                linkConnected = false,
                linkStatusText = L10n.t("尚未配對", "未ペアリング", "Not paired"),
                avatarAssets = AvatarAssets(),
                museName = "Muse",
                pinnedNotice = "",
                transcriptText = "",
                setupOverrideStep = if (s.hasSdkToken) 2 else 1,
                errorSeverity = ErrorSeverity.AUTH_REQUIRED,
                pairingStatusText = message,
                errorMessage = message,
            )
        }
    }

    private suspend fun rotateDeviceTokenWithStatus(pairing: SavedPairing): Pair<Boolean, Int?> {
        val st = store ?: return false to null
        val result = st.refresh(pairing)
        if (result.first || result.second == 401) clearPrewarmedVoiceLink(clearVmCache = true)
        if (result.second == 401 && st.loadPairing() == null) {
            handleAuthUnpaired("refresh_rejected", "裝置 token 被拒絕。請重新配對。")
        }
        return result
    }

    /** Identity presented to Muse when this device registers. */
    internal data class DeviceIdentity(
        val displayName: String,
        val modelId: String,
        val modelName: String,
    )

    /**
     * Resolve the registration identity from the device's Build values.
     * Echo Show 5 hardware (checkers / cronos) keeps the long-standing
     * Echo identity; anything else (smartphones) presents itself with its
     * own manufacturer + model so paired devices stay distinguishable in
     * the Muse app's device list.
     */
    internal fun deviceIdentity(manufacturer: String?, model: String?, device: String?): DeviceIdentity {
        val maker = manufacturer?.trim().orEmpty()
        val modelTrim = model?.trim().orEmpty()
        val deviceTrim = device?.trim().orEmpty()
        if (deviceTrim == "checkers" || deviceTrim == "cronos" || modelTrim == "Echo Show 5") {
            return DeviceIdentity(
                displayName = "Echo Show 5",
                modelId = "echo-show-5-cronos",
                modelName = "Amazon Echo Show 5 2nd Gen",
            )
        }
        val name = when {
            modelTrim.isEmpty() -> maker
            maker.isEmpty() || modelTrim.startsWith(maker, ignoreCase = true) -> modelTrim
            else -> "$maker $modelTrim"
        }.ifEmpty { "Android Device" }
        val id = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            .ifEmpty { "android-device" }
        return DeviceIdentity(displayName = name, modelId = id, modelName = name)
    }

    internal fun deviceGuide(identity: DeviceIdentity): String =
        if (identity.modelId == "echo-show-5-cronos") {
            DEVICE_GUIDE_MD
        } else {
            """# ${identity.modelName}

Android smartphone running Kiosk Muse as a standby voice terminal.

- Voice: hands-free realtime conversation, live captions, Hey Muse wake word.
- `echomuse.health`: sdk_version, uptime, memory, wake-word status. `display.card`: pin/clear a short note on the standby screen. `sound.play`: play an MP3 from this VM (max 512 KiB, 30s).
- Camera "look at this" (only when user wants to show something: 「見て」「これ見て」「撮って」「これ何？」/「看一下」「拍一下」「這是什麼？」): `camera.preview` to frame it, then on 「撮って」/「拍一下」 again `camera.snapshot` (pass question as `message`); photo posts to destination chat. 「やめて」/「取消」=`camera.cancel`. Never open camera uninvited.
- Photo reply voice (照片回覆): reply to a `camera.snapshot` photo goes to destination chat, but this device's voice call cannot see it. So ALSO speak it on device in YOUR OWN Muse voice: check `camera.status` photo_reply_speech_enabled is ON (OFF = do not play), synthesize a Traditional Chinese (Taiwan) MP3 with your TTS at standard speed 100, in your own speaking voice (default; do NOT specify another voice such as Aria), play via `sound.play` (MP3, <=512KiB, <=30s; long reply = short spoken summary, details in chat). Only if synthesis/playback fails, fall back to `speech.say` (device TTS). Normal snapshots only: NEVER speak replies to security-burst (防犯連拍) or `camera.remote` (遠端拍攝) photos.
- Photo search (Google Lens 風): when asked 「調べて」/「查一下」about a snapshot, do not stop at describing it. If product name/model/text is identifiable, web-search or shopping-search it; put price/links/sources in chat with links, speak only a short result. If unidentifiable, say so.
- Security (防犯): 「防犯モードにして」「行ってきます」/「開啟防犯模式」「我出門了」=`security.start` (optional `wait_minutes`); motion sends burst photos to destination chat; watch continues after call ends. 「ただいま」「防犯切って」/「我回來了」=`security.stop`. Works remotely too.
- Remote capture (遠端拍攝): 「部屋の写真送って」/「傳房間照片」from main phone/away = `camera.remote` (silent burst, remote settings; optional `message`/`count`/`interval_seconds`), security on or off. Claim success only after photos arrive.
- Camera-off flow: if preview/snapshot/remote/security.start fails `camera_off`, do NOT silently give up or enable. Ask in Traditional Chinese 「鏡頭現在是關的，要幫你打開嗎？」, wait for OK, then `camera.enable` and retry. User may also press the top-right camera button. Order: confirm -> enable -> execute.
- `camera.enable` / `camera.set_enabled` flip toggle remotely (banner + red button on device). `camera_permission` failure = user must tap camera button on device once first. Never enable without user intent.
- Status: 「キオスクのカメラどうなってる？」/「鏡頭怎樣？」-> `camera.status` first, answer from real values, do not guess.
- Remote settings: `camera.settings.update` with only changed fields (normal/remote/security_quality=最高/高/中/低, remote/security burst_count & interval_seconds, security_start_delay_minutes, security_alarm_enabled, security_sensitivity, security_cooldown_seconds, security_daily_limit). Confirm from returned values.
- Night mode (夜間模式): 「夜間モードにして/切って」/「開/關夜間模式」=`night.set` (enabled); auto on/off schedule = `night.schedule.update` (enabled, start_time/end_time "HH:MM"); 「夜間モードどうなってる？」/「夜間模式怎樣？」=`night.status` first.
- Mic (麥克風): 「マイクオン/オフにして」/「開/關麥克風」=`mic.set` (enabled); 「マイクどうなってる？」/「麥克風怎樣？」=`mic.status` first. Hardware mute cannot be released remotely."""
        }

    internal fun truncateGuideUtf8(guide: String, maxBytes: Int): String {
        val bytes = guide.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return guide
        var end = maxBytes
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    internal fun buildDeviceDescription(nodeId: String): DeviceDescription =
        buildDeviceDescription(
            nodeId,
            deviceIdentity(Build.MANUFACTURER, Build.MODEL, Build.DEVICE),
        )

    internal fun buildDeviceDescription(nodeId: String, identity: DeviceIdentity): DeviceDescription =
        DeviceDescription(
            nodeId = nodeId,
            displayName = identity.displayName,
            version = MuseApi.APP_VERSION,
            modelId = identity.modelId,
            modelName = identity.modelName,
            // SDK DeviceDescription requires guide <= 4096 UTF-8
            // bytes (layout29 exceeded it and connection init threw
            // "Failed requirement"). Truncate defensively.
            guide = truncateGuideUtf8(deviceGuide(identity), 4000),
        )

    internal fun buildDeviceCommands(
        session: LinkSession,
        ownerKey: String,
        player: SoundPlayer,
    ): List<Command> {
        suspend fun invokeGuarded(cmdName: String, params: JSONObject): JSONObject {
            if (store?.matchesPairing(ownerKey) != true) {
                throw CommandFailure("unpaired", "unpaired")
            }
            return executeDeviceCommand(cmdName, params, ownerKey)
        }
        // layout33: every device-command handler runs through
        // here so an unexpected exception becomes a recorded
        // CommandFailure reply instead of propagating into
        // the SDK dispatcher / UI state path.
        suspend fun guarded(
            cmdName: String,
            block: suspend () -> JSONObject,
        ): JSONObject {
            if (store?.matchesPairing(ownerKey) != true) {
                throw CommandFailure("unpaired", "unpaired")
            }
            return try {
                block()
            } catch (e: CommandFailure) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "device command $cmdName failed", e)
                recordCrash("command:$cmdName", e)
                throw CommandFailure(
                    "internal_error",
                    cmdName + " 執行時發生錯誤: " + (e.message ?: e.javaClass.simpleName),
                )
            }
        }
        return listOf(
            session.soundPlayCommand(player),
            Command(
                name = "echomuse.health",
                description = "Report muse-gadget-android sdk_version, uptime, JVM memory usage, and Hey Muse wake-word status on Echo Show 5.",
            ) { params -> invokeGuarded("echomuse.health", params) },
            Command(
                name = "camera.preview",
                description = "Open the front-camera preview overlay (stage 1 of showing Muse something). Invoke when the user asks you to look at something (見て/これ見て/撮って/これ何; 看一下/拍一下/這是什麼). The user frames the shot, then a second 「撮って」/「拍一下」 means camera.snapshot and 「やめて」/「取消」 means camera.cancel. Fails with camera_off when the on-screen camera toggle is off.",
                timeoutMs = 30_000L,
            ) { _ -> guarded("camera.preview") { cameraPreviewCommand() } },
            Command(
                name = "camera.snapshot",
                description = "Take the front-camera photo at maximum quality and post it to the current destination chat as an image message (stage 2, after camera.preview, when the user says 「撮って」/「拍一下」 again; also works one-shot). Pass the user's question as message so it arrives with the photo. Fails with camera_off when the on-screen camera toggle is off.",
                optional = mapOf(
                    "message" to Parameter(JsonType.STRING, "Caption/question to send with the photo, e.g. the user's 「これ何？」/「這是什麼？」."),
                ),
                timeoutMs = 60_000L,
            ) { params -> guarded("camera.snapshot") { cameraSnapshotCommand(session, params) } },
            Command(
                name = "camera.cancel",
                description = "Close the front-camera preview without taking a photo (user said 「やめて」/「キャンセル」/「取消」/「不要了」).",
                timeoutMs = 15_000L,
            ) { _ -> guarded("camera.cancel") { cameraCancelCommand() } },
            Command(
                name = "camera.remote",
                description = "Remote burst capture (遠端拍攝): silently take burst photos with the front camera and post them to the current destination chat. Invoke when the user asks from the main phone, another chat, or while out (「部屋の写真送って」「今の部屋見せて」/「傳房間的照片給我」「讓我看現在的房間」). Uses the remote quality/count/interval settings unless overridden. Works whether security mode is on or off. Fails with camera_off when the camera toggle is off — then ask the user in Traditional Chinese 「鏡頭現在是關的，要幫你打開嗎？」, and only after their OK invoke camera.enable and retry. Never enable silently. Do not claim success until the photos arrive in the chat.",
                optional = mapOf(
                    "message" to Parameter(JsonType.STRING, "Request context to send with the first photo, e.g. the user's 「部屋の写真送って」/「傳房間的照片給我」."),
                    "count" to Parameter(JsonType.INTEGER, "Burst count override, 1-20. Default: remote burst count setting."),
                    "interval_seconds" to Parameter(JsonType.NUMBER, "Interval override in seconds, 0.5-10. Default: remote interval setting."),
                ),
                timeoutMs = 300_000L,
            ) { params -> guarded("camera.remote") { cameraRemoteCommand(session, params) } },
            Command(
                name = "camera.enable",
                description = "Turn the camera toggle ON remotely (遠端開啟鏡頭). The device screen shows a banner and the camera button turns red. Invoke when the user asks to turn the camera on from afar, or as step 1 before camera.remote / security.start after a camera_off failure. Fails with camera_permission when the CAMERA permission was never granted on the device (cannot be granted remotely; the user must tap the camera button on the device once). Never enable without the user's intent.",
                timeoutMs = 15_000L,
            ) { _ -> guarded("camera.enable") { cameraSetEnabledCommand(true) } },
            Command(
                name = "camera.set_enabled",
                description = "Set the camera toggle remotely (enabled true = on, false = off; off also stops security mode and any remote burst). The device screen shows a banner. Same permission rule as camera.enable. Never enable without the user's intent.",
                required = mapOf(
                    "enabled" to Parameter(JsonType.BOOLEAN, "true to turn the camera toggle on, false to turn it off."),
                ),
                timeoutMs = 15_000L,
            ) { params -> guarded("camera.set_enabled") { cameraSetEnabledCommand(params.optBoolean("enabled", false)) } },
            Command(
                name = "camera.status",
                description = "Report the real camera / remote-capture / security-mode settings and state (toggle, permission, security state and wait remainder, alarm, qualities, burst counts/intervals, sensitivity, cooldown, daily limit and sent-today, preview/remote activity, destination). Invoke first when asked how the kiosk camera or settings are (「キオスクのカメラどうなってる？」/「Kiosk 的鏡頭現在怎樣？」) and answer from these values; do not guess.",
                timeoutMs = 15_000L,
            ) { _ -> guarded("camera.status") { cameraStatusCommand() } },
            Command(
                name = "camera.settings.update",
                description = "Partially update camera / remote / security settings remotely (遠端變更設定): only the fields given change, numbers are clamped to the settings ranges, and the full updated status is returned. Invoke when the user asks from afar (「遠隔の枚数を10枚にして」「警報切って」/「遠端拍攝改成 10 張」「關閉警報」) and confirm from the returned values before saying it changed. The camera toggle is not included — use camera.enable / camera.set_enabled. Qualities are 最高/高/中/低 (or MAX/HIGH/MEDIUM/LOW).",
                optional = mapOf(
                    "normal_quality" to Parameter(JsonType.STRING, "Normal snapshot quality: 最高/高/中/低."),
                    "remote_quality" to Parameter(JsonType.STRING, "Remote capture quality: 最高/高/中/低."),
                    "security_quality" to Parameter(JsonType.STRING, "Security burst quality: 最高/高/中/低."),
                    "remote_burst_count" to Parameter(JsonType.INTEGER, "Remote burst count, 1-20."),
                    "remote_interval_seconds" to Parameter(JsonType.NUMBER, "Remote burst interval in seconds, 0.5-10."),
                    "security_burst_count" to Parameter(JsonType.INTEGER, "Security burst count, 1-20."),
                    "security_interval_seconds" to Parameter(JsonType.NUMBER, "Security burst interval in seconds, 0.5-10."),
                    "security_start_delay_minutes" to Parameter(JsonType.INTEGER, "Security start delay in minutes, 0-10."),
                    "security_alarm_enabled" to Parameter(JsonType.BOOLEAN, "Spoken alarm during security bursts on/off."),
                    "security_sensitivity" to Parameter(JsonType.INTEGER, "Motion sensitivity, 1-10."),
                    "security_cooldown_seconds" to Parameter(JsonType.INTEGER, "Cooldown after a security burst in seconds, 10-600."),
                    "security_daily_limit" to Parameter(JsonType.INTEGER, "Max security photos per day, 10-500."),
                ),
                timeoutMs = 15_000L,
            ) { params -> guarded("camera.settings.update") { cameraSettingsUpdateCommand(params) } },
            Command(
                name = "security.start",
                description = "Start security mode (防犯模式): after the configured delay (or wait_minutes override), watch for motion with the front camera and send burst photos to the current destination chat when something moves. Invoke when the user says 「防犯モードにして」「行ってきます」/「開啟防犯模式」「我出門了」or asks you to watch the room, including remotely from the main phone. The watch continues in the background after the call ends. Fails with camera_off when the camera toggle is off — then ask the user in Traditional Chinese 「鏡頭現在是關的，要幫你打開嗎？」, and only after their OK invoke camera.enable and retry. Never enable silently.",
                optional = mapOf(
                    "wait_minutes" to Parameter(JsonType.INTEGER, "Start-delay override in minutes, 0-10, for this arming only. Default: the saved setting."),
                ),
                timeoutMs = 15_000L,
            ) { params -> guarded("security.start") { securityStartCommand(params) } },
            Command(
                name = "security.stop",
                description = "Stop security mode (結束防犯模式). Invoke when the user says 「ただいま」「防犯切って」/「我回來了」「關閉防犯模式」or asks to stop watching the room, including remotely from the main phone.",
                timeoutMs = 15_000L,
            ) { _ -> guarded("security.stop") { securityStopCommand() } },
            Command(
                name = "night.set",
                description = "Turn night mode (夜間模式, dim standby screen) on or off now. Invoke when the user says 「夜間モードにして」「暗くして」「夜間モード切って」「明るくして」/「開啟夜間模式」「調暗一點」「關閉夜間模式」「調亮一點」, including remotely. A manual change wins over the auto schedule until the next scheduled edge. The device screen shows a banner.",
                required = mapOf(
                    "enabled" to Parameter(JsonType.BOOLEAN, "true = night mode on (dim), false = off (normal brightness)."),
                ),
                timeoutMs = 15_000L,
            ) { params -> guarded("night.set") { nightSetCommand(params) } },
            Command(
                name = "night.schedule.update",
                description = "Update the night-mode auto schedule (夜間模式自動切換): enabled turns automation on/off, start_time/end_time are \"HH:MM\" local times when night mode auto-turns on/off (window may wrap past midnight, e.g. 23:00-07:00). Invoke when the user asks e.g. 「夜11時から朝7時まで自動で暗くして」/「晚上 11 點到早上 7 點自動調暗」. Only given fields change; confirm from returned values.",
                optional = mapOf(
                    "enabled" to Parameter(JsonType.BOOLEAN, "true = auto schedule on, false = off."),
                    "start_time" to Parameter(JsonType.STRING, "Auto-on time \"HH:MM\", e.g. \"23:00\"."),
                    "end_time" to Parameter(JsonType.STRING, "Auto-off time \"HH:MM\", e.g. \"07:00\"."),
                ),
                timeoutMs = 15_000L,
            ) { params -> guarded("night.schedule.update") { nightScheduleUpdateCommand(params) } },
            Command(
                name = "night.status",
                description = "Report night mode state and auto schedule (on/off now, automation enabled, start/end times). Invoke first when asked 「夜間モードどうなってる？」/「夜間模式現在怎樣？」 and answer from these values; do not guess.",
                timeoutMs = 15_000L,
            ) { _ -> guarded("night.status") { nightStatusJson() } },
            Command(
                name = "mic.set",
                description = "Turn the microphone on or off remotely (遠端開關麥克風). Invoke when the user asks from the main phone or while out (「マイクオンにして」「マイク切って」/「開啟麥克風」「關閉麥克風」). Off mutes wake-word detection and call uplink; the device screen shows a banner and the mic icon follows. Fails with hardware_muted when the device hardware mute is on (cannot be released remotely).",
                required = mapOf(
                    "enabled" to Parameter(JsonType.BOOLEAN, "true = mic on, false = mic off (muted)."),
                ),
                timeoutMs = 15_000L,
            ) { params -> guarded("mic.set") { micSetCommand(params) } },
            Command(
                name = "mic.status",
                description = "Report microphone state (enabled, software/hardware mute, permission, wake-word listening). Invoke first when asked 「マイクどうなってる？」/「麥克風現在怎樣？」 and answer from these values; do not guess.",
                timeoutMs = 15_000L,
            ) { _ -> guarded("mic.status") { micStatusJson() } },
            Command(
                name = "speech.say",
                description = "FALLBACK only: read text aloud with on-device Traditional Chinese (Taiwan) TTS. For a camera.snapshot photo reply, first choice is your own Muse voice: check camera.status photo_reply_speech_enabled, synthesize a Traditional Chinese (Taiwan) MP3 at speed 100 in your own speaking voice (default; never specify another voice such as Aria), play via sound.play (<=512KiB, <=30s). Use speech.say only if synthesis/playback fails. Never for security-burst (防犯連拍) or camera.remote (遠端拍攝) replies. Returns spoken=false when setting is off or no Traditional Chinese TTS; then chat reply alone is fine.",
                required = mapOf(
                    "text" to Parameter(JsonType.STRING, "Reply text to read aloud on the device, e.g. what the snapshot photo shows."),
                ),
                timeoutMs = 30_000L,
            ) { params -> guarded("speech.say") { speechSayCommand(params) } },
            Command(
                name = "display.card",
                description = "Show or clear a short text note on the Echo Show 5 ambient standby display.",
                required = mapOf(
                    "text" to Parameter(JsonType.STRING, "Note text to pin on screen, or empty string to clear."),
                ),
            ) { params -> invokeGuarded("display.card", params) },
        )
    }

    internal fun executeDeviceCommand(
        name: String,
        params: JSONObject,
        ownerKey: String? = null,
        onBeforeStateUpdateForTest: (() -> Unit)? = null,
    ): JSONObject {
        return when (name) {
            "echomuse.health" -> {
                val rt = Runtime.getRuntime()
                val s = _state.value
                JSONObject()
                    .put("sdk_version", BuildConfig.MUSE_GADGET_SDK_VERSION)
                    .put("uptime_seconds", SystemClock.elapsedRealtime() / 1000L)
                    .put("jvm_used_mb", (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024))
                    .put("wake_word_enabled", s.wakeWordEnabled)
                    .put("wake_listening_active", s.wakeListeningActive)
                    .put("hardware_mic_muted", s.hardwareMicMuted)
            }
            "display.card" -> {
                val st = store
                if (ownerKey != null && st != null && !st.matchesPairing(ownerKey)) {
                    throw CommandFailure("unpaired", "unpaired")
                }
                val text = sanitizeDisplayText(params.optString("text", "")).trim().take(200)
                onBeforeStateUpdateForTest?.invoke()
                var accepted = true
                _state.update { prev ->
                    val ownerValid = ownerKey == null ||
                        ((st == null || st.matchesPairing(ownerKey)) &&
                            (prev.pairedOwnerKey == ownerKey || (st == null && prev.pairedOwnerKey.isEmpty())))
                    if (!ownerValid) {
                        accepted = false
                        prev
                    } else {
                        prev.copy(pinnedNotice = text)
                    }
                }
                if (!accepted) {
                    throw CommandFailure("unpaired", "unpaired")
                } else {
                    JSONObject().put("pinned", text)
                }
            }
            else -> throw CommandFailure("unsupported", "unknown command: $name")
        }
    }

    private fun restartAudioLoop() {
        diagLog("Diag: AudioLoop restart requested")
        val prev = audioLoopJob
        audioLoopJob = null
        ensureAudioLoop(waitForPrevious = prev)
    }

    private fun ensureAudioLoop(waitForPrevious: Job? = null) {
        if (audioLoopJob?.isActive == true) return
        audioLoopJob = scope.launch {
            if (waitForPrevious != null) {
                try {
                    waitForPrevious.cancelAndJoin()
                } catch (_: Exception) {
                }
            }
            while (isActive) {
                if (!_state.value.hasMicPermission) {
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(2000L)
                    continue
                }
                var record: AudioRecord? = null
                var detector: WakeWordDetector? = null
                var kws: YebaoKwsDetector? = null
                var listenWakeLock: PowerManager.WakeLock? = null
                try {
                    val sensitivity = _state.value.wakeSensitivity
                    val engine = _state.value.wakeEngine
                    if (engine == WakeEngine.YEBAO) {
                        kws = YebaoKwsDetector.create(appContext)
                        if (kws == null) {
                            diagLog("Diag: Yebao KWS unavailable (model/lib missing), falling back to Hey Muse")
                            detector = WakeWordDetector(sensitivity)
                        }
                    } else {
                        detector = WakeWordDetector(sensitivity)
                    }
                    diagLog("Diag: AudioLoop start sensitivity=" + sensitivity + " engine=" + engine)

                    val frameShorts = ShortArray(RealtimeVoiceCall.FRAME_SAMPLES) // 960 samples @ 24 kHz = 40 ms
                    var zeroFrames = 0
                    var consecutiveReadErrors = 0
                    // WakeDiag: diagnostic-only accumulators (no effect on detection behavior).
                    var lastDiagLogMs = 0L
                    var diagMaxRms = 0.0

                    while (isActive && _state.value.hasMicPermission) {
                        // Mic ownership: while the helper app owns
                        // the mic and no call is active, release
                        // AudioRecord entirely so the helper can
                        // record. A call (tap / helper wake) takes
                        // the mic back for its duration.
                        if (_state.value.micOwner == MicOwner.HELPER && !isCallActive) {
                            if (record != null) {
                                try { record?.stop() } catch (_: Exception) {}
                                try { record?.release() } catch (_: Exception) {}
                                record = null
                                _state.update { it.copy(wakeListeningActive = false) }
                                diagLog("Diag: AudioLoop mic released to helper")
                            }
                            if (listenWakeLock?.isHeld == true) listenWakeLock?.release()
                            delay(400L)
                            continue
                        }
                        if (record == null) {
                            record = AndroidMic24kCapture().openRecord()
                            record?.startRecording()
                            diagLog("Diag: AudioLoop mic acquired")
                        }
                        val rec = record ?: continue
                        var readTotal = 0
                        var readErr = 0
                        while (readTotal < frameShorts.size && isActive) {
                            val n = rec.read(frameShorts, readTotal, frameShorts.size - readTotal)
                            if (n < 0) {
                                readErr = n
                                break
                            }
                            if (n == 0) {
                                delay(10L)
                                break
                            }
                            readTotal += n
                        }
                        if (readErr < 0) {
                            consecutiveReadErrors += 1
                            if (consecutiveReadErrors >= 5 || readErr == AudioRecord.ERROR_DEAD_OBJECT) {
                                throw IllegalStateException("AudioRecord read failed ($readErr)")
                            }
                            delay(20L)
                            continue
                        }
                        consecutiveReadErrors = 0
                        if (readTotal <= 0) continue

                        val nowElapsed = SystemClock.elapsedRealtime()
                        if (AndroidMic24kCapture.isPureDigitalSilence(frameShorts, readTotal)) {
                            zeroFrames = (zeroFrames + 1).coerceAtMost(1000)
                        } else {
                            zeroFrames = 0
                        }
                        val hwMuted = zeroFrames >= 15 // >= 0.6s pure zero samples from privacy FPGA gate

                        // WakeDiag: track the loudest frame RMS inside the current log window.
                        try {
                            var sumSq = 0.0
                            for (i in 0 until readTotal) {
                                val v = frameShorts[i].toDouble()
                                sumSq += v * v
                            }
                            val rms = kotlin.math.sqrt(sumSq / readTotal)
                            if (rms > diagMaxRms) diagMaxRms = rms
                            // False-accept probe: while a
                            // wake-started call runs, feed every
                            // frame's level to its watchdog.
                            val probe = falseAcceptProbe
                            if (probe != null && isCallActive &&
                                falseAcceptProbeGen == activeCallGen
                            ) {
                                probe.onFrameRms(rms)
                            }
                            // Silence policy: voice-level mic
                            // input (same 120 RMS bar the SDK's
                            // speech activity uses) counts as
                            // the user talking. Muse's own
                            // speaker echo also crosses it while
                            // speaking, which only ever delays
                            // the silence cut — the safe side.
                            // Require sustained voice (3 frames =
                            // 120ms): a single click or noise
                            // burst resetting the deadline made
                            // the countdown frame visibly grow
                            // back mid-sweep, which looked buggy.
                            if (isCallActive && rms >= 120.0) {
                                callVoiceFrameStreak++
                                if (callVoiceFrameStreak >= 3) {
                                    lastCallVoiceMs = nowElapsed
                                }
                            } else {
                                callVoiceFrameStreak = 0
                            }
                        } catch (_: Exception) {
                        }

                        val callActive = isCallActive
                        if (callActive) {
                            val rawBytes = AndroidMic24kCapture.shortsToLittleEndianBytes(frameShorts, readTotal)
                            // Software mute: replace the uplink PCM with silence.
                            val pcmBytes = if (_state.value.softwareMicMuted) ByteArray(rawBytes.size) else rawBytes
                            preRollBuffer.pushFrame(pcmBytes, nowElapsed)
                        }

                        if (detectorResetRequested.compareAndSet(true, false)) {
                            detector?.reset()
                            kws?.reset()
                            diagLog("Diag: Detector reset (requested)")
                        }

                        val inCooldown = nowElapsed < _state.value.postHangupGuardUntilElapsedMs
                        val curState = _state.value
                        // Phone mode only: detection pauses while the
                        // activity is not in the foreground (the user
                        // is operating the phone, or it is being
                        // driven over adb with the app backgrounded),
                        // unless screen-off wake is enabled (P1).
                        val fgGateOk = !curState.phoneMode || curState.appForeground ||
                            curState.screenOffWakeEnabled
                        val shouldDetect = !callActive &&
                            !inCooldown &&
                            curState.wakeWordEnabled &&
                            !curState.wakeAdminSuspended &&
                            curState.micOwner == MicOwner.KIOSK &&
                            fgGateOk &&
                            !curState.softwareMicMuted &&
                            curState.isPaired &&
                            curState.effectiveStage == ScreenStage.STANDBY &&
                            !hwMuted

                        // Partial wake lock only while actively
                        // listening with screen-off wake on, so the
                        // CPU keeps feeding the detector with the
                        // screen off. Released as soon as detection
                        // pauses for any reason.
                        val wantWakeLock = shouldDetect && curState.screenOffWakeEnabled
                        if (wantWakeLock && listenWakeLock?.isHeld != true) {
                            if (listenWakeLock == null) {
                                val pm = appContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager
                                listenWakeLock = pm?.newWakeLock(
                                    PowerManager.PARTIAL_WAKE_LOCK, "echomuse:screenoff-wake",
                                )?.apply { setReferenceCounted(false) }
                            }
                            try { listenWakeLock?.acquire() } catch (_: Exception) {}
                        } else if (!wantWakeLock && listenWakeLock?.isHeld == true) {
                            try { listenWakeLock?.release() } catch (_: Exception) {}
                        }

                        var woke = false
                        if (shouldDetect) {
                            woke = kws?.feed24k(frameShorts, readTotal)
                                ?: detector?.feed24k(frameShorts, readTotal)
                                ?: false
                        }

                        val cur = _state.value
                        if (cur.hardwareMicMuted != hwMuted) {
                            diagLog("Diag: hwMuted -> " + hwMuted + " zeroFrames=" + zeroFrames)
                        }
                        var wakeScore = 0f
                        if (woke || cur.wakeListeningActive != shouldDetect || cur.hardwareMicMuted != hwMuted) {
                            val score = if (woke) (detector?.takePeakScore() ?: 0f) else 0f
                            if (woke) wakeScore = score
                            _state.update { s ->
                                s.copy(
                                    wakeListeningActive = shouldDetect,
                                    hardwareMicMuted = hwMuted,
                                    lastWakeScore = if (score > 0f) score else s.lastWakeScore,
                                )
                            }
                        }

                        // WakeDiag: once every ~2 s, log why detection is (not) running.
                        // Gated by the persisted setting; read fresh each time so the
                        // settings toggle takes effect without restarting this loop.
                        try {
                            if (curState.wakeDiagLogEnabled && nowElapsed - lastDiagLogMs >= 2000L) {
                                lastDiagLogMs = nowElapsed
                                Log.i(
                                    TAG,
                                    "Diag: WakeDiag: shouldDetect=" + shouldDetect +
                                        " callActive=" + callActive +
                                        " inCooldown=" + inCooldown +
                                        " wakeWordEnabled=" + curState.wakeWordEnabled +
                                        " adminSuspended=" + curState.wakeAdminSuspended +
                                        " fgGateOk=" + fgGateOk +
                                        " softwareMicMuted=" + curState.softwareMicMuted +
                                        " isPaired=" + curState.isPaired +
                                        " stage=" + curState.effectiveStage +
                                        " hwMuted=" + hwMuted +
                                        " zeroFrames=" + zeroFrames +
                                        " maxRms=" + diagMaxRms.toInt() +
                                        " peakScore=" + (detector?.takePeakScore() ?: 0f) + " engine=" + curState.wakeEngine + " screenOffWake=" + curState.screenOffWakeEnabled + " micOwner=" + curState.micOwner,
                                )
                                diagMaxRms = 0.0
                            }
                        } catch (_: Exception) {
                        }

                        if (woke && !isCallActive) {
                            detector?.reset()
                            kws?.reset()
                            diagLog("Diag: Detector reset (wake detected)")
                            appendDetectionLog(
                                DetectionLogPolicy.wakeLine(
                                    System.currentTimeMillis(),
                                    wakeScore,
                                    wakeSensitivityLabel(),
                                ),
                            )
                            startVoiceCall("wake")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Audio capture loop restarting after error: ${e.message}")
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(1500L)
                } finally {
                    try {
                        record?.stop()
                    } catch (_: Exception) {
                    }
                    try {
                        record?.release()
                    } catch (_: Exception) {
                    }
                    try {
                        detector?.close()
                    } catch (_: Exception) {
                    }
                    try {
                        kws?.close()
                    } catch (_: Exception) {
                    }
                    try {
                        if (listenWakeLock?.isHeld == true) listenWakeLock?.release()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun isNetworkOnline(): Boolean {
        val ctx = appContext ?: return false
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

class EchoMuseService : Service() {
    companion object {
        const val CHANNEL_ID = "echomuse_resident"
        const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, EchoMuseService::class.java)
            context.startForegroundService(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        EchoMuseRuntime.initialize(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        EchoMuseRuntime.initialize(this)
        EchoMuseRuntime.refreshPermissions()
        return START_STICKY
    }

    override fun onDestroy() {
        EchoMuseRuntime.closeSoundPlayer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            L10n.t("Kiosk Muse 常駐服務", "Kiosk Muse 常駐サービス", "Kiosk Muse service"),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = L10n.t("維持 Hey Muse 喚醒詞待命與 Muse 連線", "Hey Muse ウェイクワード待受と Muse 接続を維持します", "Keeps Hey Muse wake-word listening and the Muse connection")
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Kiosk Muse")
            .setContentText(L10n.t("Muse 智慧顯示器待命中", "Muse スマートディスプレイ待受中", "Muse smart display standing by"))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}

class AdminCommandReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_SET_TOKEN = "jp.nuits.echomuse.ACTION_SET_TOKEN"
        const val ACTION_START_PAIRING = "jp.nuits.echomuse.ACTION_START_PAIRING"
        const val ACTION_STOP_PAIRING = "jp.nuits.echomuse.ACTION_STOP_PAIRING"
        const val ACTION_START_CALL = "jp.nuits.echomuse.ACTION_START_CALL"
        const val ACTION_HANGUP = "jp.nuits.echomuse.ACTION_HANGUP"
        const val ACTION_TOGGLE_WAKEWORD = "jp.nuits.echomuse.ACTION_TOGGLE_WAKEWORD"
        const val ACTION_PAUSE_WAKE = "jp.nuits.echomuse.ACTION_PAUSE_WAKE"
        const val ACTION_RESUME_WAKE = "jp.nuits.echomuse.ACTION_RESUME_WAKE"
        const val ACTION_SET_CALENDAR_URLS = "jp.nuits.echomuse.ACTION_SET_CALENDAR_URLS"
        const val ACTION_CLEAR_CALENDAR_URLS = "jp.nuits.echomuse.ACTION_CLEAR_CALENDAR_URLS"
        const val ACTION_SET_DESTINATION = "jp.nuits.echomuse.ACTION_SET_DESTINATION"
        const val ACTION_CLEAR_DESTINATION = "jp.nuits.echomuse.ACTION_CLEAR_DESTINATION"
        const val ACTION_GENERATE_DESTINATION = "jp.nuits.echomuse.ACTION_GENERATE_DESTINATION"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val act = intent?.action ?: return
        EchoMuseRuntime.initialize(context)
        when (act) {
            ACTION_SET_TOKEN -> {
                val tok = intent.getStringExtra("token") ?: ""
                val res = EchoMuseRuntime.setSdkToken(tok)
                resultCode = if (res.isSuccess) 0 else 1
                resultData = if (res.isSuccess) {
                    "OK: ${EchoMuseRuntime.state.value.sdkTokenFingerprint}"
                } else {
                    "ERROR: ${res.exceptionOrNull()?.message}"
                }
            }
            ACTION_START_PAIRING -> {
                EchoMuseRuntime.openSetupStep(2)
                EchoMuseRuntime.startBlePairing()
                resultCode = 0
                resultData = "OK: BLE advertising as ${EchoMuseRuntime.state.value.bleName}"
            }
            ACTION_STOP_PAIRING -> {
                EchoMuseRuntime.stopBlePairing()
                resultCode = 0
                resultData = "OK: stopped"
            }
            ACTION_START_CALL -> {
                EchoMuseRuntime.startVoiceCall("adb")
                resultCode = 0
                resultData = "OK: starting call"
            }
            ACTION_HANGUP -> {
                EchoMuseRuntime.hangupCall()
                resultCode = 0
                resultData = "OK: hangup"
            }
            ACTION_TOGGLE_WAKEWORD -> {
                val next = !EchoMuseRuntime.state.value.wakeWordEnabled
                EchoMuseRuntime.setWakeWordEnabled(next)
                resultCode = 0
                resultData = "OK: wakeWordEnabled=$next"
            }
            ACTION_PAUSE_WAKE -> {
                EchoMuseRuntime.setWakeAdminSuspended(true)
                resultCode = 0
                resultData = "OK: wakeAdminSuspended=true"
            }
            ACTION_RESUME_WAKE -> {
                EchoMuseRuntime.setWakeAdminSuspended(false)
                resultCode = 0
                resultData = "OK: wakeAdminSuspended=false"
            }
            ACTION_SET_CALENDAR_URLS -> {
                // Sets the standby calendar card's ICS addresses
                // (extra "urls": one address per line), saved to the
                // same preferences entry as the settings dialog and
                // fetched immediately. The addresses are secrets —
                // anyone holding one can read that calendar — so,
                // exactly like the SDK token, the values are never
                // logged and never echoed back; only the count is.
                val raw = intent.getStringExtra("urls") ?: ""
                val accepted = EchoMuseRuntime.setCalendarIcsUrls(raw)
                val n = EchoMuseRuntime.calendarIcsUrls().size
                resultCode = if (accepted && n > 0) 0 else 1
                resultData = if (accepted && n > 0) {
                    "OK: $n calendar feed(s) set"
                } else {
                    "ERROR: ICS addresses rejected"
                }
            }
            ACTION_CLEAR_CALENDAR_URLS -> {
                // Back to unconfigured: the calendar card hides.
                EchoMuseRuntime.setCalendarIcsUrls("")
                resultCode = 0
                resultData = "OK: calendar feeds cleared"
            }
            ACTION_SET_DESTINATION -> {
                // Sets the voice-call destination side chat
                // (extras "id" and "label"). The ID is a secret
                // of the same class as the ICS addresses: it is
                // never logged and never echoed back — only the
                // entry count and success/failure are reported.
                val id = intent.getStringExtra("id") ?: ""
                val label = intent.getStringExtra("label") ?: ""
                val accepted = EchoMuseRuntime.setDestination(id, label)
                val n = EchoMuseRuntime.destinationEntries().size
                resultCode = if (accepted) 0 else 1
                resultData = if (accepted) {
                    "OK: destination set (entries=$n)"
                } else {
                    "ERROR: destination rejected"
                }
            }
            ACTION_CLEAR_DESTINATION -> {
                // Back to the main chat; saved entries are kept.
                EchoMuseRuntime.clearDestination()
                resultCode = 0
                resultData = "OK: destination cleared"
            }
            ACTION_GENERATE_DESTINATION -> {
                // Creates a destination with an app-generated ID
                // for a brand-new reception chat (extra "label").
                // The generated ID is deliberately NOT returned:
                // it can be read back only on the device itself
                // (settings dialog / authenticated web editor).
                val label = intent.getStringExtra("label") ?: ""
                val accepted = EchoMuseRuntime.generateDestination(label)
                val n = EchoMuseRuntime.destinationEntries().size
                resultCode = if (accepted) 0 else 1
                resultData = if (accepted) {
                    "OK: destination generated (entries=$n)"
                } else {
                    "ERROR: destination label rejected"
                }
            }
            "jp.nuits.echomuse.ACTION_PREVIEW_UI" -> {
                val mode = intent.getStringExtra("mode") ?: "reset"
                EchoMuseRuntime.applyUiPreview(mode)
                resultCode = 0
                resultData = "OK: preview=$mode"
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        // Android 14+: a microphone foreground service cannot be
        // created from BOOT_COMPLETED (while-in-use permission),
        // and background activity starts are restricted too.
        // Post a tap-to-start notification instead; tapping it
        // opens the app, which starts the service while visible.
        // After that, screen-off wake keeps listening.
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "echomuse_boot"
            nm.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    L10n.t("夜寶喚醒啟動", "起動のお知らせ", "Wake startup"),
                    NotificationManager.IMPORTANCE_HIGH,
                )
            )
            val pi = PendingIntent.getActivity(
                context,
                2001,
                Intent(context, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                ),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = Notification.Builder(context, channelId)
                .setContentTitle(L10n.t("點按啟動夜", "タップして起動", "Tap to start"))
                .setContentText(
                    L10n.t(
                        "開機後點一下，關螢幕喚醒才會開始待命",
                        "起動後にタップすると待受が始まります",
                        "Tap once after boot to start wake listening",
                    )
                )
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(2001, n)
        } catch (_: Exception) {
        }
    }
}

/** Entry point for the companion helper app (same signing key,
 *  signature permission). Actions:
 *  - ACTION_HELPER_WAKE: helper heard 夜寶; extra "text" is the
 *    recognized sentence to pin as a caption (may be empty).
 *  - ACTION_SET_MIC_OWNER: extra "owner" = "kiosk" | "helper". */
class HelperWakeReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_HELPER_WAKE = "jp.nuits.echomuse.ACTION_HELPER_WAKE"
        const val ACTION_SET_MIC_OWNER = "jp.nuits.echomuse.ACTION_SET_MIC_OWNER"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val act = intent?.action ?: return
        EchoMuseRuntime.initialize(context)
        when (act) {
            ACTION_HELPER_WAKE -> {
                EchoMuseRuntime.onHelperWake(intent.getStringExtra("text") ?: "")
            }
            ACTION_SET_MIC_OWNER -> {
                val owner = if (intent.getStringExtra("owner") == "helper") {
                    MicOwner.HELPER
                } else {
                    MicOwner.KIOSK
                }
                EchoMuseRuntime.setMicOwner(owner)
            }
        }
    }
}
