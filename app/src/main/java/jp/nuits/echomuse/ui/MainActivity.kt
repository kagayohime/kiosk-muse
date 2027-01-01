package jp.nuits.echomuse.ui

import android.Manifest
import jp.nuits.echomuse.BuildConfig
import jp.nuits.echomuse.L10n
import jp.nuits.echomuse.R
import jp.nuits.echomuse.board.RegionOption
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.content.res.Configuration
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import jp.nuits.echomuse.camera.CameraController
import jp.nuits.echomuse.camera.PhotoQuality
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.Choreographer
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import jp.nuits.echomuse.board.AnniversaryPolicy
import jp.nuits.echomuse.board.BoardAlertLevel
import jp.nuits.echomuse.board.BoardDay
import jp.nuits.echomuse.board.bucketizeCalendarEvents
import jp.nuits.echomuse.board.CalendarCardDisplay
import jp.nuits.echomuse.board.calendarCardDisplay
import jp.nuits.echomuse.board.calendarTabDisplay
import jp.nuits.echomuse.board.CalendarSource
import jp.nuits.echomuse.board.CalendarTabDisplay
import jp.nuits.echomuse.board.DeviceCalendarStatus
import jp.nuits.echomuse.board.calendarTimeLabel
import jp.nuits.echomuse.board.IcsFeedPolicy
import jp.nuits.echomuse.board.IcsUrlReject
import jp.nuits.echomuse.board.IcsUrlsValidation
import jp.nuits.echomuse.board.validateCalendarUrlsText
import jp.nuits.echomuse.board.NameplatePolicy
import jp.nuits.echomuse.board.SlideTransition
import jp.nuits.echomuse.board.SlideshowPolicy
import jp.nuits.echomuse.board.weatherKind
import jp.nuits.echomuse.board.weatherText
import jp.nuits.muse.protocol.AvatarAssets
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseService
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.echomuse.service.ScreenStage
import jp.nuits.muse.wakeword.WakeSensitivity
import jp.nuits.echomuse.web.QrCode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/**
 * Caption card scroll view that clips its content below the top
 * padding strip. scrollCaptionToBottom snaps the scroll position
 * to a line top, which puts the first fully visible line exactly
 * paddingTop below the card top -- but that same paddingTop strip
 * then shows the bottom slice of the previous line (its bottom
 * paddingTop pixels), which looked like a half-cut line peeking
 * in at the top of the card on device. Whether it was visible
 * depended on the previous line: a blank paragraph-break line or
 * a line whose glyphs end above that slice showed nothing, while
 * a normal text line showed its lower halves -- hence it seemed
 * to come and go. The bottom padding strip has the mirror
 * problem: it can show the top slice of the next line below
 * the last fully visible one. Clipping both strips makes the
 * padding read as clean blank space and the visible region
 * exactly the whole-line inner viewport the layout aligns to
 * (height - paddingTop - paddingBottom is a whole number of
 * lines), so the last line the snapped scroll guarantees in
 * full sits entirely above the bottom clip. The card
 * background and scrollbar are drawn outside dispatchDraw, so
 * they are unaffected.
 *
 * Coordinate space: View.draw translates the canvas by
 * (-scrollX, -scrollY) before dispatchDraw, so clip bounds
 * given here are in scrolled content coordinates, not viewport
 * coordinates. The clip rectangle must therefore be offset by
 * scrollY; without that (layout9) the clip window slid up by
 * exactly the scroll amount, cutting the caption off a few
 * lines below the card top and leaving the rest of the card
 * blank once the transcript had scrolled -- worse the further
 * it had scrolled, which is why it looked worse than layout8
 * on device.
 *
 * Manual scrolling can still stop mid-line inside that inner
 * viewport, so once scrolling settles (touch up + fling done)
 * the position snaps to the nearest line top. The automatic
 * scroll-to-bottom already lands on a line top, so the snap
 * is a no-op for it.
 */
class CaptionScrollView(context: android.content.Context) : ScrollView(context) {
    private var touching = false
    // True from a finger down until the post-fling snap has run.
    // The snap must only ever correct manual scrolling: when it
    // also reacted to programmatic scrolls (layout9), a snap
    // scheduled by an earlier scroll could fire after the
    // transcript had grown and pull the view back to the
    // nearest line top of the old position, leaving the newest
    // lines below the fold with nothing left to trigger another
    // auto-scroll -- "scrolled, but not to the end" on device.
    private var manualScroll = false
    private val snapRunnable = Runnable { snapToLineBoundary() }

    override fun dispatchDraw(canvas: Canvas) {
        val save = canvas.save()
        // Canvas is already translated by (-scrollX, -scrollY):
        // offset the clip by the scroll position so it lands on
        // the viewport's padding strips (see class comment).
        // Guard band: even snapped exactly to a line top, the
        // previous line's ink can cross its line boundary by a
        // few px (tall glyphs / descenders at some caption
        // sizes), leaving a slight cut-off remnant at the card
        // top on device in portrait. Extending the top clip a
        // few px into the first visible line's leading (glyph
        // tops sit ~1/4 line below the line top) removes that
        // remnant without touching the first line's ink. Only
        // while not manually scrolling, so a finger drag still
        // slides content naturally under the card top.
        val guard = if (!manualScroll && scrollY > 0) {
            val text = getChildAt(0) as? TextView
            ((text?.lineHeight ?: 0) / 6).coerceIn(0, 12)
        } else {
            0
        }
        canvas.clipRect(
            scrollX, paddingTop + guard + scrollY,
            scrollX + width, height - paddingBottom + scrollY,
        )
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                touching = true
                manualScroll = true
                removeCallbacks(snapRunnable)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                scheduleSnap()
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        // Only track settling of a manual fling; programmatic
        // auto-scrolls already land on a line top and must not
        // be second-guessed by the snap.
        if (manualScroll && !touching) scheduleSnap()
    }

    private fun scheduleSnap() {
        removeCallbacks(snapRunnable)
        postDelayed(snapRunnable, 140)
    }

    private fun snapToLineBoundary() {
        if (touching) return
        manualScroll = false
        val text = getChildAt(0) as? TextView ?: return
        val layout = text.layout ?: return
        if (layout.lineCount == 0) return
        val maxScroll = maxOf(0, text.height + paddingTop + paddingBottom - height)
        if (maxScroll == 0) return
        // Scrolling by getLineTop(i) puts line i's top exactly
        // paddingTop below the card top (same convention as
        // scrollCaptionToBottom), so line tops are the snap
        // positions. The furthest useful position is the first
        // line top at or past the minimum scroll that shows the
        // last line in full above the bottom clip; line tops
        // beyond that (reachable only because the caption text
        // carries a line of bottom padding to extend the scroll
        // range, see scrollCaptionToBottom) would leave the
        // card mostly blank, so they are not candidates.
        // Snap instantly, not smoothly: captions should jump a
        // whole line at a time and never rest mid-line.
        val last = layout.lineCount - 1
        val minScroll = paddingTop + layout.getLineBottom(last) - (height - paddingBottom)
        if (minScroll <= 0) {
            if (scrollY != 0) scrollTo(0, 0)
            return
        }
        var bottomTarget = layout.getLineTop(last)
        for (i in 0..last) {
            if (layout.getLineTop(i) >= minScroll) {
                bottomTarget = layout.getLineTop(i)
                break
            }
        }
        if (bottomTarget > maxScroll) {
            // Clamping to maxScroll would rest mid-line; step
            // back to the nearest line top inside the range
            // (top boundary wins, bottom blank absorbs).
            var stepped = 0
            for (i in 0..last) {
                if (layout.getLineTop(i) > maxScroll) break
                stepped = layout.getLineTop(i)
            }
            bottomTarget = stepped
        }
        var best = 0
        var bestDist = Int.MAX_VALUE
        for (i in 0 until layout.lineCount) {
            val candidate = layout.getLineTop(i)
            if (candidate > bottomTarget) break
            val dist = kotlin.math.abs(candidate - scrollY)
            if (dist < bestDist) {
                bestDist = dist
                best = candidate
            }
        }
        val bottomDist = kotlin.math.abs(bottomTarget - scrollY)
        if (bottomDist < bestDist) {
            bestDist = bottomDist
            best = bottomTarget
        }
        if (bestDist > 1) scrollTo(0, best)
    }
}

class PerimeterFrameView(context: android.content.Context) : View(context) {
    enum class SignalMode {
        OFF,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        WARNING,
        ERROR,
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val strokeWidthPx = dp(9f)
    private var mode: SignalMode = SignalMode.OFF
    private var dimFactor: Float = 1f
    private var countdownEnd = 0L
    // Countdown frame settings (layout11): sweep window,
    // stroke width and color, all from the settings sliders.
    private var countdownWindowSec = 5
    private var countdownWidthPx = dp(9f)
    private var countdownColor = 0xFFFFD38A.toInt()

    fun setCountdownStyle(widthDp: Int, color: Int) {
        val w = dp(widthDp.toFloat())
        if (w == countdownWidthPx && color == countdownColor) return
        countdownWidthPx = w
        countdownColor = color
        invalidate()
    }
    private val border = Path()
    private val remainingBorder = Path()
    private val measure = PathMeasure()
    private var phaseStartMs = System.currentTimeMillis()

    /**
     * [deadlineElapsedMs] is the exact silence-hangup deadline
     * (elapsedRealtime) from the service, or 0 for no frame.
     * Deriving the sweep from this fixed deadline keeps it
     * monotonic: the old code reconstructed an end from the
     * rounded-up whole seconds on every render, so the end
     * drifted by up to a second as the rounding phase moved
     * and the frame visibly shrank and grew mid-sweep. The
     * deadline only moves when silence genuinely resets
     * (sustained voice / busy phase), which refills the frame.
     */
    fun setCountdown(deadlineElapsedMs: Long, windowSec: Int = 5) {
        if (windowSec > 0) countdownWindowSec = windowSec
        if (deadlineElapsedMs == 0L || windowSec == 0) {
            if (countdownEnd == 0L) return
            countdownEnd = 0L
            invalidate()
            return
        }
        if (countdownEnd != deadlineElapsedMs) {
            countdownEnd = deadlineElapsedMs
            invalidate()
        }
    }

    fun setSignal(newMode: SignalMode, nightDim: Boolean) {
        val changed = mode != newMode || dimFactor != (if (nightDim) 0.55f else 1f)
        mode = newMode
        dimFactor = if (nightDim) 0.55f else 1f
        if (changed) {
            phaseStartMs = System.currentTimeMillis()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == SignalMode.OFF) return

        val now = System.currentTimeMillis()
        val t = (now - phaseStartMs) / 1000.0
        val counting = countdownEnd != 0L && mode == SignalMode.LISTENING
        val effectiveStroke = if (counting) countdownWidthPx else strokeWidthPx
        val half = effectiveStroke / 2f
        rect.set(half, half, width - half, height - half)

        val baseColor = when (mode) {
            SignalMode.OFF -> return
            SignalMode.CONNECTING -> 0xFF38BDF8.toInt() // Sky Blue
            SignalMode.LISTENING -> 0xFF00D4FF.toInt() // Bright Cyan
            SignalMode.THINKING -> 0xFFA78BFA.toInt() // Violet
            SignalMode.SPEAKING -> 0xFF34D399.toInt() // Emerald
            SignalMode.WARNING -> 0xFFF59E0B.toInt() // Amber
            SignalMode.ERROR -> 0xFFEF4444.toInt() // Coral Red
        }

        val pulse = when (mode) {
            SignalMode.CONNECTING -> (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 2 * PI / 1.4))).toFloat()
            SignalMode.SPEAKING -> (0.65 + 0.35 * (0.5 + 0.5 * sin(t * 2 * PI / 0.9))).toFloat()
            SignalMode.THINKING -> 0.55f
            else -> 0.95f
        }
        val alpha = (255 * pulse * dimFactor).toInt().coerceIn(40, 255)
        strokePaint.strokeWidth = effectiveStroke
        strokePaint.color = (baseColor and 0x00FFFFFF) or (alpha shl 24)
        if (counting) {
            val windowMs = countdownWindowSec.coerceAtLeast(1) * 1000f
            val fraction = ((countdownEnd - android.os.SystemClock.elapsedRealtime()) / windowMs).coerceIn(0f, 1f)
            border.rewind()
            border.addRoundRect(rect, dp(10f), dp(10f), Path.Direction.CW)
            measure.setPath(border, true)
            remainingBorder.rewind()
            measure.getSegment(0f, measure.length * fraction, remainingBorder, true)
            strokePaint.color = (countdownColor and 0x00FFFFFF) or (0x40 shl 24)
            canvas.drawPath(border, strokePaint)
            strokePaint.color = countdownColor
            canvas.drawPath(remainingBorder, strokePaint)
            if (fraction > 0f) postInvalidateDelayed(33L)
            return
        }
        canvas.drawRoundRect(rect, dp(10f), dp(10f), strokePaint)

        if (mode == SignalMode.THINKING) {
            val cycle = ((t % 1.2) / 1.2).toFloat()
            val pos = if (cycle < 0.5f) cycle * 2f else (1f - cycle) * 2f
            val bandW = width * 0.28f
            val left = pos * (width - bandW)
            sweepPaint.color = (0xFFC4B5FD.toInt() and 0x00FFFFFF) or ((240 * dimFactor).toInt() shl 24)
            canvas.drawRoundRect(left, 0f, left + bandW, strokeWidthPx * 1.15f, dp(4f), dp(4f), sweepPaint)
        }

        if (mode == SignalMode.CONNECTING || mode == SignalMode.THINKING || mode == SignalMode.SPEAKING) {
            postInvalidateDelayed(33L)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class StageVisualizerView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var phase: CallPhase = CallPhase.LISTENING
    private var smoothedLevel = 0.15f

    fun updateState(callPhase: CallPhase, micRms: Int) {
        phase = callPhase
        val norm = (micRms / 1800f).coerceIn(0.08f, 1.0f)
        smoothedLevel = smoothedLevel * 0.55f + norm * 0.45f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val t = System.currentTimeMillis() / 1000.0

        when (phase) {
            CallPhase.LISTENING -> {
                paint.color = Color.WHITE
                val barW = dp(9f)
                val gap = dp(9f)
                val maxH = dp(112f).coerceAtMost(height * 0.78f)
                val minH = dp(22f)
                val weights = floatArrayOf(0.55f, 0.85f, 1.0f, 0.82f, 0.52f)
                val totalW = weights.size * barW + (weights.size - 1) * gap
                var x = cx - totalW / 2f
                for (i in weights.indices) {
                    val wave = (0.85 + 0.15 * sin(t * 7.0 + i * 0.9)).toFloat()
                    val h = (minH + (maxH - minH) * smoothedLevel * weights[i] * wave).coerceIn(minH, maxH)
                    canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, paint)
                    x += barW + gap
                }
                postInvalidateDelayed(40L)
            }
            CallPhase.THINKING -> {
                val r = dp(12f)
                val gap = dp(34f)
                for (i in -1..1) {
                    val pulse = (0.35 + 0.65 * (0.5 + 0.5 * sin(t * 5.0 - i * 0.85))).toFloat()
                    val alpha = (255 * pulse).toInt().coerceIn(60, 255)
                    paint.color = (0xFFA78BFA.toInt() and 0x00FFFFFF) or (alpha shl 24)
                    val radius = r * (0.8f + 0.3f * pulse)
                    canvas.drawCircle(cx + i * gap, cy, radius, paint)
                }
                postInvalidateDelayed(40L)
            }
            else -> {
                val r = dp(24f)
                val pulse = (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 4.0))).toFloat()
                paint.color = (0xFF38BDF8.toInt() and 0x00FFFFFF) or ((220 * pulse).toInt() shl 24)
                canvas.drawCircle(cx, cy, r * (0.85f + 0.2f * pulse), paint)
                postInvalidateDelayed(40L)
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class MainActivity : Activity() {
    // layout33: a rendering exception must never take the whole
    // app down (layout30/32 crashed shortly after connecting /
    // opening settings, and the UI scope had no handler, so any
    // throw inside renderState killed the process). Log and
    // keep collecting; the next state emission re-renders.
    private val uiExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e("EchoMuse", "Unhandled UI coroutine exception", throwable)
        EchoMuseRuntime.recordCrash("ui", throwable)
    }
    private val uiScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + uiExceptionHandler)
    private var clockJob: Job? = null

    private lateinit var rootFrame: FrameLayout
    private lateinit var perimeterView: PerimeterFrameView
    private lateinit var dimScrimView: View

    // Mode containers
    private lateinit var standbyContainer: FrameLayout
    private lateinit var callContainer: FrameLayout
    private lateinit var setupContainer: FrameLayout
    private lateinit var settingsOverlay: FrameLayout

    // Web setup page screen (PIN / QR / URL), shown only while a
    // web setup session runs; see EchoMuseRuntime.startWebSetup.
    private lateinit var webSetupOverlay: FrameLayout
    private lateinit var webSetupPinText: TextView
    private lateinit var webSetupUrlText: TextView
    private lateinit var webSetupUrlCaption: TextView
    private lateinit var webSetupQrView: ImageView
    private lateinit var webSetupQrToggle: TextView
    private lateinit var webSetupRemainText: TextView
    private lateinit var webSetupScreenStatus: TextView
    private var webSetupQrForText: String? = null
    private var webSetupQrPx: Int = 264
    /** Which QR the web setup screen shows: the access URL
     *  (false) or the detection-log download URL (true). The
     *  log viewer's QR button sets it before opening this
     *  screen; the settings rows that open the screen for
     *  setup reset it. */
    private var webSetupQrShowLog: Boolean = false

    // Detection log viewer (settings bottom row): a read-only
    // scrollable view of the ring log, newest first.
    private lateinit var detectionLogOverlay: FrameLayout
    private lateinit var detectionLogTextView: TextView

    // Standby views
    private lateinit var micState: View
    private var micIcon: ImageView? = null
    private lateinit var talk: TextView
    private var talkTextPx: Int = 22
    private lateinit var walk: StandbyMotion
    private lateinit var clockTextView: TextView
    private lateinit var dateTextView: TextView
    private lateinit var pinnedNoticeView: TextView
    private lateinit var standbyNightBtn: View
    // Landscape standby only (layout21): the mic / night / gear
    // buttons top-right start hidden; tapping an empty part of
    // the screen toggles them, and they auto-hide after a few
    // seconds. Portrait keeps its header buttons always visible,
    // so these fields are only wired up in buildStandbyLayout and
    // reset on every rebuild (rotation back to landscape starts
    // hidden again).
    private var landscapeIconBtns: List<View> = emptyList()
    private var landscapeIconsShown = false
    private val landscapeIconsAutoHide = Runnable {
        // Never vanish mid-operation: while settings (or web
        // setup) is open, keep waiting and re-check later.
        if ((::settingsOverlay.isInitialized &&
                settingsOverlay.visibility == View.VISIBLE) ||
            (::webSetupOverlay.isInitialized &&
                webSetupOverlay.visibility == View.VISIBLE)
        ) {
            scheduleLandscapeIconsAutoHide()
        } else {
            setLandscapeIconsShown(false)
        }
    }
    // Portrait only: the ImageView inside the night button, swapped
    // between moon/sun by the shared render code (the button itself
    // is a FrameLayout there, not a TextView).
    private var nightIcon: ImageView? = null
    // layout25: top-right camera toggle button (both standby
    // layouts rebuild it; renderCameraToggle drives it) and the
    // camera preview overlay + status banner (root-level, so
    // they show over standby and call screens alike).
    private var cameraToggleBtn: FrameLayout? = null
    private var cameraToggleIcon: ImageView? = null
    // layout28: security-mode shield button beside the camera
    // toggle in the same top-right group.
    private var securityToggleBtn: FrameLayout? = null
    private var securityToggleIcon: ImageView? = null
    private lateinit var cameraOverlay: FrameLayout
    // layout27: orientation/screen size the preview overlay was
    // last sized+positioned for, so a rotation while the preview
    // is open triggers a re-layout for the new orientation.
    private var cameraOverlayPortrait: Boolean? = null
    private var cameraOverlayScreenW = 0
    private var cameraOverlayScreenH = 0
    // layout29: caption-column centre the preview was last
    // placed on; if the caption card settles elsewhere after
    // the first placement (rotation rebuild, call start),
    // the overlay re-centres instead of staying stale.
    private var cameraOverlayCenterX = -1f
    private var cameraOverlayCenterY = -1f
    private lateinit var cameraPreviewView: TextureView
    private lateinit var cameraBanner: TextView
    private lateinit var standbyPrimaryCard: FrameLayout
    private lateinit var standbyAvatarImage: ImageView
    private lateinit var standbyAvatarVideo: TextureView
    private lateinit var standbyPrimaryTitle: TextView

    // v7 board views (weather / warnings / railway info)
    private lateinit var standbyPortrait: FrameLayout
    private lateinit var standbyAvatarRim: View
    private lateinit var standbyAvatarHalo: View
    private lateinit var clockGroup: FrameLayout
    private lateinit var precipPanel: FrameLayout
    private lateinit var precipTextView: TextView
    private lateinit var weeklyPanel: FrameLayout
    private lateinit var weeklyColumns: List<WeeklyColumn>
    private lateinit var infoBand: InfoBandView
    private var bandJob: Job? = null
    private var bandSignature: String? = null
    private var lastWeeklyKey: String? = null
    private var lastPrecipText: String? = null

    // v9.2 landscape (Echo) calendar card: a fixed-height card in
    // the portrait group between the avatar and the weekly panel.
    // The portrait group is what the burn-in walk moves, so the
    // card swaps sides together with the avatar. While the card is
    // shown the avatar element shrinks to about 2/3; while the card
    // is hidden the layout is exactly the traditional one. Only
    // built in the landscape layout; the phone uses the portrait
    // stack's own calendar card instead.
    private lateinit var landscapeCalCard: FrameLayout
    private lateinit var landscapeCalViewport: FrameLayout
    private lateinit var landscapeCalRows: LinearLayout
    private lateinit var landscapeCalFade: View
    private lateinit var landscapeCalTabToday: TextView
    private lateinit var landscapeCalTabTomorrow: TextView
    private var landscapeCalShown = false
    private var landscapeCalBand = false
    private var lastLandscapeCalKey: String? = null
    private var landscapeCalJob: Job? = null
    // Height of one copy of the landscape calendar rows. When the
    // rows overflow, a second identical copy is appended below
    // (layout18) so the crawl can wrap seamlessly; the scroll
    // offset cycles over this single-copy height.
    private var landscapeCalContentH = 0

    private class WeeklyColumn(
        val root: FrameLayout,
        val date: TextView,
        val weekday: TextView,
        val icon: WeatherIconView,
        val temps: TextView,
    )

    /**
     * One slideshow surface: two stacked photo views plus a
     * black fade view, driven by [show] with the selected
     * transition pattern. Animations are ViewPropertyAnimator
     * only (a few hundred ms, one view at a time) so the Echo's
     * GPU stays ahead of them; the slow zoom is a single
     * full-interval scale animation.
     */
    private inner class SlideSurface(
        private val back: ImageView,
        private val front: ImageView,
        private val fade: View,
    ) {
        private var showingFront = false
        private var hasImage = false

        fun show(bitmap: Bitmap, transition: SlideTransition, intervalMs: Long) {
            val incoming = if (showingFront) back else front
            val outgoing = if (showingFront) front else back
            incoming.animate().cancel()
            outgoing.animate().cancel()
            fade.animate().cancel()
            incoming.setImageBitmap(bitmap)
            incoming.visibility = View.VISIBLE
            val first = !hasImage
            when {
                first || transition == SlideTransition.NONE -> {
                    incoming.alpha = 1f
                    incoming.translationX = 0f
                    incoming.scaleX = 1f
                    incoming.scaleY = 1f
                    outgoing.visibility = View.GONE
                    if (!first && transition == SlideTransition.SLOW_ZOOM) {
                        startZoom(incoming, intervalMs)
                    }
                }
                transition == SlideTransition.CROSSFADE -> {
                    incoming.alpha = 0f
                    incoming.translationX = 0f
                    incoming.scaleX = 1f
                    incoming.scaleY = 1f
                    outgoing.visibility = View.VISIBLE
                    incoming.animate().alpha(1f)
                        .setDuration(SlideshowPolicy.CROSSFADE_MS)
                        .withEndAction {
                            outgoing.visibility = View.GONE
                            outgoing.alpha = 1f
                        }
                        .start()
                }
                transition == SlideTransition.SLIDE -> {
                    incoming.alpha = 1f
                    incoming.scaleX = 1f
                    incoming.scaleY = 1f
                    val w = if (incoming.width > 0) {
                        incoming.width.toFloat()
                    } else {
                        resources.displayMetrics.widthPixels.toFloat()
                    }
                    incoming.translationX = w
                    outgoing.visibility = View.VISIBLE
                    incoming.animate().translationX(0f)
                        .setDuration(600L)
                        .withEndAction { outgoing.visibility = View.GONE }
                        .start()
                }
                transition == SlideTransition.BLACK_FADE -> {
                    fade.visibility = View.VISIBLE
                    fade.animate().alpha(1f).setDuration(300L)
                        .withEndAction {
                            incoming.alpha = 1f
                            incoming.translationX = 0f
                            incoming.scaleX = 1f
                            incoming.scaleY = 1f
                            outgoing.visibility = View.GONE
                            fade.animate().alpha(0f).setDuration(300L)
                                .withEndAction { fade.visibility = View.GONE }
                                .start()
                        }
                        .start()
                }
                transition == SlideTransition.SLOW_ZOOM -> {
                    incoming.alpha = 1f
                    incoming.translationX = 0f
                    outgoing.visibility = View.GONE
                    startZoom(incoming, intervalMs)
                }
                else -> {
                    // RANDOM reaches here already resolved.
                    incoming.alpha = 1f
                    outgoing.visibility = View.GONE
                }
            }
            showingFront = !showingFront
            hasImage = true
        }

        private fun startZoom(view: ImageView, intervalMs: Long) {
            view.scaleX = 1f
            view.scaleY = 1f
            view.animate().scaleX(1.08f).scaleY(1.08f)
                .setDuration(intervalMs)
                .setInterpolator(android.view.animation.LinearInterpolator())
                .start()
        }

        fun hide() {
            back.animate().cancel()
            front.animate().cancel()
            fade.animate().cancel()
            back.visibility = View.GONE
            front.visibility = View.GONE
            fade.visibility = View.GONE
            back.alpha = 1f
            front.alpha = 1f
            fade.alpha = 0f
            hasImage = false
        }
    }

    private lateinit var callHeaderText: TextView
    private lateinit var callLiveVideoView: TextureView
    private lateinit var callAvatarImage: ImageView
    private lateinit var stageVisualizer: StageVisualizerView
    private lateinit var captionScrollView: ScrollView
    private lateinit var captionTextView: TextView
    private lateinit var jumpLatestBtn: TextView
    private lateinit var bargeInBtn: TextView
    private lateinit var callName: TextView

    // Avatar & live H.264 media state
    private var loadedStillKey: String? = null
    private var loadedStillBitmap: Bitmap? = null
    private lateinit var callAvatarVideo: TextureView
    private var clipPlayer: MediaPlayer? = null
    private var clipTarget: TextureView? = null
    private var playingClip: File? = null
    private var playingAssets: AvatarAssets? = null
    private var resumed = false
    private var screenWakeLock: PowerManager.WakeLock? = null
    private var callLiveSurface: Surface? = null
    private var lastLiveVideoW: Int = 0
    private var lastLiveVideoH: Int = 0

    // Setup views
    private lateinit var setupStepHeader: TextView
    private lateinit var setupCloseBtn: TextView
    private lateinit var setupTitle: TextView
    private lateinit var setupStatus: TextView
    private lateinit var setupPrimaryBtn: TextView
    private lateinit var setupSecondaryBtn: TextView
    private lateinit var setupHelpTitle: TextView
    private lateinit var setupHelp: TextView

    // Settings views
    private lateinit var tokenStatus: TextView
    private lateinit var pairStatus: TextView
    private lateinit var destStatus: TextView
    private lateinit var slideshowStatus: TextView
    private lateinit var transitionButton: TextView

    /** Standby destination label (both layouts share the field;
     *  only one layout is built per device). Shown as a small
     *  nameplate straddling the bottom edge of the avatar disc. */
    private lateinit var destLabelView: TextView

    // Nameplate geometry, in the plate parent's coordinates (the
    // portrait group on the Echo, the avatar frame on the phone):
    // the disc's center X and bottom-edge Y the plate straddles,
    // plus the plate's metrics. The layout builders set these;
    // the landscape calendar-shrink layout moves them with the
    // disc (see applyLandscapeCalendarLayout).
    private var destPlateCenterX: Int = 170
    private var destPlateBottomY: Int = 329
    private var destPlateHeight: Int = 30
    private var destPlatePadH: Int = 14
    private var destPlateMinW: Int = 110
    private var destPlateMaxW: Int = 330

    private fun makeDestPlate(sizePx: Int, radius: Float): TextView =
        label("", sizePx).apply {
            gravity = Gravity.CENTER
            // On the phone, the system font's glyph ink reaches
            // past the ascent/descent box that includeFontPadding
            // =false lays out with, and the plate's text was
            // clipped at its lower edge. Keeping the font padding
            // in the layout there makes the layout box cover the
            // font's full extents. The Echo's font renders the
            // plate correctly as it is, so landscape is untouched.
            includeFontPadding = portraitMode
            isSingleLine = true
            // One line, always: the plate's width is fixed (see
            // layoutDestPlate), and a label too long for it
            // marquee-scrolls inside the plate instead of
            // wrapping to a second line or being clipped.
            // Marquee only runs while the view is selected, so
            // the plate stays selected.
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            setHorizontallyScrolling(true)
            isSelected = true
            setTextColor(0xFFE8ECF7.toInt())
            background = roundedBg(0xE61A2138.toInt(), radius, 0xFF4A5878.toInt(), 1)
        }

    /** Sizes the nameplate to its FIXED width (see
     *  [NameplatePolicy]: the reference text plus a couple of
     *  characters of headroom, whatever label is showing) and
     *  positions it straddling the avatar disc's bottom edge.
     *  Called when the text changes and whenever the avatar
     *  geometry moves. */
    private fun layoutDestPlate() {
        if (!::destLabelView.isInitialized) return
        val lp = destLabelView.layoutParams as? FrameLayout.LayoutParams ?: return
        val paint = destLabelView.paint
        val w = NameplatePolicy.fixedWidth(
            referenceTextWidth = paint.measureText(NameplatePolicy.REFERENCE_TEXT),
            extraCharWidth = paint.measureText(NameplatePolicy.EXTRA_CHAR_SAMPLE),
            padH = destPlatePadH,
            minW = destPlateMinW,
            maxW = destPlateMaxW,
        )
        val x = destPlateCenterX - w / 2
        val y = destPlateBottomY - destPlateHeight / 2
        if (lp.width == w && lp.height == destPlateHeight &&
            lp.leftMargin == x && lp.topMargin == y
        ) return
        lp.width = w
        lp.height = destPlateHeight
        lp.leftMargin = x
        lp.topMargin = y
        destLabelView.layoutParams = lp
    }

    // "What day is today" block (both layouts share the fields;
    // only one layout is built per device): a small stack of
    // single-line TextViews, one anniversary per line. Lines
    // never wrap; a line too long for the block marquee-scrolls
    // (the nameplate's technique), and items beyond one page
    // rotate in page by page (see tickAnniversaries).
    private lateinit var annivBlock: FrameLayout
    private lateinit var annivHeading: TextView
    private lateinit var annivLines: List<TextView>
    private lateinit var annivScrollView: ScrollView
    private lateinit var annivScrollContent: LinearLayout
    private var annivTextSizePx: Float = 16f
    private var annivItemGapPx: Int = 10
    private var annivScrollLoopStarted = false
    // Frame-synced crawl state (layout17): the offset is kept
    // as a float and applied as integer ScrollView scroll plus
    // a fractional content translation, so movement is smooth
    // at display refresh rate instead of 1px steps every 60ms.
    private var annivScrollOffsetPx = 0f
    private var annivScrollPauseUntilMs = 0L
    private var annivScrollAtBottom = false
    private var annivLastFrameMs = 0L
    private var annivRenderKey: String = ""
    private var annivPageStartedMs: Long = 0L
    // True while the landscape standby layout owns annivBlock
    // (its geometry is switched wide/narrow with the precip
    // panel; the portrait stack layout is never touched).
    private var annivLandscape = false
    private var annivWide: Boolean? = null
    // Info-band state the current anniv geometry was applied
    // for (layout20: the card shrinks while the band is up so
    // its bottom stays aligned with the calendar card's).
    private var annivBandApplied: Boolean? = null

    /** Display form of one anniversary item: drop stray leading
     *  punctuation left by markup stripping (items arrived as
     *  "：年忘れにっぽんの歌…" on the phone), and for very long
     *  items cut a trailing parenthetical detail so the name
     *  itself fits the card instead of being sliced mid-way. */
    private fun annivDisplayText(raw: String): String {
        var s = raw.trim().trimStart('：', ':', '・', '-', '–', '—', ' ').trim()
        if (s.length > 30) {
            val paren = s.indexOf('（')
            if (paren >= 4) s = s.substring(0, paren).trim()
        }
        return if (s.isEmpty()) "" else "・$s"
    }

    /** Landscape anniversary card geometry. Wide (the norm):
     *  stretched left under the clock across the empty space,
     *  x24..622, below the date/pinned notice and clear of the
     *  talk button (y398) and weekly strip (y370). Narrow:
     *  back to the center column while the precipitation panel
     *  occupies the space under the clock. All coordinates are
     *  on the 960x480 design canvas, so they scale with the
     *  screen like everything else.
     *
     *  layout20: the card's bottom edge aligns with the
     *  calendar card's bottom (panel y=362; y=334 while the
     *  info band compresses that card). The calendar card
     *  stays put; this card moved up into the empty space
     *  above it (wide top 216 -> 208, narrow 206 -> 196, the
     *  latter still 4px clear of the weather card's bottom
     *  at y=192), and while the band is up it shrinks from
     *  the bottom instead of sliding under the lifted weekly
     *  strip (top y=340). */
    private fun layoutLandscapeAnniv(wide: Boolean) {
        if (!annivLandscape || !::annivBlock.isInitialized) return
        if (annivWide == wide && annivBandApplied == landscapeCalBand) return
        annivWide = wide
        annivBandApplied = landscapeCalBand
        val blockLp = annivBlock.layoutParams as? FrameLayout.LayoutParams ?: return
        if (wide) {
            blockLp.leftMargin = 24; blockLp.topMargin = 208
            blockLp.width = 598
            blockLp.height = if (landscapeCalBand) 126 else 154
        } else {
            blockLp.leftMargin = 344; blockLp.topMargin = 196
            blockLp.width = 278
            blockLp.height = if (landscapeCalBand) 138 else 166
        }
        annivBlock.layoutParams = blockLp
        val headLp = annivHeading.layoutParams as? FrameLayout.LayoutParams ?: return
        headLp.leftMargin = if (wide) 14 else 12
        headLp.width = if (wide) 300 else 254
        annivHeading.layoutParams = headLp
        annivTextSizePx = if (wide) 16f else 15f
        annivItemGapPx = 10
        if (::annivScrollView.isInitialized) {
            val lp = annivScrollView.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                if (wide) {
                    lp.leftMargin = 14; lp.topMargin = 34
                    lp.width = 570
                    lp.height = if (landscapeCalBand) 86 else 114
                } else {
                    lp.leftMargin = 12; lp.topMargin = 34
                    lp.width = 254
                    lp.height = if (landscapeCalBand) 98 else 124
                }
                annivScrollView.layoutParams = lp
            }
            // Rebuild item views at the new width/text size.
            annivRenderKey = ""
            renderAnniversaries(EchoMuseRuntime.state.value)
        }
    }

    private fun makeAnnivLine(sizePx: Int): TextView =
        label("", sizePx).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            setHorizontallyScrolling(true)
            isSelected = true
            setTextColor(0xFFE8ECF7.toInt())
        }

    /** The block's heading, in the muted section-label colour
     *  the cards use (e.g. the calendar card's heading). Short
     *  enough never to need the marquee treatment. */
    private fun makeAnnivLabel(sizePx: Int): TextView =
        label(L10n.t("台灣歷史上的今天", "今日は何の日", "On this day"), sizePx).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            setTextColor(0xFFB4C1DF.toInt())
        }

    /** Scrollable anniversary body: all of today's items as
     *  wrapping lines in a vertical ScrollView. When everything
     *  fits, it sits still; when it overflows (long items or
     *  many of them), it steps item by item to the bottom,
     *  pauses, and returns to the top, so the full text can be
     *  read without a half-cut line ever resting at either
     *  edge (layout15: the old 1px-at-a-time crawl left the
     *  last line sliced at the bottom). */
    private fun makeAnnivScroll(): ScrollView {
        annivScrollContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        annivScrollView = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                annivScrollContent,
                FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
        }
        startAnnivAutoScroll()
        return annivScrollView
    }

    private fun startAnnivAutoScroll() {
        if (annivScrollLoopStarted) return
        annivScrollLoopStarted = true
        // Choreographer-driven crawl (layout17): layout16 moved
        // 1px every 60ms via postDelayed, which read as a
        // snap/step motion (~17fps, 1.5 device px per step on
        // the scaled landscape canvas). Now every display frame
        // advances a float offset by elapsed time, applied as
        // integer scroll + fractional translation, so the text
        // glides. Pauses at the top (~3s) and at the bottom
        // (~4.5s, last item fully visible thanks to the content
        // bottom padding), then returns to the top.
        val step = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val nowMs = frameTimeNanos / 1_000_000L
                if (::annivScrollView.isInitialized && ::annivBlock.isInitialized &&
                    annivBlock.visibility == View.VISIBLE
                ) {
                    val viewportH = annivScrollView.height
                    val contentH = annivScrollContent.height
                    if (viewportH > 0 && contentH > viewportH) {
                        val maxScroll = (contentH - viewportH).toFloat()
                        if (annivScrollOffsetPx > maxScroll) {
                            annivScrollOffsetPx = maxScroll
                        }
                        if (nowMs >= annivScrollPauseUntilMs) {
                            if (annivScrollAtBottom) {
                                annivScrollAtBottom = false
                                annivScrollOffsetPx = 0f
                                annivScrollPauseUntilMs = nowMs + 3_000L
                            } else if (annivLastFrameMs > 0L) {
                                val dtMs = (nowMs - annivLastFrameMs).coerceIn(0L, 50L)
                                annivScrollOffsetPx += 17f * dtMs / 1_000f
                                if (annivScrollOffsetPx >= maxScroll) {
                                    annivScrollOffsetPx = maxScroll
                                    annivScrollAtBottom = true
                                    annivScrollPauseUntilMs = nowMs + 4_500L
                                }
                            }
                        }
                        val intPart = annivScrollOffsetPx.toInt()
                        if (annivScrollView.scrollY != intPart) {
                            annivScrollView.scrollTo(0, intPart)
                        }
                        annivScrollContent.translationY =
                            -(annivScrollOffsetPx - intPart)
                    }
                }
                annivLastFrameMs = nowMs
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        Choreographer.getInstance().postFrameCallback(step)
    }

    /** Renders the anniversary block from the state: today's
     *  items only (a snapshot dated any other day renders as
     *  nothing, so yesterday's list can never linger past
     *  midnight), paged by [AnniversaryPolicy]. */
    private fun renderAnniversaries(st: EchoMuseUiState) {
        if (!::annivBlock.isInitialized) return
        val snap = st.anniversaries
        val items = if (snap.dateIso == LocalDate.now().toString()) snap.items else emptyList()
        if (items.isEmpty()) {
            annivRenderKey = ""
            annivBlock.visibility = View.GONE
            return
        }
        val key = snap.dateIso + "|" + items.hashCode() + "|" + annivTextSizePx
        if (key == annivRenderKey) {
            // layout22: a rebuilt block starts GONE; if the key
            // already matches, still make sure it is shown
            // instead of leaving the card missing.
            if (annivBlock.visibility != View.VISIBLE) {
                annivBlock.visibility = View.VISIBLE
            }
            return
        }
        annivRenderKey = key
        if (::annivScrollContent.isInitialized) {
            annivScrollContent.removeAllViews()
            items.forEach { item ->
                val line = label(annivDisplayText(item), annivTextSizePx.toInt()).apply {
                    gravity = Gravity.START or Gravity.TOP
                    includeFontPadding = false
                    setLineSpacing(0f, 1.05f)
                    setTextColor(0xFFE8ECF7.toInt())
                }
                annivScrollContent.addView(
                    line,
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        bottomMargin = annivItemGapPx
                    },
                )
            }
            // Bottom padding so the last item rests fully
            // visible with a gap under it at the bottom stop,
            // instead of flush against (or sliced by) the edge.
            annivScrollContent.setPadding(0, 0, 0, annivItemGapPx)
            annivScrollView.scrollTo(0, 0)
            annivScrollContent.translationY = 0f
            annivScrollOffsetPx = 0f
            annivScrollAtBottom = false
            annivScrollPauseUntilMs =
                SystemClock.uptimeMillis() + 3_000L // read the top first
        }
        annivBlock.visibility = View.VISIBLE
    }

    /** Page rotation for the anniversary block, driven by the
     *  1 s clock tick: the anchor is (re)started whenever the
     *  rendered day changes, and renderAnniversaries derives
     *  the current page from the elapsed time. */
    private fun tickAnniversaries() {
        if (!::annivBlock.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val snap = st.anniversaries
        val hasToday = snap.dateIso == LocalDate.now().toString() && snap.items.isNotEmpty()
        if (!hasToday) {
            annivPageStartedMs = 0L
            return
        }
        if (annivPageStartedMs == 0L) annivPageStartedMs = SystemClock.uptimeMillis()
        renderAnniversaries(st)
    }

    // Settings idle auto-return (see SettingsTimeout): the last
    // touch while the settings were up, and whether they were up
    // on the previous tick (opening them starts the clock).
    private var settingsLastTouchMs: Long = 0L
    private var settingsWasOpen: Boolean = false
    private var settingsDialogOpen: Boolean = false

    // Background slideshow surfaces/state (see tickSlideshow).
    private var slideSurfaces: List<SlideSurface> = emptyList()
    private var slideScrims: List<View> = emptyList()
    private var slideLakeViews: List<View> = emptyList()
    private var slidesActive: Boolean = false
    private var slideIndex: Int = 0
    private var slideLastSwitchMs: Long = 0L
    private var slideLoadedVersion: Int = -1
    private val slideRandom = java.util.Random()
    private lateinit var wakeSwitch: android.widget.Switch
    private lateinit var screenOffWakeSwitch: android.widget.Switch
    private lateinit var wakeEngineButtons: Map<jp.nuits.echomuse.service.WakeEngine, TextView>
    private lateinit var micOwnerButtons: Map<jp.nuits.echomuse.service.MicOwner, TextView>
    private lateinit var modeButtons: List<TextView>
    private lateinit var languageButtons: List<TextView>
    private var lastUiLang: L10n.Lang? = null
    private lateinit var sensitivityCaption: TextView
    private lateinit var sensitivityButtons: Map<WakeSensitivity, TextView>
    private var sensitivityDimmed = false
    private lateinit var sessionLimitButtons: Map<Int, TextView>
    private lateinit var captionScaleSlider: SeekBar
    private lateinit var captionScaleValue: TextView
    private lateinit var silenceTimeoutSlider: SeekBar
    private lateinit var silenceTimeoutValue: TextView
    private lateinit var frameLeadSlider: SeekBar
    private lateinit var frameLeadValue: TextView
    private lateinit var frameWidthSlider: SeekBar
    private lateinit var frameWidthValue: TextView
    private lateinit var frameColorButtons: Map<Int, TextView>
    private lateinit var kioskSwitch: android.widget.Switch
    private lateinit var detectionLogStatus: TextView
    private lateinit var boardSwitch: android.widget.Switch
    private lateinit var weeklyHeading: TextView
    private lateinit var regionPrefButton: TextView
    private lateinit var regionAreaButton: TextView
    private lateinit var regionCityButton: TextView
    private lateinit var callRemainingText: TextView
    private lateinit var calendarStatus: TextView
    private lateinit var calendarSourceButtons: Map<CalendarSource, TextView>
    private lateinit var photoQualityButtons: Map<PhotoQuality, TextView>
    private lateinit var photoQualityHint: TextView
    private lateinit var remotePhotoQualityButtons: Map<PhotoQuality, TextView>
    private lateinit var remotePhotoQualityHint: TextView
    private lateinit var remoteBurstCountSlider: SeekBar
    private lateinit var remoteBurstCountValue: TextView
    private lateinit var remoteBurstIntervalSlider: SeekBar
    private lateinit var remoteBurstIntervalValue: TextView
    private lateinit var burstPhotoQualityButtons: Map<PhotoQuality, TextView>
    private lateinit var burstPhotoQualityHint: TextView
    private lateinit var burstCountSlider: SeekBar
    private lateinit var burstCountValue: TextView
    private lateinit var burstIntervalSlider: SeekBar
    private lateinit var burstIntervalValue: TextView
    private lateinit var securityDelaySlider: SeekBar
    private lateinit var securityDelayValue: TextView
    private lateinit var photoReplySpeechSwitch: android.widget.Switch
    private lateinit var securityAlarmSwitch: android.widget.Switch
    private lateinit var securitySensitivitySlider: SeekBar
    private lateinit var securitySensitivityValue: TextView
    private lateinit var securityCooldownSlider: SeekBar
    private lateinit var securityCooldownValue: TextView
    private lateinit var securityDailyLimitSlider: SeekBar
    private lateinit var securityDailyLimitValue: TextView
    private lateinit var nightScheduleSwitch: android.widget.Switch
    private lateinit var nightStartButton: TextView
    private lateinit var nightEndButton: TextView
    private lateinit var calendarPermissionButton: TextView

    // v9 portrait (phone) standby: widget-style card stack. Only built
    // when the display is taller than wide; the Echo keeps the fixed
    // 960x480 layout and none of these views exist there.
    private var portraitMode = false
    private lateinit var heroCityText: TextView
    private lateinit var weatherCard: FrameLayout
    private lateinit var todayHeading: TextView
    private lateinit var todayIcon: WeatherIconView
    private lateinit var todayCondText: TextView
    private lateinit var todayTempMaxText: TextView
    private lateinit var todayTempMinText: TextView
    // Landscape standby today/tomorrow weather card (the today*
    // fields above are reused there; only one layout is built).
    private lateinit var tomorrowIcon: WeatherIconView
    private lateinit var tomorrowCondText: TextView
    private lateinit var tomorrowTempsText: TextView
    private lateinit var calendarCard: FrameLayout
    private lateinit var calendarRows: LinearLayout
    private lateinit var portraitCalTabToday: TextView
    private lateinit var portraitCalTabTomorrow: TextView
    private var lastCalendarKey: String? = null

    // Calendar card day tab (both layouts): 0 = today, 1 =
    // tomorrow. The selection is anchored to the date it was made
    // on; when the date rolls over the card falls back to today.
    private var calTabOffset = 0
    private var calTabAnchor: LocalDate? = null

    /** The day the calendar card's tabs currently select; resets
     *  the selection to today when the date has rolled over. */
    private fun calTabSelectedDate(today: LocalDate): LocalDate {
        if (calTabAnchor != today) {
            calTabAnchor = today
            calTabOffset = 0
        }
        return today.plusDays(calTabOffset.toLong())
    }

    private fun selectCalTab(offset: Int) {
        calTabOffset = offset
        calTabAnchor = LocalDate.now()
        lastCalendarKey = null
        lastLandscapeCalKey = null
        if (portraitMode) updateCalendarCard() else updateLandscapeCalendarCard()
    }

    /** Tab look: the selected day reads mint and bold on a faint
     *  mint pill; the other day stays dim. */
    private fun styleCalTab(tab: TextView, selected: Boolean, radiusPx: Float) {
        if (selected) {
            tab.setTextColor(mint)
            tab.setTypeface(tab.typeface, android.graphics.Typeface.BOLD)
            tab.background = roundedBg(0x2E3DD598, radiusPx, 0, 0)
        } else {
            tab.setTextColor(0xFF8A94AC.toInt())
            tab.setTypeface(tab.typeface, android.graphics.Typeface.NORMAL)
            tab.background = null
        }
    }

    // Charge-priority brightness cap (portrait only): while plugged
    // in, if the battery level is nevertheless falling, the window
    // brightness is capped so charging wins (the P803 MonitorKeeper
    // idea). The hub-side 40%/80% plug loop stays in charge of the
    // charge cycle itself; this only trades brightness for charge.
    private var lastBatterySampleMs = 0L
    private val batterySamples = ArrayDeque<Triple<Long, Int, Boolean>>()
    private var chargeCapActive = false
    private var lastChargeCapApplied: Boolean? = null

    private var userScrolledUp = false
    private var lastAutoScrollResetJob: Job? = null
    private var lastRenderedTranscript = ""

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_FMT_ZH = DateTimeFormatter.ofPattern("M月d日　EEEE", Locale.TAIWAN)
        private val DATE_FMT_JA = DateTimeFormatter.ofPattern("M月d日　EEEE", Locale.JAPANESE)
        private val DATE_FMT_EN = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)
        private const val REQ_PERMISSIONS = 2001
        private const val REQ_CALENDAR_PERMISSION = 2002
        private const val REQ_CAMERA_PERMISSION = 2003
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureScreenUnlockedAndAwake()

        EchoMuseRuntime.initialize(this)
        EchoMuseService.start(this)

        val dm = resources.displayMetrics
        portraitMode = dm.heightPixels > dm.widthPixels
        if (portraitMode) EchoMuseRuntime.setPhoneMode(true)

        buildLayout()
        applyImmersiveFullscreen()
        window.decorView.post { applyImmersiveFullscreen() }
        requestRuntimePermissionsIfNeeded()

        uiScope.launch {
            EchoMuseRuntime.state.collect { st ->
                // layout33: one bad render must not kill the
                // collector (or the process); log it with a
                // stack trace into the detection log so the
                // cause is visible on-device, then keep going.
                try {
                    // layout36: static labels are baked at build
                    // time, so a language switch rebuilds every
                    // container (same replace dance as rotation).
                    if (lastUiLang != null && lastUiLang != st.uiLang) {
                        rebuildLayouts()
                    }
                    lastUiLang = st.uiLang
                    renderState(st)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("EchoMuse", "renderState failed", e)
                    EchoMuseRuntime.recordCrash("render", e)
                }
            }
        }
        clockJob = uiScope.launch {
            while (isActive) {
              try {
                updateClockText()
                updateCallRemainingText()
                checkSettingsAutoReturn()
                tickSlideshow()
                tickAnniversaries()
                if (portraitMode) {
                    // No burn-in walk on the phone: the card stack
                    // reflows instead, and the panel is the user's
                    // own phone screen.
                    updateCalendarCard()
                    tickBatteryMonitor()
                } else {
                    walk.tick(standbyContainer.isShown && hasWindowFocus() && settingsOverlay.visibility != View.VISIBLE &&
                        webSetupOverlay.visibility != View.VISIBLE,
                        EchoMuseRuntime.state.value.nightDimEnabled)
                    // Timed events drop off the card as they end;
                    // the updater is key-guarded, so this is cheap.
                    updateLandscapeCalendarCard()
                }
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                Log.e("EchoMuse", "clock tick failed", e)
                EchoMuseRuntime.recordCrash("clock", e)
              }
                delay(1000L)
            }
        }
    }

    /** layout36: rebuild every container in place (language
     *  switch). Mirrors the rotation rebuild, minus the
     *  orientation change. */
    private fun rebuildLayouts() {
        if (!::rootFrame.isInitialized) return
        fun replace(old: View, build: () -> FrameLayout): FrameLayout {
            val index = rootFrame.indexOfChild(old)
            val wasVisible = old.visibility
            if (index >= 0) rootFrame.removeViewAt(index)
            val fresh = build()
            fresh.visibility = wasVisible
            if (index >= 0) {
                rootFrame.addView(
                    fresh, index,
                    FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT),
                )
            }
            return fresh
        }
        standbyContainer = replace(standbyContainer) {
            if (portraitMode) buildPortraitStandbyLayout() else buildStandbyLayout()
        }
        callContainer = replace(callContainer) { buildCallLayout() }
        setupContainer = replace(setupContainer) { buildSetupLayout() }
        settingsOverlay = replace(settingsOverlay) { buildSettingsOverlay() }
        webSetupOverlay = replace(webSetupOverlay) { buildWebSetupOverlay() }
        detectionLogOverlay = replace(detectionLogOverlay) { buildDetectionLogOverlay() }
        lastRenderedTranscript = ""
        lastWeeklyKey = null
        lastPrecipText = null
        bandSignature = null
        annivRenderKey = ""
        lastLandscapeCalKey = null
        lastCalendarKey = null
        slidesActive = false
        slideLoadedVersion = -1
        updateClockText()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        ensureScreenUnlockedAndAwake()
        applyImmersiveFullscreen()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveFullscreen()
        // configChanges keeps this activity alive on rotation, so
        // every orientation-specific layout (standby, call,
        // settings) is rebuilt for the new orientation; otherwise
        // a portrait-built standby stack overflows a landscape
        // panel (talk button off the right edge, weather cards
        // cut off at the bottom) and vice versa.
        if (!::rootFrame.isInitialized) return
        rootFrame.post {
            val dm = resources.displayMetrics
            val newPortrait = dm.heightPixels > dm.widthPixels
            if (newPortrait != portraitMode) {
                portraitMode = newPortrait
                EchoMuseRuntime.setPhoneMode(newPortrait)
                if (::walk.isInitialized) walk.stop()
                releaseClip()
                fun replace(old: View, build: () -> FrameLayout): FrameLayout {
                    val index = rootFrame.indexOfChild(old)
                    val wasVisible = old.visibility
                    if (index >= 0) rootFrame.removeViewAt(index)
                    val fresh = build()
                    fresh.visibility = wasVisible
                    if (index >= 0) {
                        rootFrame.addView(
                            fresh, index,
                            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT),
                        )
                    }
                    return fresh
                }
                standbyContainer = replace(standbyContainer) {
                    if (portraitMode) buildPortraitStandbyLayout() else buildStandbyLayout()
                }
                callContainer = replace(callContainer) { buildCallLayout() }
                setupContainer = replace(setupContainer) { buildSetupLayout() }
                settingsOverlay = replace(settingsOverlay) { buildSettingsOverlay() }
                webSetupOverlay = replace(webSetupOverlay) { buildWebSetupOverlay() }
                detectionLogOverlay = replace(detectionLogOverlay) { buildDetectionLogOverlay() }
                lastRenderedTranscript = ""
                // Fresh views start empty/hidden, but the board
                // renderers are key-guarded: without clearing the
                // keys, weekly weather / precip / info band /
                // anniversaries / calendar never repaint after a
                // rotation round-trip.
                lastWeeklyKey = null
                lastPrecipText = null
                bandSignature = null
                annivRenderKey = ""
                lastLandscapeCalKey = null
                lastCalendarKey = null
                // Slideshow surfaces are rebuilt empty/hidden;
                // without resetting, tickSlideshow sees the same
                // version and never re-shows the photo (with one
                // photo or a pin, landscape stayed on the lake
                // forever after rotating from portrait).
                slidesActive = false
                slideLoadedVersion = -1
                updateClockText()
                renderState(EchoMuseRuntime.state.value)
                // layout27: the rebuilt caption column is not
                // laid out yet at this point, so a camera
                // preview left open across the rotation would
                // be positioned from stale/zero coordinates.
                // Re-render once layout settles; the overlay's
                // orientation guard makes it re-size/re-place.
                rootFrame.post {
                    cameraOverlayPortrait = null
                    renderState(EchoMuseRuntime.state.value)
                }
            } else if (::callContainer.isInitialized) {
                val index = rootFrame.indexOfChild(callContainer)
                if (index >= 0) {
                    val wasVisible = callContainer.visibility
                    rootFrame.removeViewAt(index)
                    callContainer = buildCallLayout()
                    callContainer.visibility = wasVisible
                    rootFrame.addView(callContainer, index, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    lastRenderedTranscript = ""
                    renderState(EchoMuseRuntime.state.value)
                }
            }
        }
    }

    private fun ensureScreenUnlockedAndAwake() {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Belt and braces against the phone's screensaver /
        // display sleep kicking in during standby: the view-level
        // keepScreenOn as well as the window flag. Night dim is
        // separate (brightness only, see renderState).
        window.decorView.keepScreenOn = true
    }

    override fun onResume() {
        super.onResume()
        // Re-assert keep-screen-on every time we come back to
        // the foreground, so standby never falls into the
        // system screensaver / display sleep while charging.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.keepScreenOn = true
        // Stronger than the window flag alone (the phone's
        // screensaver still kicked in on the real device):
        // hold a screen wake lock while in the foreground.
        // Released in onPause; night dim only lowers
        // brightness and is unaffected.
        if (screenWakeLock?.isHeld != true) {
            @Suppress("DEPRECATION")
            screenWakeLock = getSystemService(PowerManager::class.java)
                ?.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ON_AFTER_RELEASE,
                    "kioskmuse:standby",
                )?.apply { setReferenceCounted(false); acquire() }
        }
        resumed = true
        if (portraitMode) EchoMuseRuntime.setAppForeground(true)
        renderState(EchoMuseRuntime.state.value)
        applyImmersiveFullscreen()
        EchoMuseRuntime.refreshPermissions()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::detectionLogOverlay.isInitialized && detectionLogOverlay.visibility == View.VISIBLE) {
            detectionLogOverlay.visibility = View.GONE
            return
        }
        if (::webSetupOverlay.isInitialized && webSetupOverlay.visibility == View.VISIBLE) {
            EchoMuseRuntime.stopWebSetup()
            webSetupOverlay.visibility = View.GONE
            return
        }
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
            settingsOverlay.visibility = View.GONE
            return
        }
        val st = EchoMuseRuntime.state.value
        when (st.effectiveStage) {
            ScreenStage.CALL -> {
                EchoMuseRuntime.hangupCall("back_button")
                return
            }
            ScreenStage.SETUP -> {
                if (st.setupOverrideStep != null && st.hasSdkToken && st.isPaired) {
                    EchoMuseRuntime.openSetupStep(null)
                    return
                }
            }
            ScreenStage.STANDBY -> {
                // Resident smart-display screen: ignore stray Back gestures so the UI stays visible.
                return
            }
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        if (screenWakeLock?.isHeld == true) screenWakeLock?.release()
        resumed = false
        // Phone mode: wake-word detection pauses while the activity
        // is not in the foreground. On the Echo (landscape) the
        // resident activity does not pause in normal operation.
        if (portraitMode) EchoMuseRuntime.setAppForeground(false)
        super.onPause()
        walk.stop()
        releaseClip()
    }

    override fun onDestroy() {
        releaseClip()
        EchoMuseRuntime.attachVideoSurface(null)
        callLiveSurface?.release()
        callLiveSurface = null
        clockJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        window.insetsController?.let { ctrl ->
            ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val needed = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        } else {
            EchoMuseRuntime.refreshPermissions()
        }
    }

    /** Asks for READ_CALENDAR from the settings calendar row
     *  (source selection / permission button). Never called at
     *  startup: the dialog only appears on the user's tap. */
    private fun requestCalendarPermissionIfNeeded() {
        if (checkSelfPermission(Manifest.permission.READ_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.READ_CALENDAR),
                REQ_CALENDAR_PERMISSION,
            )
        } else {
            EchoMuseRuntime.refreshPermissions()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA_PERMISSION) {
            // layout25: the toggle only turns on once CAMERA is
            // granted; a denial leaves it off.
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            if (granted) EchoMuseRuntime.setCameraEnabled(true)
        }
        EchoMuseRuntime.refreshPermissions()
    }

    /** layout25: top-right camera toggle tap. Turning on asks
     *  for CAMERA first (never at startup); turning off is
     *  immediate and closes any preview. */
    private fun onCameraToggleTap() {
        if (EchoMuseRuntime.state.value.cameraEnabled) {
            EchoMuseRuntime.setCameraEnabled(false)
        } else if (checkSelfPermission(Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            EchoMuseRuntime.setCameraEnabled(true)
        } else {
            requestPermissions(
                arrayOf(Manifest.permission.CAMERA),
                REQ_CAMERA_PERMISSION,
            )
        }
    }

    /** layout27: camera toggle as a circular icon button,
     *  same size/style as the mic / night / settings buttons
     *  it now sits with at the top-right (was a top-left
     *  ON/OFF pill in layout25/26, which pushed the portrait
     *  title and crowded the landscape clock). State reads
     *  from the icon (camera vs camera-off) plus the red
     *  background when on; see renderCameraToggle. */
    private fun buildCameraToggle(
        iconPx: Int,
        radiusPx: Float,
        onTap: () -> Unit = {},
    ): FrameLayout {
        val btn = centeredIconButton(
            R.drawable.ic_camera_off, L10n.t("鏡頭 OFF", "カメラOFF", "Camera OFF"), iconPx, radiusPx,
        ) {
            onCameraToggleTap()
            onTap()
        }
        cameraToggleBtn = btn
        cameraToggleIcon = btn.getChildAt(0) as ImageView
        btn.tag = null
        return btn
    }

    private fun renderCameraToggle(st: EchoMuseUiState) {
        val btn = cameraToggleBtn ?: return
        if (btn.tag == st.cameraEnabled) return
        btn.tag = st.cameraEnabled
        btn.contentDescription = if (st.cameraEnabled) L10n.t("鏡頭 ON", "カメラON", "Camera ON") else L10n.t("鏡頭 OFF", "カメラOFF", "Camera OFF")
        btn.background = roundedBg(
            if (st.cameraEnabled) 0xCC7A1F2B.toInt() else 0x730A1536,
            999f,
            if (st.cameraEnabled) 0xFFFF949A.toInt() else 0x59FFFFFF,
            1,
        )
        cameraToggleIcon?.setImageResource(
            if (st.cameraEnabled) R.drawable.ic_camera else R.drawable.ic_camera_off
        )
        cameraToggleIcon?.setColorFilter(
            if (st.cameraEnabled) 0xFFFF949A.toInt() else 0xFFB4C1DF.toInt()
        )
    }

    /** layout28: security-mode shield button, same circular
     *  icon button as the camera toggle it sits beside.
     *  Tapping starts/stops the watch (the runtime refuses
     *  with an on-screen note while the camera toggle is
     *  off). Red while active; see renderSecurityToggle. */
    private fun buildSecurityToggle(
        iconPx: Int,
        radiusPx: Float,
        onTap: () -> Unit = {},
    ): FrameLayout {
        val btn = centeredIconButton(
            R.drawable.ic_shield, L10n.t("防盜模式 OFF", "防犯モードOFF", "Security OFF"), iconPx, radiusPx,
        ) {
            EchoMuseRuntime.toggleSecurityMode()
            onTap()
        }
        securityToggleBtn = btn
        securityToggleIcon = btn.getChildAt(0) as ImageView
        btn.tag = null
        return btn
    }

    private fun renderSecurityToggle(st: EchoMuseUiState) {
        val btn = securityToggleBtn ?: return
        if (btn.tag == st.securityActive) return
        btn.tag = st.securityActive
        btn.contentDescription =
            if (st.securityActive) L10n.t("防盜模式 ON", "防犯モードON", "Security ON") else L10n.t("防盜模式 OFF", "防犯モードOFF", "Security OFF")
        btn.background = roundedBg(
            if (st.securityActive) 0xCC7A1F2B.toInt() else 0x730A1536,
            999f,
            if (st.securityActive) 0xFFFF949A.toInt() else 0x59FFFFFF,
            1,
        )
        securityToggleIcon?.setColorFilter(
            if (st.securityActive) 0xFFFF949A.toInt() else 0xFFB4C1DF.toInt()
        )
    }

    private fun buildLayout() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF11172E.toInt())
        }

        standbyContainer = if (portraitMode) buildPortraitStandbyLayout() else buildStandbyLayout()
        callContainer = buildCallLayout()
        setupContainer = buildSetupLayout()
        settingsOverlay = buildSettingsOverlay()
        webSetupOverlay = buildWebSetupOverlay()
        detectionLogOverlay = buildDetectionLogOverlay()

        perimeterView = PerimeterFrameView(this)
        dimScrimView = View(this).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
            isClickable = false
        }

        rootFrame.addView(standbyContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(callContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(setupContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(settingsOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(webSetupOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(detectionLogOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(perimeterView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(dimScrimView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // layout25: camera preview overlay (stage 1) + status
        // banner, root-level so they ride over standby and the
        // call screen. Hidden unless the runtime asks.
        cameraPreviewView = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(
                    surface: SurfaceTexture,
                    width: Int,
                    height: Int,
                ) {
                    CameraController.bindPreviewSurface(surface)
                }
                override fun onSurfaceTextureSizeChanged(
                    surface: SurfaceTexture,
                    width: Int,
                    height: Int,
                ) = Unit
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    CameraController.unbindPreviewSurface()
                    return true
                }
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
            }
        }
        cameraOverlay = FrameLayout(this).apply {
            background = roundedBg(0xE60A1536.toInt(), 24f, 0xFFFF949A.toInt(), 2)
            visibility = View.GONE
            addView(
                cameraPreviewView,
                FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
                    leftMargin = 10; topMargin = 10; rightMargin = 10; bottomMargin = 44
                },
            )
            addView(
                label(L10n.t("● 鏡頭使用中", "● カメラ使用中", "● Camera in use"), 17, true).apply {
                    setTextColor(0xFFFF949A.toInt())
                    gravity = Gravity.CENTER
                },
                FrameLayout.LayoutParams(MATCH_PARENT, 40).apply {
                    gravity = Gravity.BOTTOM
                },
            )
        }
        rootFrame.addView(
            cameraOverlay,
            FrameLayout.LayoutParams(360, 300).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = 16
                rightMargin = 16
            },
        )
        cameraBanner = label("", 19, true).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = roundedBg(0xD90A1536.toInt(), 999f, 0x59FFFFFF, 1)
            setPadding(28, 10, 28, 10)
            visibility = View.GONE
        }
        rootFrame.addView(
            cameraBanner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = 14
            },
        )

        setContentView(rootFrame)
        updateClockText()
    }

    private val mint = 0xFF9AF4E3.toInt()
    private val ink = 0xFF072E36.toInt()

    private fun label(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun TextView.icon(id: Int, size: Int, color: Int = Color.WHITE) {
        val image = getDrawable(id)!!.mutate()
        image.setTint(color)
        image.setBounds(0, 0, size, size)
        compoundDrawablePadding = 10
        setCompoundDrawables(image, null, null, null)
    }

    // Pixel coordinates match the fixed 960 x 480 Echo Show panel.
    private fun FrameLayout.place(view: View, x: Int, y: Int, w: Int, h: Int) {
        addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
    }

    private fun roundButton(id: Int, description: String, action: () -> Unit) = label("", 1).apply {
        background = roundedBg(0x12FFFFFF, 27f, 0x2BFFFFFF, 1)
        icon(id, 26)
        setPadding(14, 0, 14, 0)
        contentDescription = description
        setOnClickListener { action() }
    }

    // Round icon button whose glyph is truly centered: an ImageView
    // centered inside a FrameLayout. A compound drawable on an
    // otherwise empty TextView is drawn at the left edge instead of
    // the center (measured on the phone: the glyph sat ~25-35px left
    // of the circle center), so the portrait header buttons and the
    // portrait settings close button use this instead of roundButton.
    private fun centeredIconButton(
        id: Int,
        desc: String,
        iconPx: Int,
        radiusPx: Float,
        action: () -> Unit,
    ): FrameLayout {
        val btn = FrameLayout(this).apply {
            background = roundedBg(0x730A1536, radiusPx, 0x59FFFFFF, 1)
            contentDescription = desc
            isClickable = true
            setOnClickListener { action() }
        }
        val iv = ImageView(this).apply { setImageResource(id) }
        btn.addView(iv, FrameLayout.LayoutParams(iconPx, iconPx).apply { gravity = Gravity.CENTER })
        return btn
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            walk.touch(true)
            // Any touch while the settings are up restarts the
            // idle auto-return clock.
            if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
                settingsLastTouchMs = System.currentTimeMillis()
            }
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            walk.touch(false)
        }
        return handled
    }

    // layout21: show/hide the landscape standby icon buttons with
    // a short fade. INVISIBLE (not GONE) keeps their fixed places
    // and, importantly, makes them untouchable while hidden, so a
    // tap where a button would be just toggles them back on.
    private fun setLandscapeIconsShown(shown: Boolean) {
        landscapeIconsShown = shown
        for (btn in landscapeIconBtns) {
            btn.animate().cancel()
            if (shown) {
                btn.visibility = View.VISIBLE
                btn.animate().alpha(1f).setDuration(180).start()
            } else {
                btn.animate().alpha(0f).setDuration(180)
                    .withEndAction {
                        if (!landscapeIconsShown) btn.visibility = View.INVISIBLE
                    }
                    .start()
            }
        }
        if (shown) scheduleLandscapeIconsAutoHide()
        else landscapeIconBtns.firstOrNull()
            ?.removeCallbacks(landscapeIconsAutoHide)
    }

    private fun scheduleLandscapeIconsAutoHide() {
        val anchor = landscapeIconBtns.firstOrNull() ?: return
        anchor.removeCallbacks(landscapeIconsAutoHide)
        anchor.postDelayed(landscapeIconsAutoHide, 5_000L)
    }

    private fun buildStandbyLayout(): FrameLayout {
        // The standby design canvas is the Echo's fixed 960x480.
        // On a phone in landscape (e.g. 1520x720) it is scaled to
        // fit and centered, like the call canvas; unscaled, the
        // elements sat at raw 960x480 coordinates and the weather
        // panel / talk button fell off the visible area.
        val outer = FrameLayout(this).apply {
            setBackgroundColor(0xFF11172E.toInt())
        }
        // Responsive: the 960x480 design canvas is scaled by
        // min(w/960, h/480) and centered (below), so every
        // element keeps its proportion of the screen at any
        // resolution/aspect -- nothing clips or overlaps, the
        // layout just letterboxes. A full-bleed copy of the
        // background fills those letterbox margins so other
        // aspect ratios still look intentional.
        val outerBg = ImageView(this).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        outer.addView(outerBg, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Full-bleed slideshow surface for the letterbox
        // margins: in landscape the default art covers the
        // whole screen, so the custom photo does too (layout17).
        val outerSlideBack = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        val outerSlideFront = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        val outerSlideFade = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            visibility = View.GONE
        }
        val outerSlideScrim = View(this).apply {
            setBackgroundColor(SlideshowPolicy.SCRIM_COLOR)
            visibility = View.GONE
        }
        outer.addView(outerSlideBack, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        outer.addView(outerSlideFront, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        outer.addView(outerSlideFade, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        outer.addView(outerSlideScrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val canvas = FrameLayout(this)
        outer.addView(canvas, FrameLayout.LayoutParams(960, 480))
        canvas.pivotX = 0f
        canvas.pivotY = 0f
        outer.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val w = r - l
            val h = b - t
            if (w > 0 && h > 0) {
                val scale = minOf(w / 960f, h / 480f)
                canvas.scaleX = scale
                canvas.scaleY = scale
                canvas.translationX = (w - 960f * scale) / 2f
                canvas.translationY = (h - 480f * scale) / 2f
            }
        }
        canvas.apply {
        // Background slideshow layer: photo pair + black fade
        // view + readability scrim, all under everything else
        // and hidden while no photo is stored (the lake shows
        // exactly as before). The scrim sits above the photos
        // and below the panel, so the clock and cards stay
        // readable over any photo.
        val slideBack = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        canvas.place(slideBack, 0, 0, 960, 480)
        val slideFront = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        canvas.place(slideFront, 0, 0, 960, 480)
        val slideFade = View(context).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            visibility = View.GONE
        }
        canvas.place(slideFade, 0, 0, 960, 480)
        val slideScrim = View(context).apply {
            setBackgroundColor(SlideshowPolicy.SCRIM_COLOR)
            visibility = View.GONE
        }
        canvas.place(slideScrim, 0, 0, 960, 480)
        slideSurfaces = listOf(
            SlideSurface(slideBack, slideFront, slideFade),
            SlideSurface(outerSlideBack, outerSlideFront, outerSlideFade),
        )
        slideScrims = listOf(slideScrim, outerSlideScrim)
        val lake = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.FIT_XY
            translationX = 55f
        }
        canvas.place(lake, -67, -34, 1094, 548)
        slideLakeViews = listOf(lake, outerBg)
        val shade = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x000A1536, 0x9E0A1536.toInt(), 0xBB0B1639.toInt()))
            alpha = 0f
        }
        canvas.place(shade, 240, 0, 720, 480)
        val panel = FrameLayout(context).apply { clipChildren = false }
        canvas.addView(panel, MATCH_PARENT, MATCH_PARENT)
        // No brand bar in landscape: just the mic / night /
        // settings icons overlaid at the top-right of the
        // background art, all the same circular button.
        // layout27: camera toggle joins the top-right icon
        // group as its leftmost button (same 54x54 circle,
        // same 12px gaps; the existing three keep their
        // places). It shares the group's tap-to-show/hide
        // behaviour below.
        // layout28: security shield joins the group left of
        // the camera toggle (same 54x54 circle, same gaps).
        val secToggle = buildSecurityToggle(26, 27f) {
            scheduleLandscapeIconsAutoHide()
        }
        panel.place(secToggle, 618, 24, 54, 54)
        val camToggle = buildCameraToggle(26, 27f) {
            scheduleLandscapeIconsAutoHide()
        }
        panel.place(camToggle, 684, 24, 54, 54)
        val micBtn = centeredIconButton(R.drawable.ic_mic, L10n.t("麥克風 ON", "マイクON", "Mic ON"), 26, 27f) {
            EchoMuseRuntime.toggleSoftwareMicMuted()
            scheduleLandscapeIconsAutoHide()
        }
        micIcon = micBtn.getChildAt(0) as ImageView
        micState = micBtn
        panel.place(micState, 750, 24, 54, 54)
        val nightBtn = centeredIconButton(R.drawable.ic_moon, L10n.t("夜間模式", "夜間モード", "Night mode"), 26, 27f) {
            EchoMuseRuntime.toggleNightDim()
            scheduleLandscapeIconsAutoHide()
        }
        nightIcon = nightBtn.getChildAt(0) as ImageView
        standbyNightBtn = nightBtn
        panel.place(standbyNightBtn, 816, 24, 54, 54)
        val gear = centeredIconButton(R.drawable.ic_gear, L10n.t("設定", "設定", "Settings"), 26, 27f) {
            walk.stop()
            renderSettings(EchoMuseRuntime.state.value)
            settingsOverlay.visibility = View.VISIBLE
        }
        panel.place(gear, 882, 24, 54, 54)
        val clock = FrameLayout(context).apply {
            clipChildren = false
            clockTextView = label("", 100).apply {
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                letterSpacing = -0.04f
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            place(clockTextView, 0, 0, 330, 118)
            dateTextView = label("", 25).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
            place(dateTextView, 4, 118, 330, 38)
            pinnedNoticeView = label("", 17).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
            place(pinnedNoticeView, 4, 158, 330, 32)
            // v7: "next 2 hours" precipitation panel, between the clock
            // block and the talk button. A child of the clock group so it
            // follows the burn-in walk swap.
            precipPanel = FrameLayout(context).apply {
                background = roundedBg(0x730A1536, 16f)
                visibility = View.GONE
                addView(label(L10n.t("未來 2 小時", "これから2時間", "Next 2 hours"), 15, true).apply {
                    setTextColor(0xFF7DE8D4.toInt())
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }, FrameLayout.LayoutParams(298, 20).apply { leftMargin = 16; topMargin = 7 })
                precipTextView = label("", 22).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }
                addView(precipTextView, FrameLayout.LayoutParams(298, 32).apply { leftMargin = 16; topMargin = 27 })
            }
            place(precipPanel, 0, 206, 330, 70)
            // "What day is today": a heading plus three item
            // lines in the open space to the right of the date
            // line. The block starts at x=276: measured on the
            // real screen, the clock digits' ink ends at x=257
            // (tabular figures, so every HH:MM is the same width)
            // and the old x=240 start tucked the heading into
            // the digits' bottom-right corner. x=276 leaves a
            // clear gap from the digits and from the date text
            // (ends around x=220); the block runs to x=460,
            // clear of the calendar card at panel x=500;
            // vertically it ends at y=210, just above the
            // precipitation panel at y=214. A child of the clock
            // group, so the burn-in walk carries it with the
            // clock. Hidden until anniversary data arrives.
            // (annivBlock itself is built on the panel's center
            // column below, not in the clock group.)
        }
        clockGroup = clock
        panel.place(clock, 24, 24, 330, 290)
        clock.pivotY = 82f
        clock.pivotX = 172f

        // Center column (layout5, 960x480 canvas = 1520x720 at
        // 1.5x): today/tomorrow weather card on top, "what day
        // is today" below it, both 244 wide so text wraps
        // instead of marquee-clipping at the right edge.
        weatherCard = FrameLayout(context).apply {
            background = roundedBg(0x730A1536, 16f)
            visibility = View.GONE
        }
        todayHeading = label("", 19, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
        }
        weatherCard.place(todayHeading, 14, 6, 250, 26)
        todayIcon = WeatherIconView(context)
        weatherCard.place(todayIcon, 14, 40, 46, 46)
        todayCondText = label("", 22, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            includeFontPadding = true
        }
        weatherCard.place(todayCondText, 68, 36, 196, 30)
        todayTempMaxText = label("", 18).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            includeFontPadding = true
        }
        weatherCard.place(todayTempMaxText, 68, 66, 196, 26)
        val weatherDivider = View(context).apply { setBackgroundColor(0x21FFFFFF) }
        weatherCard.place(weatherDivider, 14, 98, 250, 2)
        val tomorrowLabel = label(L10n.t("明天", "明日", "Tomorrow"), 17, true).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        weatherCard.place(tomorrowLabel, 14, 108, 42, 28)
        tomorrowIcon = WeatherIconView(context)
        weatherCard.place(tomorrowIcon, 58, 106, 34, 34)
        tomorrowCondText = label("", 18).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            includeFontPadding = true
        }
        weatherCard.place(tomorrowCondText, 100, 104, 164, 26)
        tomorrowTempsText = label("", 16).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            includeFontPadding = true
        }
        weatherCard.place(tomorrowTempsText, 100, 130, 164, 24)
        panel.place(weatherCard, 344, 24, 278, 168)
        annivBlock = FrameLayout(context).apply {
            background = roundedBg(0x590A1536, 16f)
            visibility = View.GONE
            clipChildren = true
        }
        annivHeading = makeAnnivLabel(15)
        annivBlock.place(annivHeading, 14, 8, 300, 22)
        annivLines = emptyList()
        annivTextSizePx = 16f
        annivItemGapPx = 10
        annivBlock.place(makeAnnivScroll(), 14, 34, 570, 114)
        // Wide by default: stretched left under the clock.
        // layoutLandscapeAnniv narrows it to the center column
        // while the precipitation panel is showing there.
        annivLandscape = true
        annivWide = null
        panel.place(annivBlock, 24, 208, 598, 154)
        layoutLandscapeAnniv(wide = true)
        val portrait = FrameLayout(context).apply {
            clipChildren = false
        }
        standbyPortrait = portrait
        panel.place(portrait, 640, 24, 320, 340)
        // The faint disc behind the avatar. It used to be the
        // portrait group's own background, which could not follow
        // when the calendar card shrinks the avatar (v9.2.1 bug:
        // the disc stayed full-size and centered while the avatar
        // moved up-left). As a child view it is resized and moved
        // together with the rim/card in applyLandscapeCalendarLayout.
        val halo = View(context).apply { background = roundedBg(0x17FFFFFF, 153f) }
        standbyAvatarHalo = halo
        portrait.place(halo, 7, 15, 306, 306)
        val rim = View(context).apply { background = roundedBg(0x75FFFFFF, 145f) }
        standbyAvatarRim = rim
        portrait.place(rim, 15, 23, 289, 289)
        standbyPrimaryCard = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    kotlin.math.hypot(event.x - width / 2f, event.y - height / 2f) > width / 2f) return false
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            background = roundedBg(Color.WHITE, 141f)
            outlineProvider = roundedOutline(141f)
            clipToOutline = true
            contentDescription = L10n.t("與 Muse 說話", "Muse と話す", "Talk to Muse")
        }
        portrait.place(standbyPrimaryCard, 19, 27, 282, 282)
        standbyAvatarImage = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        standbyPrimaryCard.place(standbyAvatarImage, 12, 26, 258, 258)
        standbyAvatarVideo = avatarVideo()
        standbyPrimaryCard.place(standbyAvatarVideo, 12, 26, 258, 258)
        // Weekly forecast panel under the (smaller) avatar. A child
        // of the portrait group so it follows the burn-in walk swap.
        // The heading names the selected region's area and temperature
        // point; it is set from the state in renderBoard.
        weeklyPanel = FrameLayout(context).apply {
            background = roundedBg(0x730A1536, 16f)
            visibility = View.GONE
            weeklyHeading = label("", 13).apply {
                setTextColor(0xFFB4C1DF.toInt())
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            addView(weeklyHeading, FrameLayout.LayoutParams(560, 18).apply { leftMargin = 12; topMargin = 2 })
        }
        weeklyColumns = (0 until 7).map { i ->
            val col = FrameLayout(context)
            val dateTv = label("", 16, true).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            col.place(dateTv, 0, 0, 46, 20)
            val weekdayTv = label("", 15).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            col.place(weekdayTv, 48, 0, 34, 20)
            val iconView = WeatherIconView(context)
            col.place(iconView, 26, 21, 30, 28)
            val tempsTv = label("", 16)
            col.place(tempsTv, 0, 51, 82, 20)
            weeklyPanel.place(col, 8 + i * 82, 22, 82, 72)
            WeeklyColumn(col, dateTv, weekdayTv, iconView, tempsTv)
        }
        // Bottom strip across center+right, clear of the talk
        // button (left) and the destination plate (above it).
        panel.place(weeklyPanel, 344, 370, 596, 102)
        // Calendar card between the avatar and the weekly panel.
        // A child of the portrait group, so the burn-in walk
        // carries it together with the avatar. Hidden (and the
        // avatar at full size, exactly as layout13) until a feed
        // state worth showing arrives;
        // updateLandscapeCalendarCard owns its geometry: shown,
        // the avatar shrinks to a 168px disc and this card takes
        // the freed space under it (see
        // applyLandscapeCalendarLayout for the coordinates).
        landscapeCalCard = FrameLayout(context).apply {
            background = roundedBg(0xF21A2138.toInt(), 18f, 0xFF343E5C.toInt(), 2)
            clipChildren = true
            visibility = View.GONE
            val calTitle = label(L10n.t("行程", "予定", "Schedule"), 15).apply {
                setTextColor(0xFFB4C1DF.toInt())
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            place(calTitle, 16, 6, 120, 22)
            // Day tabs at the right of the title: the card shows
            // one day at a time (today by default).
            landscapeCalTabToday = label(L10n.t("今天", "今日", "Today"), 15).apply {
                gravity = Gravity.CENTER
                setOnClickListener { selectCalTab(0) }
            }
            place(landscapeCalTabToday, 150, 6, 68, 22)
            landscapeCalTabTomorrow = label(L10n.t("明天", "明日", "Tomorrow"), 15).apply {
                gravity = Gravity.CENTER
                setOnClickListener { selectCalTab(1) }
            }
            place(landscapeCalTabTomorrow, 222, 6, 68, 22)
            landscapeCalViewport = FrameLayout(context).apply { clipChildren = true }
            addView(
                landscapeCalViewport,
                // 54 = exactly two 27px rows (see
                // applyLandscapeCalendarLayout).
                FrameLayout.LayoutParams(268, 54).apply { leftMargin = 16; topMargin = 34 },
            )
            landscapeCalRows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            landscapeCalViewport.addView(
                landscapeCalRows,
                FrameLayout.LayoutParams(268, WRAP_CONTENT),
            )
            // Overflow hint: a bottom fade inside the viewport.
            // It stays hidden unless the rows overflow (see the
            // scroll job). No scrollbar thumb (layout19): the
            // seamless loop already shows there is more.
            landscapeCalFade = View(context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x001A2138, 0xF21A2138.toInt()),
                )
                visibility = View.GONE
            }
            addView(
                landscapeCalFade,
                FrameLayout.LayoutParams(268, 22).apply { leftMargin = 16; topMargin = 68 },
            )
        }
        portrait.place(landscapeCalCard, 0, 244, 300, 94)
        // Destination chat nameplate: a small pill straddling the
        // avatar disc's bottom edge, so which chat voice calls
        // land in reads at a glance. A child of the portrait
        // group (added last, so it draws on top), it follows the
        // burn-in walk with the avatar; the calendar-shrink
        // layout re-straddles it on the smaller disc.
        destPlateCenterX = 160
        destPlateBottomY = 323
        destPlateHeight = 30
        destPlatePadH = 14
        destPlateMinW = 110
        destPlateMaxW = 330
        destLabelView = makeDestPlate(15, 15f)
        portrait.addView(destLabelView, FrameLayout.LayoutParams(110, 30))
        layoutDestPlate()
        standbyPrimaryTitle = label("", 25, true).apply {
            setTextColor(ink)
            setPadding(48, 0, 48, 0)
        }
        standbyPrimaryCard.addView(standbyPrimaryTitle, MATCH_PARENT, MATCH_PARENT)
        talkTextPx = 22
        talk = label("", 22, true).apply {
            // layout23: white text on the frosted pill (the dark
            // ink was hard to read on the real device).
            setTextColor(Color.WHITE)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            // Longer states (L10n.t("マイクアイコンをタップでON", "マイクアイコンをタップでON", "Tap the mic icon to turn on")) are
            // shrunk to fit the 300-wide pill in renderStandby,
            // which measures the text and scales the size down
            // (autosize here was undone by renderStandby's
            // setTextSize call, so the label ellipsized instead).
            setOnClickListener { standbyPrimaryCard.performClick() }
        }
        panel.place(talk, 24, 398, 300, 58)
        secToggle.bringToFront()
        camToggle.bringToFront()
        micState.bringToFront()
        standbyNightBtn.bringToFront()
        gear.bringToFront()
        // layout21: the icon buttons start hidden; tapping
        // an empty part of the standby screen toggles them. The
        // click listener sits on the outermost frame, so it only
        // fires when no child consumed the tap -- the talk
        // button, avatar disc, calendar day tabs and the buttons
        // themselves keep their own actions, and while the
        // settings overlay is up it covers this frame entirely.
        // The buttons stay in front of the (now larger) avatar
        // when shown, per bringToFront above.
        landscapeIconBtns = listOf(secToggle, camToggle, micState, standbyNightBtn, gear)
        landscapeIconsShown = false
        for (btn in landscapeIconBtns) {
            btn.alpha = 0f
            btn.visibility = View.INVISIBLE
        }
        outer.setOnClickListener {
            setLandscapeIconsShown(!landscapeIconsShown)
        }
        // layout24: no side-swap walk in landscape (see
        // StandbyMotion.swapEnabled); the +-4px drift stays.
        walk = StandbyMotion(panel, lake, shade, portrait, clock, talk, listOf(gear, standbyNightBtn, micState, camToggle, secToggle), swapEnabled = false)
        // Bottom info band (weather advisories/warnings marquee),
        // fixed outside the moving panel. Hidden unless there is info.
        infoBand = InfoBandView(context)
        canvas.place(infoBand, 0, 444, 960, 36)
        }
        return outer
    }

    // ---- v9 portrait (phone) standby layout ----
    // Widget-style vertical stack of cards, built only when the
    // display is taller than wide. Cards insert/remove themselves
    // and everything below shifts (LinearLayout), so no band-offset
    // juggling like the fixed landscape layout needs. The shared
    // render code drives the same fields (clock, avatar, talk,
    // precip panel, weekly columns, warning band) in both layouts.
    // Sizes follow the approved mock at a 1080px-wide reference and
    // scale with the actual width.
    private fun buildPortraitStandbyLayout(): FrameLayout {
        val dm = resources.displayMetrics
        val u = dm.widthPixels / 1080f
        fun px(v: Int): Int = (v * u).toInt()
        val cardBg = 0xE61B2342.toInt()
        val root = FrameLayout(this)
        // Custom wallpaper lives only inside the hero card
        // (added below), the same range as the default lake
        // art; everything else keeps the plain dark
        // background (layout17, owner request).
        val stack = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(stack, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        stack.setPadding(px(40), px(30), px(40), px(40))
        fun addToStack(view: View, heightPx: Int, bottomPx: Int) {
            view.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, heightPx)
                .apply { bottomMargin = bottomPx }
            stack.addView(view)
        }

        // Header bar: "Kiosk Muse" on the left, and the mic /
        // night / settings icons together on the right -- all
        // three the same circular button, same glyph size.
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("Kiosk Muse", px(40), true).apply {
            icon(R.drawable.ic_wave, px(52), mint)
            gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        // layout27: camera toggle joins the right-hand icon
        // group as its leftmost button, same size as the rest
        // (was a pill at the header's far left, pushing the
        // title right).
        header.addView(
            buildSecurityToggle(px(46), px(48).toFloat()),
            LinearLayout.LayoutParams(px(96), px(96)).apply { marginEnd = px(20) },
        )
        header.addView(
            buildCameraToggle(px(46), px(48).toFloat()),
            LinearLayout.LayoutParams(px(96), px(96)).apply { marginEnd = px(20) },
        )
        val micBtn = centeredIconButton(R.drawable.ic_mic, L10n.t("麥克風 ON", "マイクON", "Mic ON"), px(46), px(48).toFloat()) {
            EchoMuseRuntime.toggleSoftwareMicMuted()
        }
        micIcon = micBtn.getChildAt(0) as ImageView
        micState = micBtn
        header.addView(micState, LinearLayout.LayoutParams(px(96), px(96)).apply { marginEnd = px(20) })
        val nightBtn = centeredIconButton(R.drawable.ic_moon, L10n.t("夜間模式", "夜間モード", "Night mode"), px(46), px(48).toFloat()) {
            EchoMuseRuntime.toggleNightDim()
        }
        nightIcon = nightBtn.getChildAt(0) as ImageView
        standbyNightBtn = nightBtn
        header.addView(standbyNightBtn, LinearLayout.LayoutParams(px(96), px(96)).apply { marginEnd = px(20) })
        val gearBtn = centeredIconButton(R.drawable.ic_gear, L10n.t("設定", "設定", "Settings"), px(46), px(48).toFloat()) {
            renderSettings(EchoMuseRuntime.state.value)
            settingsOverlay.visibility = View.VISIBLE
        }
        header.addView(gearBtn, LinearLayout.LayoutParams(px(96), px(96)))
        addToStack(header, px(110), px(24))

        // Hero card: lake background, big clock, avatar circle.
        val hero = FrameLayout(this).apply {
            background = roundedBg(0xFF0A1536.toInt(), px(42).toFloat())
            outlineProvider = roundedOutline(px(42).toFloat())
            clipToOutline = true
        }
        val lake = ImageView(this).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        hero.addView(lake, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // The hero card is the portrait standby's dominant
        // surface, so it carries its own slideshow surface over
        // the lake (the lake returns when the last photo goes).
        // The hero's shade gradient below stays on top for
        // readability.
        val heroSlideBack = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        val heroSlideFront = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        val heroSlideFade = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            visibility = View.GONE
        }
        hero.addView(heroSlideBack, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        hero.addView(heroSlideFront, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        hero.addView(heroSlideFade, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val heroSlideScrim = View(this).apply {
            setBackgroundColor(SlideshowPolicy.SCRIM_COLOR)
            visibility = View.GONE
        }
        hero.addView(heroSlideScrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val shadeView = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xB30A1536.toInt(), 0x000A1536),
            )
        }
        hero.addView(shadeView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        clockTextView = label("", px(190)).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            letterSpacing = -0.04f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        hero.place(clockTextView, px(48), px(36), px(600), px(210))
        dateTextView = label("", px(46)).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        hero.place(dateTextView, px(52), px(258), px(560), px(60))
        heroCityText = label("", px(42)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(0xFFD4DAEF.toInt())
        }
        hero.place(heroCityText, px(52), px(330), px(560), px(56))
        pinnedNoticeView = label("", px(30)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(0xFFFF949A.toInt())
        }
        hero.place(pinnedNoticeView, px(52), px(398), px(580), px(48))
        val avatarFrame = FrameLayout(this).apply { clipChildren = false }
        standbyPortrait = avatarFrame
        // Top of the disc aligned with the clock glyphs' top
        // (clock box at px(36) with font ascent below it); at
        // the old px(80) the circle sat visibly lower than the
        // time. The destination plate rides inside the frame,
        // so it moves up too and stays clear of everything
        // below the hero.
        hero.place(avatarFrame, px(648), px(59), px(330), px(330))
        val rim = View(this).apply { background = roundedBg(0x75FFFFFF, px(165).toFloat()) }
        avatarFrame.place(rim, 0, 0, px(330), px(330))
        standbyPrimaryCard = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                // Same circular touch guard as the landscape card:
                // touches outside the disc fall through to the
                // burn-in walk (unused on the phone) instead of
                // starting a call.
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    val dx = ev.x - width / 2f
                    val dy = ev.y - height / 2f
                    if (kotlin.math.hypot(dx, dy) > width / 2f) return false
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            background = roundedBg(Color.WHITE, px(159).toFloat())
            outlineProvider = roundedOutline(px(159).toFloat())
            clipToOutline = true
            contentDescription = L10n.t("與 Muse 說話", "Muse と話す", "Talk to Muse")
        }
        avatarFrame.place(standbyPrimaryCard, px(10), px(10), px(310), px(310))
        standbyAvatarImage = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        standbyPrimaryCard.place(standbyAvatarImage, px(12), px(24), px(286), px(286))
        standbyAvatarVideo = avatarVideo()
        standbyPrimaryCard.place(standbyAvatarVideo, px(12), px(24), px(286), px(286))
        standbyPrimaryTitle = label("", px(40), true).apply {
            setTextColor(ink)
            setPadding(px(30), 0, px(30), 0)
        }
        standbyPrimaryCard.addView(standbyPrimaryTitle, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Destination chat nameplate: a small pill straddling
        // the avatar disc's bottom edge (disc at (10,10,310) in
        // this frame), so which chat voice calls land in reads
        // at a glance. A child of the avatar frame, added after
        // the card so it draws on top.
        destPlateCenterX = px(165)
        // The plate sits fully ON the disc, its bottom edge
        // (frame y=313) just above the disc's bottom edge
        // (frame y=320). It used to straddle the rim, and the
        // part of the pill below the rim was hidden behind the
        // hero's lower layers — the pill's bottom border never
        // showed. On the disc the whole frame, border included,
        // stays visible; the text also clears the pill's lower
        // edge (the phone's font ink reaches past the layout
        // box, see makeDestPlate).
        destPlateBottomY = px(290)
        destPlateHeight = px(46)
        destPlatePadH = px(22)
        destPlateMinW = px(170)
        destPlateMaxW = px(600)
        destLabelView = makeDestPlate(px(30), px(23).toFloat())
        avatarFrame.addView(destLabelView, FrameLayout.LayoutParams(px(170), px(46)))
        layoutDestPlate()
        addToStack(hero, px(500), px(30))
        clockGroup = hero

        // "What day is today": a heading plus three anniversary
        // lines directly above the talk button. A plain stack
        // item (no card background), so with no data it
        // collapses out of the stack entirely and the layout is
        // exactly as before.
        annivBlock = FrameLayout(this).apply { visibility = View.GONE }
        annivLandscape = false
        annivWide = null
        annivHeading = makeAnnivLabel(px(30))
        annivBlock.place(annivHeading, px(8), 0, px(984), px(44))
        annivLines = emptyList()
        annivTextSizePx = px(34).toFloat()
        annivItemGapPx = px(18)
        annivBlock.place(makeAnnivScroll(), px(8), px(48), px(984), px(244))
        addToStack(annivBlock, px(300), px(24))

        // Talk button (full-width pill; renderStandby styles it).
        talkTextPx = px(54)
        talk = label("", px(54), true).apply {
            setTextColor(ink)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            setAutoSizeTextTypeUniformWithConfiguration(
                px(30), px(54), 1, TypedValue.COMPLEX_UNIT_PX,
            )
            setOnClickListener { standbyPrimaryCard.performClick() }
        }
        addToStack(talk, px(124), px(30))

        slideSurfaces = listOf(
            SlideSurface(heroSlideBack, heroSlideFront, heroSlideFade),
        )
        slideScrims = listOf(heroSlideScrim)
        slideLakeViews = listOf(lake)

        // Warning card: the shared InfoBandView, shown as a static
        // rounded card by restartBand's portrait branch.
        infoBand = InfoBandView(this)
        infoBand.label.isSingleLine = false
        infoBand.label.gravity = Gravity.CENTER
        infoBand.label.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(40).toFloat())
        infoBand.visibility = View.GONE
        addToStack(infoBand, px(132), px(30))

        // Today's weather card (precipitation panel lives inside).
        weatherCard = FrameLayout(this).apply {
            background = roundedBg(cardBg, px(42).toFloat(), 0x2BFFFFFF, 1)
            visibility = View.GONE
        }
        todayHeading = label(L10n.t("今天的天氣", "今日の天気", "Today's weather"), px(36)).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        weatherCard.place(todayHeading, px(40), px(26), px(920), px(48))
        todayIcon = WeatherIconView(this)
        weatherCard.place(todayIcon, px(40), px(92), px(120), px(120))
        // The condition and temperature texts are single-line,
        // always: at the old sizes the longest condition
        // (晴れ時々くもり) and "最高 15°" wrapped inside their
        // fixed-height boxes on the phone's font, and the
        // wrapped second line was clipped at the box's lower
        // edge. Slightly smaller sizes keep every text on one
        // line, and the font padding stays in the layout (the
        // nameplate's lesson) so glyph bottoms keep clear of
        // the box edge.
        todayCondText = label("", px(56), true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            includeFontPadding = true
        }
        weatherCard.place(todayCondText, px(180), px(92), px(430), px(120))
        todayTempMaxText = label("", px(48), true).apply {
            setTextColor(0xFFFFAB91.toInt())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            isSingleLine = true
            includeFontPadding = true
        }
        weatherCard.place(todayTempMaxText, px(595), px(92), px(200), px(120))
        todayTempMinText = label("", px(48), true).apply {
            setTextColor(0xFF8ECBFF.toInt())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            isSingleLine = true
            includeFontPadding = true
        }
        weatherCard.place(todayTempMinText, px(800), px(92), px(165), px(120))
        val divider = View(this).apply { setBackgroundColor(0x21FFFFFF) }
        weatherCard.tag = divider
        weatherCard.place(divider, px(40), px(236), px(920), px(2))
        precipPanel = FrameLayout(this).apply { visibility = View.GONE }
        val precipTitle = label(L10n.t("未來 2 小時", "これから2時間", "Next 2 hours"), px(34), true).apply {
            setTextColor(0xFF7DE8D4.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        precipPanel.place(precipTitle, 0, 0, px(600), px(44))
        precipTextView = label("", px(44)).apply {
            gravity = Gravity.START or Gravity.TOP
            isSingleLine = false
        }
        precipPanel.place(precipTextView, 0, px(50), px(920), px(96))
        weatherCard.place(precipPanel, px(40), px(256), px(920), px(150))
        addToStack(weatherCard, px(430), px(30))

        // Weekly forecast card (shared panel/columns).
        weeklyPanel = FrameLayout(this).apply {
            background = roundedBg(cardBg, px(42).toFloat(), 0x2BFFFFFF, 1)
            visibility = View.GONE
        }
        weeklyHeading = label(L10n.t("一週預報", "週間予報", "Weekly forecast"), px(34)).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        weeklyPanel.place(weeklyHeading, px(40), px(24), px(920), px(44))
        val colW = px(131)
        weeklyColumns = (0 until 7).map { i ->
            val col = FrameLayout(this)
            val weekdayTv = label("", px(40), true)
            col.place(weekdayTv, 0, 0, colW, px(52))
            val dateTv = label("", px(26)).apply { setTextColor(0xFFB4C1DF.toInt()) }
            col.place(dateTv, 0, px(54), colW, px(36))
            val iconView = WeatherIconView(this)
            col.place(iconView, (colW - px(72)) / 2, px(96), px(72), px(72))
            val tempsTv = label("", px(32))
            col.place(tempsTv, 0, px(176), colW, px(44))
            weeklyPanel.place(col, px(40) + i * colW, px(80), colW, px(224))
            WeeklyColumn(col, dateTv, weekdayTv, iconView, tempsTv)
        }
        addToStack(weeklyPanel, px(330), px(30))

        // Calendar card (ICS). Hidden — frame and all — while no
        // feed is configured; updateCalendarCard rebuilds the rows
        // (events / 今日の予定無し / 取得失敗) and resizes the card.
        calendarCard = FrameLayout(this).apply {
            background = roundedBg(cardBg, px(42).toFloat(), 0x2BFFFFFF, 1)
            visibility = View.GONE
        }
        val calTitle = label(L10n.t("行程", "予定", "Schedule"), px(36)).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        calendarCard.place(calTitle, px(40), px(26), px(300), px(48))
        // Day tabs at the right of the title: the card shows one
        // day at a time (today by default), same as the Echo's
        // landscape card.
        portraitCalTabToday = label(L10n.t("今天", "今日", "Today"), px(34)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { selectCalTab(0) }
        }
        calendarCard.place(portraitCalTabToday, px(620), px(26), px(170), px(48))
        portraitCalTabTomorrow = label(L10n.t("明天", "明日", "Tomorrow"), px(34)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { selectCalTab(1) }
        }
        calendarCard.place(portraitCalTabTomorrow, px(800), px(26), px(170), px(48))
        calendarRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        calendarCard.addView(
            calendarRows,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                leftMargin = px(40)
                topMargin = px(86)
                rightMargin = px(40)
            },
        )
        addToStack(calendarCard, px(120), px(30))

        walk = StandbyMotion(stack, lake, shadeView, avatarFrame, hero, talk, listOf(standbyNightBtn, gearBtn, micState))
        return root
    }


    /** Landscape standby center weather card: city + current
     *  temperature, today's condition/temperatures, and
     *  tomorrow's, from the same board snapshot the weekly
     *  strip uses. Hidden until a region/forecast exists. */
    private fun renderLandscapeWeather(st: EchoMuseUiState) {
        if (!::weatherCard.isInitialized || !::tomorrowIcon.isInitialized) return
        val region = st.boardRegion
        val enabled = st.boardEnabled && region != null
        val today = if (enabled) st.board.weekly.getOrNull(0) else null
        val tomorrow = if (enabled) st.board.weekly.getOrNull(1) else null
        weatherCard.visibility = if (today != null) View.VISIBLE else View.GONE
        if (today == null || region == null) return
        val heading = if (st.board.currentTempC != null) {
            region.cityName + "　" + st.board.currentTempC + "°"
        } else {
            region.cityName
        }
        if (todayHeading.text.toString() != heading) todayHeading.text = heading
        todayIcon.kind = weatherKind(today.weatherCode)
        val cond = L10n.t("今天 ", "今日 ", "Today: ") + weatherText(today.weatherCode)
        if (todayCondText.text.toString() != cond) todayCondText.text = cond
        val temps = L10n.t("最高 ", "最高 ", "High ") + "${today.tempMax?.toString() ?: "—"}°" + L10n.t("　最低 ", "　最低 ", "  Low ") + "${today.tempMin?.toString() ?: "—"}°"
        if (todayTempMaxText.text.toString() != temps) todayTempMaxText.text = temps
        todayTempMaxText.setTextColor(
            if (today.tempsActual) 0xFFFFB37A.toInt() else Color.WHITE,
        )
        if (tomorrow != null) {
            tomorrowIcon.kind = weatherKind(tomorrow.weatherCode)
            val tCond = weatherText(tomorrow.weatherCode)
            if (tomorrowCondText.text.toString() != tCond) tomorrowCondText.text = tCond
            val tTemps = "${tomorrow.tempMax?.toString() ?: "—"}° / ${tomorrow.tempMin?.toString() ?: "—"}°"
            if (tomorrowTempsText.text.toString() != tTemps) tomorrowTempsText.text = tTemps
        }
    }

    /** Portrait-only board extras: the hero city/temperature line
     *  and today's weather card, driven from renderBoard. */
    private fun renderPortraitBoardExtras(st: EchoMuseUiState) {
        val board = st.board
        val region = st.boardRegion
        val enabled = st.boardEnabled && region != null
        val heroText = when {
            !enabled || region == null -> ""
            board.currentTempC != null -> region.cityName + "　" + board.currentTempC + "°"
            else -> region.cityName
        }
        if (heroCityText.text.toString() != heroText) heroCityText.text = heroText
        val today = if (enabled) board.weekly.firstOrNull() else null
        val showWeather = enabled && (today != null || board.precipText != null)
        weatherCard.visibility = if (showWeather) View.VISIBLE else View.GONE
        run {
            val u = resources.displayMetrics.widthPixels / 1080f
            val precipShown = enabled && !board.precipText.isNullOrEmpty()
            val targetH = ((if (precipShown) 430 else 248) * u).toInt()
            val lp = weatherCard.layoutParams
            if (lp != null && lp.height != targetH) {
                lp.height = targetH
                weatherCard.layoutParams = lp
            }
            (weatherCard.tag as? View)?.visibility =
                if (precipShown) View.VISIBLE else View.GONE
        }
        if (showWeather && today != null) {
            todayIcon.kind = weatherKind(today.weatherCode)
            val cond = weatherText(today.weatherCode)
            if (todayCondText.text.toString() != cond) todayCondText.text = cond
            val maxT = L10n.t("最高 ", "最高 ", "High ") + "${today.tempMax?.toString() ?: "—"}°"
            val minT = L10n.t("最低 ", "最低 ", "Low ") + "${today.tempMin?.toString() ?: "—"}°"
            if (todayTempMaxText.text.toString() != maxT) todayTempMaxText.text = maxT
            if (todayTempMinText.text.toString() != minT) todayTempMinText.text = minT
            // AMeDAS actuals (after 17:00) in light orange, like
            // the landscape weekly column.
            val actualColor = 0xFFFFB37A.toInt()
            todayTempMaxText.setTextColor(if (today.tempsActual) actualColor else 0xFFFFAB91.toInt())
            todayTempMinText.setTextColor(if (today.tempsActual) actualColor else 0xFF8ECBFF.toInt())
        }
        updateCalendarCard()
    }

    /** Rebuilds the calendar card's rows from the current state.
     *  The display follows the fetch status (see calendarCardDisplay):
     *  hidden only while nothing is configured (or the first fetch
     *  has not resolved yet); a failed fetch shows 取得失敗 in the
     *  frame; otherwise the selected day tab's rows (see
     *  calendarTabDisplay) — one day at a time, today by default. */
    private fun updateCalendarCard() {
        if (!portraitMode || !::calendarCard.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val zone = java.time.ZoneId.systemDefault()
        val nowLdt = LocalDateTime.now()
        val today = nowLdt.toLocalDate()
        val selected = calTabSelectedDate(today)
        val groups = bucketizeCalendarEvents(st.calendarEvents, nowLdt, zone)
        val display = calendarCardDisplay(
            st.calendarFetchStatus, groups, today, st.calendarMessage,
        )
        val key = today.toString() + "|" + st.calendarSource.name + "|" +
            st.calendarFetchStatus.name + "|" + (st.calendarMessage ?: "") +
            "|tab=" + selected + "|" +
            groups.joinToString("|") { g ->
                g.dayLabel + g.events.joinToString(",") { e -> e.startMs.toString() + ":" + e.summary }
            }
        if (key == lastCalendarKey) return
        lastCalendarKey = key
        calendarRows.removeAllViews()
        if (display is CalendarCardDisplay.Hidden) {
            calendarCard.visibility = View.GONE
            return
        }
        val u = resources.displayMetrics.widthPixels / 1080f
        fun px(v: Int): Int = (v * u).toInt()
        styleCalTab(portraitCalTabToday, calTabOffset == 0, px(24).toFloat())
        styleCalTab(portraitCalTabTomorrow, calTabOffset == 1, px(24).toFloat())
        var rows = 0
        fun noteRow(text: String, color: Int) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(
                label(text, px(38)).apply {
                    setTextColor(color)
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                },
                LinearLayout.LayoutParams(0, px(64), 1f),
            )
            calendarRows.addView(row)
            rows++
        }
        when (display) {
            is CalendarCardDisplay.Hidden -> Unit
            is CalendarCardDisplay.FetchFailed ->
                noteRow(L10n.t("載入失敗", "取得失敗", "Failed to load"), 0xFFFF949A.toInt())
            is CalendarCardDisplay.Message ->
                noteRow(display.text, 0xFFFF949A.toInt())
            is CalendarCardDisplay.Events -> {
                when (val tab = calendarTabDisplay(display.groups, selected, today)) {
                    is CalendarTabDisplay.Events -> {
                        val dayStartMs = tab.group.date.atStartOfDay(zone).toInstant().toEpochMilli()
                        for (e in tab.group.events) {
                            if (rows >= 6) break
                            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                            // All-day events get a faint mint wash
                            // across the row, like the landscape
                            // card, so they read as day-spanning at
                            // a glance; the 終日 label stays.
                            if (e.allDay) {
                                row.setPadding(px(12), 0, px(12), 0)
                                row.background = roundedBg(0x2A3DD598, px(14).toFloat(), 0, 0)
                            }
                            row.addView(
                                label(calendarTimeLabel(e, dayStartMs, zone), px(36)).apply {
                                    setTextColor(0xFFB4C1DF.toInt())
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                    isSingleLine = true
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                },
                                LinearLayout.LayoutParams(px(270), px(64)),
                            )
                            row.addView(
                                label(e.summary, px(38)).apply {
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                    // Single line so a long title ends
                                    // in a clean … instead of being
                                    // sliced at the right edge (layout15;
                                    // ellipsize alone does nothing on a
                                    // wrapping TextView). No marquee:
                                    // vertical movement only, nothing
                                    // busy.
                                    isSingleLine = true
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                },
                                LinearLayout.LayoutParams(0, px(64), 1f),
                            )
                            calendarRows.addView(row)
                            rows++
                        }
                    }
                    is CalendarTabDisplay.Empty -> noteRow(tab.label, Color.WHITE)
                }
            }
        }
        val lp = calendarCard.layoutParams as LinearLayout.LayoutParams
        val newH = px(86) + rows * px(64) + px(26)
        if (lp.height != newH) {
            lp.height = newH
            calendarCard.layoutParams = lp
        }
        calendarCard.visibility = View.VISIBLE
    }

    /** Charge-priority monitor (portrait only, ~15s cadence from
     *  the clock job). While the phone is plugged in but the battery
     *  level is still falling versus a sample at least 4 minutes
     *  old, the charge is losing to the display: cap the window
     *  brightness (applied in renderState) until it recovers. The
     *  plug-side 40%/80% charge loop is untouched. */
    private fun tickBatteryMonitor() {
        val now = System.currentTimeMillis()
        if (now - lastBatterySampleMs < 15_000L) return
        lastBatterySampleMs = now
        try {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (level < 0 || scale <= 0) return
            val pct = level * 100 / scale
            batterySamples.addLast(Triple(now, pct, plugged))
            while (batterySamples.size > 24) batterySamples.removeFirst()
            val ref = batterySamples.firstOrNull { now - it.first >= 240_000L }
            val draining = plugged && ref != null && ref.third && pct < ref.second
            if (draining != chargeCapActive) {
                chargeCapActive = draining
                EchoMuseRuntime.diagLog("Diag: ChargePriority cap -> " + draining + " (level=" + pct + "%)")
                lastChargeCapApplied = null
                renderState(EchoMuseRuntime.state.value)
            }
        } catch (_: Exception) {
            // Battery sampling is best-effort only.
        }
    }

    // Call screen. Landscape keeps the fixed 960x480 Echo design
    // canvas, scaled to fit (and centered on) the actual panel so
    // a 1520x720 phone fills the height instead of leaving the
    // layout unscaled in the top-left. Portrait phones get a
    // stacked layout (avatar on top, captions below) sized to the
    // real display, so the caption column never runs off the
    // right edge. The container is rebuilt on rotation (see
    // onConfigurationChanged) because configChanges keeps the
    // activity alive across orientation changes.
    private fun buildCallLayout(): FrameLayout {
        val dm = resources.displayMetrics
        val portrait = dm.heightPixels > dm.widthPixels
        val outer = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(0xFF11172E.toInt())
        }
        val canvas = FrameLayout(this)
        if (portrait) {
            outer.addView(canvas, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            outer.addView(canvas, FrameLayout.LayoutParams(960, 480))
            canvas.pivotX = 0f
            canvas.pivotY = 0f
            outer.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                val w = r - l
                val h = b - t
                if (w > 0 && h > 0) {
                    val scale = minOf(w / 960f, h / 480f)
                    canvas.scaleX = scale
                    canvas.scaleY = scale
                    canvas.translationX = (w - 960f * scale) / 2f
                    canvas.translationY = (h - 480f * scale) / 2f
                }
            }
        }
        // Echo-style backdrop: the standby lake photo full-bleed
        // with a darkening gradient toward the bottom, so the
        // avatar sits in a room-like scene and the caption band
        // at the bottom stays readable.
        val lake = ImageView(this).apply {
            setImageResource(R.drawable.lake)
            scaleType = if (portrait) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_XY
        }
        if (portrait) {
            canvas.addView(lake, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            canvas.place(lake, -67, -34, 1094, 548)
        }
        val shade = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x330A1536, 0x660A1536, 0xCC0A1536.toInt())
            )
        }
        if (portrait) {
            canvas.addView(shade, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            canvas.place(shade, 0, 0, 960, 480)
        }
        // Portrait metrics scale with the display width (720px
        // reference, e.g. Rakuten Hand 5G); landscape keeps the
        // original design sizes.
        val u = if (portrait) dm.widthPixels / 720f else 1f
        fun px(v: Int): Int = (v * u).toInt()

        callName = label("", px(24), true).apply {
            gravity = Gravity.CENTER
            icon(R.drawable.ic_wave, px(34), mint)
        }
        callRemainingText = label("", px(28), true).apply {
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(16, 0, 16, 0)
            background = roundedBg(0xB3000000.toInt(), 20f)
            visibility = View.INVISIBLE
        }
        val orb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 396f
            setGradientCenter(.65f, .28f)
            colors = intArrayOf(0xFFD3FFF7.toInt(), 0xFF47C9D6.toInt(), 0xFF6158C7.toInt(), 0xFFFFABAF.toInt())
        }
        val callBodyFrame = FrameLayout(this).apply {
            outlineProvider = roundedOutline(210f)
            clipToOutline = true
            pivotX = 0f
            pivotY = 0f
        }
        callLiveVideoView = TextureView(this).apply {
            visibility = View.GONE
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    callLiveSurface?.release()
                    val surf = Surface(st)
                    callLiveSurface = surf
                    EchoMuseRuntime.attachVideoSurface(surf)
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    EchoMuseRuntime.attachVideoSurface(null)
                    callLiveSurface?.release()
                    callLiveSurface = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        val videoBackdrop = View(this).apply { setBackgroundColor(Color.WHITE) }
        callBodyFrame.addView(videoBackdrop, MATCH_PARENT, MATCH_PARENT)
        callBodyFrame.place(callLiveVideoView, 35, 35, 350, 350)
        callAvatarImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
        }
        callBodyFrame.place(callAvatarImage, 19, 38, 382, 382)
        callAvatarVideo = avatarVideo()
        callBodyFrame.place(callAvatarVideo, 19, 38, 382, 382)
        stageVisualizer = StageVisualizerView(this).apply { background = orb }
        callBodyFrame.addView(stageVisualizer, MATCH_PARENT, MATCH_PARENT)
        callHeaderText = label("", px(23), true).apply {
            gravity = Gravity.CENTER
            setTextColor(mint)
        }
        captionScrollView = CaptionScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_MOVE || ev.action == MotionEvent.ACTION_DOWN) {
                    userScrolledUp = true
                    jumpLatestBtn.visibility = View.VISIBLE
                    scheduleAutoScrollResume()
                }
                false
            }
            background = roundedBg(0x990A1536.toInt(), 24f)
            captionTextView = TextView(context).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setLineSpacing(dp(6).toFloat(), 1.15f)
                setTextColor(0xFFFFFFFF.toInt())
            }
            // Top padding keeps the first line's glyph tops inside
            // the viewport; a full line of bottom padding lets the
            // snapped-to-line scroll position (scrollCaptionToBottom)
            // still reach the last line.
            setPadding(24, 10, 24, captionTextView.lineHeight)
            addView(captionTextView, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        jumpLatestBtn = TextView(this).apply {
            text = L10n.t("↓ 最新", "↓ 最新へ", "↓ Latest")
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF0B0E14.toInt())
            gravity = Gravity.CENTER
            // Font padding + vertical padding overflowed the fixed
            // button height and sliced the glyphs on device.
            includeFontPadding = false
            setPadding(dp(14), dp(2), dp(14), dp(2))
            background = roundedBg(0xFF38BDF8.toInt(), dp(20).toFloat())
            visibility = View.GONE
            setOnClickListener {
                userScrolledUp = false
                visibility = View.GONE
                scrollCaptionToBottom()
            }
        }
        bargeInBtn = label(L10n.t("插話", "割り込む", "Interrupt"), px(22), true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 32f)
            setOnClickListener {
                if (EchoMuseRuntime.state.value.callPhase == CallPhase.SPEAKING) EchoMuseRuntime.bargeInCall()
            }
        }
        val hangup = label(L10n.t("結束", "終了", "End"), px(23), true).apply {
            background = roundedBg(0xFFFA686D.toInt(), 32f)
            setTextColor(0xFF240D14.toInt())
            icon(R.drawable.ic_phone, px(26), 0xFF240D14.toInt())
            setPadding(px(33), 0, px(33), 0)
            setOnClickListener { EchoMuseRuntime.hangupCall() }
        }

        if (portrait) {
            val w = dm.widthPixels
            val h = dm.heightPixels
            // Overall portrait balance on 720x1520: 36px side
            // margins (was 48, caption felt narrow/empty), badge
            // clear of the perimeter frame, avatar a step smaller
            // so the caption card owns the middle of the screen.
            val margin = px(36)
            val contentW = w - margin * 2
            callName.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            canvas.place(callName, margin, px(36), px(60), px(56))
            canvas.place(callRemainingText, margin + px(64), px(36), px(260), px(56))
            val avatarSize = minOf(contentW, px(480))
            // Uniform gaps down the portrait call column (720px
            // reference): badge bottom 92 -> avatar top 116 (24),
            // avatar bottom 596 -> status glyphs ~622 (26),
            // status glyphs ~643 -> caption card 668 (25). The
            // avatar moved down 12 and the status text 8 from
            // layout12, where the badge nearly touched the circle
            // (12) while looser gaps sat below it (30 / 25).
            val avatarY = px(116)
            callBodyFrame.scaleX = avatarSize / 420f
            callBodyFrame.scaleY = avatarSize / 420f
            canvas.place(callBodyFrame, (w - avatarSize) / 2, avatarY, 420, 420)
            var y = avatarY + avatarSize + px(10)
            canvas.place(callHeaderText, margin, y, contentW, px(56))
            // Base 21sp in portrait, scaled by the caption-size
            // setting (70-130%).
            captionTextView.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                21f * EchoMuseRuntime.state.value.captionScalePercent / 100f,
            )
            captionTextView.setLineSpacing(dp(2).toFloat(), 1.02f)
            // A line of bottom padding on the text itself (not
            // the scroll view) extends the scrollable range past
            // the last line, so the line-snapped bottom position
            // is reachable; see scrollCaptionToBottom.
            captionTextView.setPadding(0, 0, 0, captionTextBottomPad())
            captionScrollView.setPadding(24, 12, 24, 12)
            y += px(62)
            val buttonsH = px(84)
            // 28px bottom inset: clear of the perimeter frame
            // without the dead strip under the buttons.
            val buttonsY = h - px(28) - buttonsH
            val rawCaptionH = maxOf(px(160), buttonsY - px(20) - y)
            // Align the caption viewport to a whole number of lines
            // (padding excluded) so the line-snapped scroll position
            // never leaves the last visible line sliced in half.
            val lineH = captionTextView.lineHeight
            val captionPad = captionScrollView.paddingTop + captionScrollView.paddingBottom
            val alignedH = if (lineH > 0 && rawCaptionH > captionPad + lineH) {
                captionPad + ((rawCaptionH - captionPad) / lineH) * lineH
            } else {
                rawCaptionH
            }
            // Absorb the line-alignment remainder into the bottom
            // padding so the card fills its slot exactly instead
            // of leaving a dead strip above the buttons.
            if (alignedH < rawCaptionH) {
                captionScrollView.setPadding(
                    captionScrollView.paddingLeft, captionScrollView.paddingTop,
                    captionScrollView.paddingRight,
                    captionScrollView.paddingBottom + (rawCaptionH - alignedH),
                )
            }
            val captionH = rawCaptionH
            canvas.place(captionScrollView, margin, y, contentW, captionH)
            canvas.place(jumpLatestBtn, w - margin - px(180), buttonsY - px(84), px(180), px(68))
            val btnW = (contentW - px(28)) / 2
            canvas.place(bargeInBtn, margin, buttonsY, btnW, buttonsH)
            canvas.place(hangup, margin + btnW + px(28), buttonsY, btnW, buttonsH)
            // dm.heightPixels can be shorter than the immersive
            // window actually drawn (system-bar area excluded),
            // which left a dead strip under the buttons on the
            // Rakuten Hand even though buttonsY was computed from
            // the bottom. Re-anchor everything to the canvas's
            // real laid-out size: buttons sit 28px above the true
            // bottom (clear of the perimeter frame) and the
            // caption card stretches to fill the space above them,
            // so no dead space remains below or inside the card.
            val baseCaptionPadBottom = 12
            var lastCanvasW = -1
            var lastCanvasH = -1
            canvas.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                val cw = r - l
                val ch = b - t
                if (cw <= 0 || ch <= 0 || (cw == lastCanvasW && ch == lastCanvasH)) {
                    return@addOnLayoutChangeListener
                }
                lastCanvasW = cw
                lastCanvasH = ch
                fun move(view: View, x: Int, y2: Int, w2: Int, h2: Int) {
                    val lp = view.layoutParams as FrameLayout.LayoutParams
                    lp.leftMargin = x
                    lp.topMargin = y2
                    lp.width = w2
                    lp.height = h2
                    view.layoutParams = lp
                }
                val m2 = px(36)
                val contentW2 = cw - m2 * 2
                move(callName, m2, px(36), px(60), px(56))
                move(callRemainingText, m2 + px(64), px(36), px(260), px(56))
                val avatarSize2 = minOf(contentW2, px(480))
                // Same uniform-gap geometry as the initial
                // placement above (avatar 116, status +8).
                val avatarY2 = px(116)
                callBodyFrame.scaleX = avatarSize2 / 420f
                callBodyFrame.scaleY = avatarSize2 / 420f
                move(callBodyFrame, (cw - avatarSize2) / 2, avatarY2, 420, 420)
                var y2 = avatarY2 + avatarSize2 + px(10)
                move(callHeaderText, m2, y2, contentW2, px(56))
                y2 += px(62)
                val buttonsH2 = px(84)
                val buttonsY2 = ch - px(28) - buttonsH2
                val rawCaptionH2 = maxOf(px(160), buttonsY2 - px(20) - y2)
                val lineH2 = captionTextView.lineHeight
                val captionPad2 = 12 + baseCaptionPadBottom
                val alignedH2 = if (lineH2 > 0 && rawCaptionH2 > captionPad2 + lineH2) {
                    captionPad2 + ((rawCaptionH2 - captionPad2) / lineH2) * lineH2
                } else {
                    rawCaptionH2
                }
                captionScrollView.setPadding(
                    24, 12, 24,
                    baseCaptionPadBottom + maxOf(0, rawCaptionH2 - alignedH2),
                )
                move(captionScrollView, m2, y2, contentW2, rawCaptionH2)
                move(jumpLatestBtn, cw - m2 - px(180), buttonsY2 - px(84), px(180), px(68))
                val btnW2 = (contentW2 - px(28)) / 2
                move(bargeInBtn, m2, buttonsY2, btnW2, buttonsH2)
                move(hangup, m2 + btnW2 + px(28), buttonsY2, btnW2, buttonsH2)
            }
        } else {
            // Two-column composition over the lake backdrop:
            // avatar + status + buttons on the left, and a tall
            // caption column always visible on the right. The old
            // bottom caption band was only 80px tall -- about one
            // and a half lines at this text size -- so the visible
            // line was sliced in half on the phone.
            // Wave mark at top-left, left of the remaining-time
            // badge (as in portrait); no name text.
            // Uniform 24px outer inset so nothing touches the
            // perimeter frame (9dp stroke ~12 design px on the
            // Rakuten Hand at 1.5x): badge lowered, buttons raised.
            callName.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            canvas.place(callName, 24, 24, 44, 40)
            canvas.place(callRemainingText, 76, 24, 248, 40)
            val avatarScale = 0.68f
            callBodyFrame.scaleX = avatarScale
            callBodyFrame.scaleY = avatarScale
            // Avatar + status shifted 9 design px down from the
            // old 68/358: the remaining-time badge nearly touched
            // the white circle while a loose gap sat between
            // 「聞いています」 and the buttons. Half of that lower
            // gap moved up, so the two gaps read about equal.
            canvas.place(callBodyFrame, 55, 77, 420, 420)
            canvas.place(callHeaderText, 24, 367, 348, 34)
            canvas.place(bargeInBtn, 24, 408, 168, 48)
            canvas.place(hangup, 204, 408, 168, 48)
            captionTextView.gravity = Gravity.START
            // Base 17sp in landscape, scaled by the caption-size
            // setting (70-130%).
            captionTextView.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                17f * EchoMuseRuntime.state.value.captionScalePercent / 100f,
            )
            captionTextView.setLineSpacing(0f, 1f)
            // A line of bottom padding on the text itself (not
            // the scroll view) extends the scrollable range past
            // the last line, so the line-snapped bottom position
            // is reachable; see scrollCaptionToBottom.
            captionTextView.setPadding(0, 0, 0, captionTextBottomPad())
            // Inner viewport = whole lines at the current caption
            // size; the remainder goes into the bottom padding so
            // the card keeps its full height and 24px bottom
            // margin (clear of the frame) without slicing the
            // last line or leaving a loose strip below it.
            val landLineH = captionTextView.lineHeight
            val landInner = if (landLineH > 0) ((432 - 14 - 14) / landLineH) * landLineH else 432 - 28
            // Top line boundary wins: keep the top padding
            // fixed so the first visible line always starts
            // cleanly, and let the bottom padding absorb the
            // whole line-alignment remainder as blank below
            // the last line (same rule as portrait).
            val landRemainder = 432 - 28 - landInner
            captionScrollView.setPadding(
                22, 14, 22,
                14 + landRemainder,
            )
            // Slightly wider than layout6 (400..936 -> 392..944),
            // a little on both sides only: left edge still clears
            // the avatar column/buttons (end at 372) and the
            // right edge keeps 16 design px (~24 real px) from
            // the screen edge, clear of the 18px perimeter frame.
            // Top/bottom margins stay an even 24.
            canvas.place(captionScrollView, 392, 24, 552, 432)
            canvas.place(jumpLatestBtn, 768, 384, 160, 56)
        }
        callRemainingText.bringToFront()
        return outer
    }

    /** Scrolls captions to the newest line, snapped to a whole
     *  line boundary so the top visible line is never sliced
     *  through its glyph tops (plain fullScroll lands mid-line
     *  whenever the transcript outgrows the viewport). */
    /** Applies the caption-size setting to the live caption view.
     *  buildCallLayout only reads the setting when the layout is
     *  built (startup/rotation), so changing it in settings had
     *  no effect on the next call -- 70% and 130% looked the
     *  same on device. renderState calls this on every state
     *  update; it no-ops unless the size actually differs, and
     *  re-aligns the card padding to whole lines at the new
     *  line height so the last line stays uncut at any size. */
    /** Bottom padding carried by the caption text itself. It
     *  extends the scrollable range past the last line so the
     *  line-snapped bottom target (up to one line pitch past
     *  the minimum scroll) is always reachable; if the target
     *  fell outside the range, ScrollView would clamp it to a
     *  mid-line position and the top line would rest cut in
     *  half. One line + half a line + 8 keeps that true even
     *  when the real line pitch exceeds TextView.lineHeight
     *  at some caption-size setting. */
    private fun captionTextBottomPad(): Int {
        val lineH = captionTextView.lineHeight
        return lineH + lineH / 2 + 8
    }

    private fun applyCaptionScale(percent: Int) {
        if (!::captionTextView.isInitialized || !::captionScrollView.isInitialized) return
        val baseSp = if (portraitMode) 21f else 17f
        val wantSp = baseSp * percent / 100f
        val wantPx = wantSp * resources.displayMetrics.scaledDensity
        var changed = false
        if (kotlin.math.abs(captionTextView.textSize - wantPx) >= 0.5f) {
            captionTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, wantSp)
            changed = true
        }
        val lineH = captionTextView.lineHeight
        // Keep the text's own bottom padding at one line so the
        // line-snapped bottom scroll position stays reachable
        // at every caption size (see scrollCaptionToBottom).
        if (lineH > 0 && captionTextView.paddingBottom != captionTextBottomPad()) {
            captionTextView.setPadding(0, 0, 0, captionTextBottomPad())
            changed = true
        }
        val cardH = captionScrollView.height
        if (lineH > 0 && cardH > 0) {
            // Re-align even when the text size itself did not
            // change in this call: a size change made while the
            // call card had no height yet (settings over the
            // standby screen, rotation rebuild) would otherwise
            // leave padding computed for the old line height,
            // and the inner viewport would stop being a whole
            // number of lines at the new size.
            val wantPad: IntArray = if (portraitMode) {
                val inner = maxOf(lineH, ((cardH - 24) / lineH) * lineH)
                intArrayOf(24, 12, 24, cardH - 12 - inner)
            } else {
                // Top padding fixed, bottom absorbs the
                // remainder as blank (see buildCallLayout).
                val inner = maxOf(lineH, ((cardH - 28) / lineH) * lineH)
                val remainder = cardH - 28 - inner
                intArrayOf(22, 14, 22, 14 + remainder)
            }
            if (captionScrollView.paddingLeft != wantPad[0] ||
                captionScrollView.paddingTop != wantPad[1] ||
                captionScrollView.paddingRight != wantPad[2] ||
                captionScrollView.paddingBottom != wantPad[3]
            ) {
                captionScrollView.setPadding(wantPad[0], wantPad[1], wantPad[2], wantPad[3])
                changed = true
            }
        }
        if (!changed) return
        captionTextView.requestLayout()
        if (!userScrolledUp) scrollCaptionToBottom()
    }

    private fun scrollCaptionToBottom(attempt: Int = 0, verification: Boolean = false) {
        captionScrollView.post {
            // A verification pass (attempt > 0) must not fight a
            // manual scroll the user started in the meantime.
            if (verification && userScrolledUp) return@post
            // Setting the transcript text only requests a layout;
            // this posted runnable can run before that layout, in
            // which case height/layout still describe the previous
            // (shorter) transcript and the computed target stops
            // short of the real last line. Wait for the layout to
            // settle, then compute from fresh measurements.
            // Also wait while the text has no Layout yet (just
            // after a caption-size change setTextSize drops it)
            // or the card has no height yet (rotation rebuild):
            // computing from those stale metrics lands at a
            // mid-line position, and a single verification pass
            // a frame later may still be too early at some
            // caption sizes -- the slight cut line left at the
            // portrait card top. Bounded so a permanently
            // unlaid-out card cannot spin forever.
            if ((captionTextView.isLayoutRequested ||
                    captionTextView.layout == null ||
                    captionScrollView.height == 0) && attempt < 30
            ) {
                captionScrollView.postOnAnimation { scrollCaptionToBottom(attempt + 1, verification) }
                return@post
            }
            val contentH = captionTextView.height + captionScrollView.paddingTop + captionScrollView.paddingBottom
            val maxScroll = maxOf(0, contentH - captionScrollView.height)
            if (maxScroll == 0) {
                captionScrollView.scrollTo(0, 0)
                return@post
            }
            // Snap UP to a line top, never down: the old
            // floor(maxScroll / lineH) * lineH left the content
            // bottom up to a line below the viewport, slicing the
            // last line in half (seen on device in both
            // orientations, worse at larger caption sizes).
            // Using the real Layout line tops/bottoms keeps this
            // exact at every caption-size setting: pick the first
            // line whose top is at or past the minimum scroll
            // that shows the last line in full, so the top
            // visible line starts cleanly and the last line is
            // never cut. Any leftover is a partial line of blank
            // at the card bottom, not clipped text. The scroll
            // is instant and the target only moves when a whole
            // new line is needed, so captions jump one line at a
            // time instead of creeping through mid-line positions
            // as the transcript streams in.
            val layout = captionTextView.layout
            if (layout == null || layout.lineCount == 0) {
                // No line metrics to snap to: leave the position
                // alone rather than jumping to the raw bottom
                // (a mid-line rest). The next transcript update
                // or verification pass retries with a layout.
                if (!verification) {
                    captionScrollView.postOnAnimation { scrollCaptionToBottom(0, verification = true) }
                }
                return@post
            }
            val last = layout.lineCount - 1
            // Minimum scroll that puts the last line's bottom at
            // or above the bottom clip (height - paddingBottom):
            // CaptionScrollView clips content out of the bottom
            // padding strip, so a last line allowed to sit inside
            // that strip would be cut off by the clip instead of
            // merely sitting low.
            val minScroll = captionScrollView.paddingTop + layout.getLineBottom(last) -
                (captionScrollView.height - captionScrollView.paddingBottom)
            if (minScroll <= 0) {
                captionScrollView.scrollTo(0, 0)
                return@post
            }
            // Do NOT clamp the target to maxScroll. Without the
            // caption text's own bottom padding, maxScroll equals
            // minScroll exactly, so clamping (the layout10/11
            // code) silently discarded the line snap and landed
            // at the raw bottom -- a mid-line position whenever
            // the real line pitch differs from TextView.lineHeight
            // (landscape, where line spacing is 1.0: pitch is
            // descent-ascent, lineHeight is bottom-top). That is
            // the half-cut top line seen on device after changing
            // the caption size; portrait only looked right because
            // its line spacing made pitch and lineHeight coincide.
            // The text carries a line of bottom padding precisely
            // so this target (at most one pitch past minScroll)
            // is inside the scrollable range.
            var target = layout.getLineTop(last)
            for (i in 0..last) {
                // Scrolling by getLineTop(i) puts line i's top
                // exactly paddingTop below the viewport top.
                if (layout.getLineTop(i) >= minScroll) {
                    target = layout.getLineTop(i)
                    break
                }
            }
            if (target > maxScroll) {
                // The caption text's bottom padding should make
                // the snapped target reachable (see
                // captionTextBottomPad); if it ever is not,
                // step back to the nearest line top inside the
                // scroll range rather than clamping to maxScroll,
                // which rests mid-line -- during streaming that
                // left the top line slightly cut while manual
                // snap (line-top candidates) looked correct.
                // Top boundary wins; the bottom blank absorbs.
                var stepped = 0
                for (i in 0..last) {
                    if (layout.getLineTop(i) > maxScroll) break
                    stepped = layout.getLineTop(i)
                }
                target = stepped
            }
            if (captionScrollView.scrollY != target) {
                captionScrollView.scrollTo(0, target)
            }
            // Verification pass on the next frame: if the
            // transcript grew again after this computation (or a
            // layout landed late), recompute from the fresh
            // measurements so the last line really is in view
            // and the top line rests exactly on its line top.
            // A verification pass that still finds the position
            // off target (clamped by a not-yet-grown scroll
            // range) retries a bounded number of times instead
            // of settling mid-line. Guarded by userScrolledUp
            // above, so it never fights a manual scroll.
            if (!verification) {
                captionScrollView.postOnAnimation { scrollCaptionToBottom(0, verification = true) }
            } else if (captionScrollView.scrollY != target && attempt < 10) {
                captionScrollView.postOnAnimation { scrollCaptionToBottom(attempt + 1, verification = true) }
            }
        }
    }

    private fun buildSetupLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setupStepHeader = label("", 30, true).apply { gravity = Gravity.CENTER_VERTICAL }
        place(setupStepHeader, 40, 28, 750, 54)
        setupCloseBtn = roundButton(R.drawable.ic_close, L10n.t("返回待機", "待機へ戻る", "Back to standby")) { EchoMuseRuntime.openSetupStep(null) }
        place(setupCloseBtn, 866, 28, 54, 54)
        setupTitle = label("", 26, true)
        place(setupTitle, 40, 94, 880, 44)
        setupStatus = label("", 20).apply { setTextColor(mint) }
        place(setupStatus, 40, 140, 880, 74)
        setupHelpTitle = label("", 20, true)
        place(setupHelpTitle, 40, 218, 880, 36)
        setupHelp = label("", 19).apply {
            setTextColor(0xFFD4DAEF.toInt())
            setLineSpacing(6f, 1f)
        }
        place(setupHelp, 40, 256, 880, 108)
        val actions = LinearLayout(context).apply { gravity = Gravity.CENTER }
        setupSecondaryBtn = label("", 20, true).apply {
            background = roundedBg(0x12FFFFFF, 30f, 0x2BFFFFFF, 1)
            setPadding(26, 0, 26, 0)
        }
        actions.addView(setupSecondaryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 60).apply { marginEnd = 16 })
        setupPrimaryBtn = label("", 20, true).apply {
            setTextColor(ink)
            setPadding(30, 0, 30, 0)
        }
        actions.addView(setupPrimaryBtn, WRAP_CONTENT, 60)
        place(actions, 40, 380, 880, 60)
    }

    private fun buildSettingsOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF11172E.toInt())
        visibility = View.GONE
        isClickable = true
        // Layout metrics. The landscape Echo canvas is a fixed
        // 960x480 and keeps the exact sizes below; on a portrait
        // phone the overlay fills the whole screen and every size
        // scales with the display width (same 1080px reference as
        // the portrait standby) so rows, text and touch targets
        // feel phone-sized instead of a small landscape window
        // floating at the top-left.
        val dm = resources.displayMetrics
        val pu = if (portraitMode) dm.widthPixels / 1080f else 1f
        fun spx(v: Int): Int = if (portraitMode) (v * pu).toInt() else v
        val canvasW = if (portraitMode) dm.widthPixels else 960
        val canvasH = if (portraitMode) dm.heightPixels else 480
        val marginX = if (portraitMode) spx(56) else 40
        val contentW = canvasW - marginX * 2
        val titleSize = if (portraitMode) spx(52) else 30
        val headerY = if (portraitMode) spx(48) else 28
        val headerH = if (portraitMode) spx(84) else 54
        val closeSize = if (portraitMode) spx(96) else 54
        val rowTitleSize = if (portraitMode) spx(40) else 22
        val rowH = if (portraitMode) spx(100) else 38
        val rowPitch = if (portraitMode) spx(130) else 46
        val firstRowY = if (portraitMode) spx(176) else 96
        val optTextSize = if (portraitMode) spx(36) else 19
        val optH = if (portraitMode) spx(76) else 36
        val optPadX = if (portraitMode) spx(36) else 24
        val optPadCompact = if (portraitMode) spx(24) else 16
        val optMargin = if (portraitMode) spx(20) else 14
        val optRadius = if (portraitMode) spx(38).toFloat() else 24f
        val statusSize = if (portraitMode) spx(32) else 17
        val switchW = if (portraitMode) spx(150) else 80
        val switchH = if (portraitMode) spx(72) else 36
        val switchMinW = if (portraitMode) spx(130) else 70
        // Portrait line count: 38 lines (the setting rows plus
        // the portrait-only continuation lines: mode note,
        // sensitivity, pair status, session-limit second line,
        // region second line, destination buttons, slideshow
        // buttons), last index 37. Landscape has 31 rows
        // (layout28 added the 13 camera / security rows,
        // layout30 added the version row at the bottom).
        val contentH = if (portraitMode) {
            // layout33: +1 row for the layout30 version row,
            // which overflowed the portrait scroll content.
            firstRowY + rowPitch * 44 + rowH + spx(70)
        } else {
            firstRowY + rowPitch * 36 + rowH + 40
        }
        // Rows live in a scrollable content frame so the list can
        // grow past the 480px-tall landscape canvas (v9 adds the
        // calendar row at the bottom); the header stays pinned
        // above it and the first rows keep their exact positions.
        val content = FrameLayout(context)
        val scroll = ScrollView(context)
        scroll.addView(content, FrameLayout.LayoutParams(canvasW, contentH))
        place(scroll, 0, 0, canvasW, canvasH)
        // Opaque strip behind the pinned header so scrolled rows
        // do not slide under the title and close button (the title
        // band ends above firstRowY, so the first row never touches
        // it either).
        place(View(context).apply { setBackgroundColor(0xFF11172E.toInt()) }, 0, 0, canvasW, firstRowY)
        place(label(L10n.t("設定", "設定", "Settings"), titleSize, true), marginX, headerY, if (portraitMode) spx(240) else 62, headerH)
        if (portraitMode) {
            place(
                centeredIconButton(R.drawable.ic_close, L10n.t("關閉", "閉じる", "Close"), spx(44), spx(48).toFloat()) {
                    overlay.visibility = View.GONE
                },
                canvasW - marginX - closeSize, headerY + (headerH - closeSize) / 2, closeSize, closeSize,
            )
        } else {
            place(roundButton(R.drawable.ic_close, L10n.t("關閉", "閉じる", "Close")) { overlay.visibility = View.GONE }, 866, 28, 54, 54)
        }
        var rowIndex = 0
        // divider=false makes the row a continuation line of the
        // group above it (portrait two-line groups): no separator
        // is drawn above it, so the group reads as one block.
        fun row(title: String, divider: Boolean = true): LinearLayout {
            val y = firstRowY + rowIndex * rowPitch
            rowIndex++
            val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(label(title, rowTitleSize).apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(0, rowH, 1f))
            content.place(line, marginX, y, contentW, rowH)
            if (divider && y > firstRowY) content.place(View(context).apply { setBackgroundColor(0x21FFFFFF) }, marginX, y, contentW, 1)
            return line
        }
        fun LinearLayout.option(name: String, padX: Int = optPadX, action: () -> Unit): TextView {
            val button = label(name, optTextSize, true).apply {
                setPadding(padX, 0, padX, 0)
                background = roundedBg(0x12FFFFFF, optRadius, 0x2BFFFFFF, 1)
                setOnClickListener { action() }
            }
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, optH).apply { marginStart = optMargin })
            return button
        }
        // Horizontal slider row (layout11): title, a wide bar
        // with a big thumb, and the current value as a number
        // on the right. The title keeps weight 1 and the bar
        // weight 2 so the bar stays long enough to drag
        // precisely in both orientations.
        fun LinearLayout.slider(
            minValue: Int,
            maxValue: Int,
            initial: Int,
            format: (Int) -> String,
            onChange: (Int) -> Unit,
        ): Pair<SeekBar, TextView> {
            val thumbSize = if (portraitMode) spx(96) else 34
            val bar = SeekBar(context).apply {
                min = minValue
                max = maxValue
                progress = initial.coerceIn(minValue, maxValue)
                splitTrack = false
                thumb = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setSize(thumbSize, thumbSize)
                    setColor(mint)
                    setStroke(if (portraitMode) spx(6) else 3, ink)
                }
                progressTintList = android.content.res.ColorStateList.valueOf(mint)
                progressBackgroundTintList =
                    android.content.res.ColorStateList.valueOf(0x33FFFFFF)
                setPadding(thumbSize / 2, 0, thumbSize / 2, 0)
            }
            val value = label(format(bar.progress), optTextSize, true).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setTextColor(mint)
            }
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    value.text = format(progress)
                    onChange(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) {}
                override fun onStopTrackingTouch(seekBar: SeekBar) {}
            })
            addView(bar, LinearLayout.LayoutParams(0, rowH, 2f).apply { marginStart = optMargin })
            addView(
                value,
                LinearLayout.LayoutParams(if (portraitMode) spx(190) else 118, rowH)
                    .apply { marginStart = optMargin },
            )
            return bar to value
        }
        // Call path setting. The 音声/映像 choice is the path
        // for calls to the main chat; a call to a destination
        // side chat always takes the video path (the only one
        // that can carry the destination in SDK v0.1.0), which
        // the note line under / beside the label says.
        // layout36: UI language (Japanese default / English).
        val language = row(L10n.t("語言", "言語", "Language"))
        languageButtons = listOf("繁體中文", "日本語", "English").mapIndexed { index, name ->
            language.option(name) {
                EchoMuseRuntime.setUiLang(
                    listOf(L10n.Lang.ZH, L10n.Lang.JA, L10n.Lang.EN)[index]
                )
            }
        }
        val modes = row(L10n.t("主聊天室路徑", "メイン宛ての経路", "Main chat path"))
        val modeNote = label(L10n.t("副聊天室一律使用影像路徑", "サイドチャット宛ては常に映像経路", "Side chats always use video"), statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        if (portraitMode) {
            row("", divider = false).addView(modeNote)
        } else {
            modes.addView(modeNote)
        }
        modeButtons = listOf(L10n.t("語音", "音声", "Voice"), L10n.t("影像", "映像", "Video")).mapIndexed { index, name ->
            modes.option(name) {
                if (EchoMuseRuntime.state.value.videoCallEnabled != (index == 1)) EchoMuseRuntime.toggleVideoCallMode()
            }
        }
        wakeSwitch = android.widget.Switch(context).apply {
            contentDescription = L10n.t("Hey Muse 語音待命", "Hey Muse の音声待受", "Hey Muse voice standby")
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setWakeWordEnabled(isChecked) }
        }
        // Wake word and its sensitivity form one group. Landscape
        // keeps them on a single row: label, then the control
        // group (the on/off toggle first, then the sensitivity
        // caption and its chips) right-aligned like every other
        // row -- the title label keeps its weight and pushes the
        // group to the right end, the label text itself staying
        // left-aligned. Portrait is too narrow for all of it on
        // one line, so the group takes two lines with no divider
        // between them: label + toggle on the first, caption +
        // chips (right-aligned) on the second. While the toggle
        // is off the chips are dimmed and disabled (see
        // renderSettings).
        val wake = row(L10n.t("用 Hey Muse 喚醒", "Hey Muse で呼び出す", "Wake with Hey Muse"))
        wake.addView(wakeSwitch, switchW, switchH)
        val sensitivityLine = if (portraitMode) row("", divider = false) else wake
        sensitivityCaption = label(L10n.t("靈敏度", "感度", "Sensitivity"), statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        sensitivityLine.addView(sensitivityCaption, LinearLayout.LayoutParams(WRAP_CONTENT, rowH).apply { marginStart = optMargin })
        sensitivityButtons = mapOf(WakeSensitivity.LOW to L10n.t("低", "低", "Low"), WakeSensitivity.DEFAULT to L10n.t("標準", "標準", "Standard"),
            WakeSensitivity.HIGH to L10n.t("高", "高", "High")).mapValues { (level, name) ->
            sensitivityLine.option(name, optPadCompact) { EchoMuseRuntime.setWakeSensitivity(level) }
        }
        // Screen-off wake (P1, default OFF): keep detecting in
        // phone mode while backgrounded / screen off. The service
        // must have been started while the app was visible.
        screenOffWakeSwitch = android.widget.Switch(context).apply {
            contentDescription = L10n.t("關螢幕喚醒", "画面OFFでも待受", "Screen-off wake")
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setScreenOffWakeEnabled(isChecked) }
        }
        val screenOffWake = row(L10n.t("關螢幕喚醒", "画面OFFでも待受", "Screen-off wake"))
        screenOffWake.addView(screenOffWakeSwitch, switchW, switchH)
        // Wake engine: built-in Hey Muse vs custom 夜寶 (KWS).
        val engineRow = row(L10n.t("喚醒詞", "ウェイクワード", "Wake word"))
        wakeEngineButtons = mapOf(
            jp.nuits.echomuse.service.WakeEngine.HEY_MUSE to "Hey Muse",
            jp.nuits.echomuse.service.WakeEngine.YEBAO to L10n.t("夜寶", "夜寶", "Yebao"),
        ).mapValues { (engine, name) ->
            engineRow.option(name, optPadCompact) { EchoMuseRuntime.setWakeEngine(engine) }
        }
        // Mic ownership vs the helper app.
        val micOwnerRow = row(L10n.t("麥克風由誰聽", "マイク担当", "Mic owner"))
        micOwnerButtons = mapOf(
            jp.nuits.echomuse.service.MicOwner.KIOSK to "Kiosk",
            jp.nuits.echomuse.service.MicOwner.HELPER to L10n.t("小幫手", "ヘルパー", "Helper"),
        ).mapValues { (owner, name) ->
            micOwnerRow.option(name, optPadCompact) { EchoMuseRuntime.setMicOwner(owner) }
        }
        // Pairing: landscape is one row (label, status, button).
        // Portrait splits it the same way as the wake group --
        // label + re-pair button on the first line, the status
        // text on its own divider-less second line -- so neither
        // the label nor the status is squeezed off the row.
        val pairing = row(L10n.t("Bluetooth 配對", "Bluetooth ペアリング", "Bluetooth pairing"))
        pairStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        if (portraitMode) {
            pairing.option(L10n.t("重新配對", "再ペアリング", "Re-pair")) {
                overlay.visibility = View.GONE
                EchoMuseRuntime.openSetupStep(2)
            }
            row("", divider = false).addView(pairStatus)
        } else {
            pairing.addView(pairStatus)
            pairing.option(L10n.t("重新配對", "再ペアリング", "Re-pair")) {
                overlay.visibility = View.GONE
                EchoMuseRuntime.openSetupStep(2)
            }
        }
        val token = row(L10n.t("SDK Token", "SDKトークン", "SDK token"))
        tokenStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        token.addView(tokenStatus)
        token.option(L10n.t("變更", "変更", "Change")) {
            overlay.visibility = View.GONE
            showTokenInputDialog()
        }
        // Session limit: five chips do not fit beside the label
        // in portrait, so there the first two chips stay on the
        // label line and the remaining three move to a
        // divider-less second line (right-aligned, like the wake
        // group). Landscape keeps all five on the one row.
        val sessionLimit = row(L10n.t("單次通話上限", "セッション上限", "Session limit"))
        val sessionEntries = listOf(300 to L10n.t("5分", "5分", "5 min"), 600 to L10n.t("10分", "10分", "10 min"), 900 to L10n.t("15分", "15分", "15 min"),
            1800 to L10n.t("30分", "30分", "30 min"), 3600 to L10n.t("60分", "60分", "60 min"))
        sessionLimitButtons = if (portraitMode) {
            val firstLine = sessionEntries.take(2).associate { (sec, name) ->
                sec to sessionLimit.option(name) { EchoMuseRuntime.setSessionLimitSec(sec) }
            }
            val sessionSub = row("", divider = false)
            val secondLine = sessionEntries.drop(2).associate { (sec, name) ->
                sec to sessionSub.option(name) { EchoMuseRuntime.setSessionLimitSec(sec) }
            }
            firstLine + secondLine
        } else {
            sessionEntries.associate { (sec, name) ->
                sec to sessionLimit.option(name) { EchoMuseRuntime.setSessionLimitSec(sec) }
            }
        }
        // Silence auto-hangup: how long neither side talks
        // before the call ends by itself. Slider 3-120s, with
        // the far-right end meaning 切らない (0). A question
        // reply doubles the effective limit (service side).
        val silenceTimeout = row(L10n.t("靜音時結束", "無音で終了", "End on silence"))
        val silenceInitial = EchoMuseRuntime.state.value.silenceTimeoutSec
            .let { if (it == 0) 118 else (it - 3).coerceIn(0, 117) }
        val (silenceBar, silenceValue) = silenceTimeout.slider(
            0, 118, silenceInitial,
            format = { p -> if (p >= 118) L10n.t("永不結束", "切らない", "Never") else L10n.t("${p + 3}秒", "${p + 3}秒", "${p + 3}s") },
        ) { p ->
            EchoMuseRuntime.setSilenceTimeoutSec(if (p >= 118) 0 else p + 3)
        }
        silenceTimeoutSlider = silenceBar
        silenceTimeoutValue = silenceValue
        silenceBar.contentDescription = L10n.t("靜音多久後結束（秒）", "無音で終了までの秒数", "Seconds until silence ends the call")
        // Call caption text size: slider 50-200%.
        val captionScale = row(L10n.t("字幕大小", "字幕サイズ", "Caption size"))
        val (captionBar, captionValue) = captionScale.slider(
            EchoMuseRuntime.CAPTION_SCALE_MIN_PERCENT,
            EchoMuseRuntime.CAPTION_SCALE_MAX_PERCENT,
            EchoMuseRuntime.state.value.captionScalePercent,
            format = { p -> "$p%" },
        ) { p -> EchoMuseRuntime.setCaptionScalePercent(p) }
        captionScaleSlider = captionBar
        captionScaleValue = captionValue
        captionBar.contentDescription = L10n.t("字幕大小", "字幕サイズ", "Caption size")
        // Countdown frame: from how many seconds before the
        // silence hangup the perimeter frame appears (0 =
        // never), its stroke width, and its color.
        val frameLead = row(L10n.t("倒數邊框", "カウントダウン枠", "Countdown frame"))
        val (leadBar, leadValue) = frameLead.slider(
            0, EchoMuseRuntime.COUNTDOWN_FRAME_LEAD_MAX_SEC,
            EchoMuseRuntime.state.value.countdownFrameLeadSec,
            format = { p -> if (p == 0) L10n.t("不顯示", "出さない", "Off") else L10n.t("${p}秒前", "${p}秒前", "${p}s before") },
        ) { p -> EchoMuseRuntime.setCountdownFrameLeadSec(p) }
        frameLeadSlider = leadBar
        frameLeadValue = leadValue
        leadBar.contentDescription = L10n.t("倒數邊框顯示時機", "カウントダウン枠を出すタイミング", "When to show the countdown frame")
        val frameWidth = row(L10n.t("邊框粗細", "枠の太さ", "Frame width"))
        val (widthBar, widthValue) = frameWidth.slider(
            EchoMuseRuntime.COUNTDOWN_FRAME_WIDTH_MIN_DP,
            EchoMuseRuntime.COUNTDOWN_FRAME_WIDTH_MAX_DP,
            EchoMuseRuntime.state.value.countdownFrameWidthDp,
            format = { p -> "${p}dp" },
        ) { p -> EchoMuseRuntime.setCountdownFrameWidthDp(p) }
        frameWidthSlider = widthBar
        frameWidthValue = widthValue
        widthBar.contentDescription = L10n.t("倒數邊框粗細", "カウントダウン枠の太さ", "Countdown frame width")
        val frameColor = row(L10n.t("邊框顏色", "枠の色", "Frame color"))
        frameColorButtons = listOf(
            0xFFFFD38A.toInt() to L10n.t("黃", "黄", "Yellow"),
            0xFFF59E0B.toInt() to L10n.t("橙", "橙", "Orange"),
            0xFFEF4444.toInt() to L10n.t("紅", "赤", "Red"),
            0xFFF472B6.toInt() to L10n.t("粉紅", "ピンク", "Pink"),
            0xFF38BDF8.toInt() to L10n.t("藍", "青", "Blue"),
        ).associate { (color, name) ->
            color to frameColor.option(name, optPadCompact) {
                EchoMuseRuntime.setCountdownFrameColor(color)
            }.apply {
                setTextColor(ink)
                background = roundedBg(color, optRadius)
            }
        }
        kioskSwitch = android.widget.Switch(context).apply {
            contentDescription = L10n.t("永遠全螢幕", "常時全面", "Always full screen")
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setKioskEnabled(isChecked) }
        }
        row(L10n.t("永遠全螢幕", "常時全面", "Always full screen")).addView(kioskSwitch, switchW, switchH)
        boardSwitch = android.widget.Switch(context).apply {
            contentDescription = L10n.t("天氣・警報", "天気・警報", "Weather & alerts")
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setBoardEnabled(isChecked) }
        }
        row(L10n.t("天氣・警報", "天気・警報", "Weather & alerts")).addView(boardSwitch, switchW, switchH)
        // Board region: three list buttons (prefecture / forecast
        // area / municipality). Each tap opens a single-choice
        // list dialog (the old cycle-on-tap made reaching a far
        // prefecture dozens of taps); the weather board stays
        // empty until a region is selected.
        // Portrait keeps the prefecture and area buttons on the
        // label line and moves the municipality button to a
        // divider-less second line: with the longest stage names
        // all three in one row squeeze the label, the same crush
        // the destination / slideshow rows had. Landscape has the
        // width and keeps one line (verified on the real screen).
        val region = row(L10n.t("天氣地區", "天気の地域", "Weather region"))
        regionPrefButton = region.option("") { showBoardRegionPrefDialog() }.apply {
            contentDescription = L10n.t("地區・都道府縣", "地域・都道府県", "Region / prefecture")
        }
        regionAreaButton = region.option("") { showBoardRegionAreaDialog() }.apply {
            contentDescription = L10n.t("地區・預報區域", "地域・予報エリア", "Region / forecast area")
        }
        if (portraitMode) {
            val regionSub = row("", divider = false)
            regionCityButton = regionSub.option("") { showBoardRegionCityDialog() }.apply {
                contentDescription = L10n.t("地區・市町村", "地域・市町村", "Region / city")
            }
        } else {
            regionCityButton = region.option("") { showBoardRegionCityDialog() }.apply {
                contentDescription = L10n.t("地區・市町村", "地域・市町村", "Region / city")
            }
        }
        // Calendar card feeds (ICS addresses). The addresses are
        // secrets and live only in the on-device preferences; the
        // row shows just whether any are set. With none set (or no
        // events today/tomorrow) the standby calendar card is
        // completely hidden. The same row also opens the web setup
        // page: the device serves a small LAN page for a few
        // minutes so the ICS addresses can be pasted from a phone
        // or PC browser, and the PIN/QR/URL screen replaces the
        // settings overlay while the session runs.
        val calendar = row(L10n.t("行事曆", "カレンダー", "Calendar"))
        calendarStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        calendar.addView(calendarStatus)
        calendar.option(L10n.t("ICS 設定", "ICS設定", "ICS setup")) {
            overlay.visibility = View.GONE
            showCalendarInputDialog()
        }
        calendar.option(L10n.t("從 Web 設定", "Webから設定", "Set up via web")) {
            overlay.visibility = View.GONE
            webSetupQrShowLog = false
            EchoMuseRuntime.startWebSetup()
            webSetupOverlay.visibility = View.VISIBLE
        }
        // Calendar source: ICS feeds, the device's synced
        // calendars, or both merged (duplicates removed). Both
        // configurations stay in place whichever is selected.
        // Picking 端末/両方 asks for READ_CALENDAR right there —
        // a settings tap, never a startup dialog.
        val calendarSub = row("", divider = false)
        calendarSourceButtons = mapOf(
            CalendarSource.ICS to calendarSub.option("ICS", optPadCompact) {
                EchoMuseRuntime.setCalendarSource(CalendarSource.ICS)
            },
            CalendarSource.DEVICE to calendarSub.option(L10n.t("裝置", "端末", "Device"), optPadCompact) {
                EchoMuseRuntime.setCalendarSource(CalendarSource.DEVICE)
                requestCalendarPermissionIfNeeded()
            },
            CalendarSource.BOTH to calendarSub.option(L10n.t("兩者", "両方", "Both"), optPadCompact) {
                EchoMuseRuntime.setCalendarSource(CalendarSource.BOTH)
                requestCalendarPermissionIfNeeded()
            },
        )
        calendarPermissionButton = calendarSub.option(L10n.t("裝置權限", "端末の許可", "Device permission"), optPadCompact) {
            requestCalendarPermissionIfNeeded()
        }
        // Destination side chat. The row shows only the label
        // and the saved-entry count — the chat IDs themselves
        // stay in the preferences and appear only inside the
        // editors (these dialogs / the authenticated web page).
        // 切替 cycles main → each saved entry → main; 新規作成
        // creates a destination on the spot — fresh ID, fixed
        // label, no input (the chat is named later in the Muse
        // app); 編集 opens the ID + label editor.
        val dest = row(L10n.t("目標聊天室", "宛先チャット", "Destination chat"))
        destStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        if (portraitMode) {
            // Portrait: status + three buttons do not fit beside
            // the label (the label was squeezed until it wrapped
            // mid-word), so the buttons take a divider-less
            // second line, like the wake / pairing groups.
            dest.addView(destStatus)
            val destSub = row("", divider = false)
            destSub.option(L10n.t("切換", "切替", "Switch"), optPadCompact) { EchoMuseRuntime.cycleDestination() }
            destSub.option(L10n.t("新增", "新規作成", "New"), optPadCompact) { EchoMuseRuntime.generateDestinationWithFixedLabel() }
            destSub.option(L10n.t("編輯", "編集", "Edit"), optPadCompact) {
                overlay.visibility = View.GONE
                showDestinationInputDialog()
            }
            destSub.option(L10n.t("刪除", "削除", "Delete"), optPadCompact) { showDestinationDeleteDialog() }
        } else {
            dest.addView(destStatus)
            dest.option(L10n.t("切換", "切替", "Switch"), optPadCompact) { EchoMuseRuntime.cycleDestination() }
            dest.option(L10n.t("新增", "新規作成", "New"), optPadCompact) { EchoMuseRuntime.generateDestinationWithFixedLabel() }
            dest.option(L10n.t("編輯", "編集", "Edit"), optPadCompact) {
                overlay.visibility = View.GONE
                showDestinationInputDialog()
            }
            dest.option(L10n.t("刪除", "削除", "Delete"), optPadCompact) { showDestinationDeleteDialog() }
        }
        // Background slideshow. Photos are added from the web
        // setup page; from here they can be pinned to one photo
        // or deleted, and the transition pattern chosen.
        val slideshow = row(L10n.t("背景照片", "背景写真", "Background photos"))
        slideshowStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        if (portraitMode) {
            // Portrait: four buttons beside the label squeezed
            // the label to zero width (only the status stayed
            // visible) and pushed the last button off the row's
            // right edge. The buttons take a divider-less second
            // line with compact padding, like the other portrait
            // two-line groups.
            slideshow.addView(slideshowStatus)
            val slideSub = row("", divider = false)
            slideSub.option(L10n.t("固定", "固定", "Pin"), optPadCompact) { showSlideshowPinDialog() }
            slideSub.option(L10n.t("刪除", "削除", "Delete"), optPadCompact) { showSlideshowDeleteDialog() }
            transitionButton = slideSub.option("", optPadCompact) {
                EchoMuseRuntime.cycleSlideshowTransition()
            }.apply {
                contentDescription = L10n.t("切換效果", "切り替えパターン", "Transition")
            }
            slideSub.option(L10n.t("從 Web 新增", "Webから追加", "Add via web"), optPadCompact) {
                overlay.visibility = View.GONE
                webSetupQrShowLog = false
                EchoMuseRuntime.startWebSetup()
                webSetupOverlay.visibility = View.VISIBLE
            }
        } else {
            slideshow.addView(slideshowStatus)
            slideshow.option(L10n.t("固定", "固定", "Pin")) { showSlideshowPinDialog() }
            slideshow.option(L10n.t("刪除", "削除", "Delete")) { showSlideshowDeleteDialog() }
            transitionButton = slideshow.option("") { EchoMuseRuntime.cycleSlideshowTransition() }.apply {
                contentDescription = L10n.t("切換效果", "切り替えパターン", "Transition")
            }
            slideshow.option(L10n.t("從 Web 新增", "Webから追加", "Add via web")) {
                overlay.visibility = View.GONE
                webSetupQrShowLog = false
                EchoMuseRuntime.startWebSetup()
                webSetupOverlay.visibility = View.VISIBLE
            }
        }
        // Camera / security settings (layout28), grouped by
        // prefix so the three systems read clearly:
        //   通常撮影: quality only (the in-room 「撮って」)
        //   遠隔撮影: quality + burst count + interval (stored
        //     for the future remote command)
        //   防犯連写: quality + burst count + interval, then
        //     the security-mode numbers (start delay, alarm,
        //     sensitivity, cooldown, daily send cap).
        // Quality rows are compact chips with the selected
        // step's size estimate beside them; counts/intervals
        // and the security numbers are sliders (owner
        // preference for free adjustment). Interval sliders
        // step in 0.5s units (progress 1..20 = 0.5..10.0s).
        row(L10n.t("鏡頭・防盜", "カメラ・防犯", "Camera & security"))
        val photoQualityRow = row(L10n.t("拍攝畫質", "撮影画質", "Photo quality"))
        photoQualityHint = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        photoQualityRow.addView(photoQualityHint)
        photoQualityButtons = PhotoQuality.entries.associateWith { quality ->
            photoQualityRow.option(quality.displayLabel, optPadCompact) {
                EchoMuseRuntime.setPhotoQuality(quality)
            }
        }
        // layout34: read the destination chat's reply to a
        // normal snapshot photo aloud on the device.
        photoReplySpeechSwitch = android.widget.Switch(context).apply {
            contentDescription = L10n.t("朗讀照片回覆", "写真の返事の読み上げ", "Read photo replies aloud")
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setPhotoReplySpeechEnabled(isChecked) }
        }
        row(L10n.t("朗讀照片回覆", "写真の返事の読み上げ", "Read photo replies aloud")).addView(photoReplySpeechSwitch, switchW, switchH)
        val remoteQualityRow = row(L10n.t("遠端畫質", "遠隔画質", "Remote quality"))
        remotePhotoQualityHint = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        remoteQualityRow.addView(remotePhotoQualityHint)
        remotePhotoQualityButtons = PhotoQuality.entries.associateWith { quality ->
            remoteQualityRow.option(quality.displayLabel, optPadCompact) {
                EchoMuseRuntime.setRemotePhotoQuality(quality)
            }
        }
        val remoteCountRow = row(L10n.t("遠端連拍張數", "遠隔連写枚数", "Remote burst count"))
        val (remoteCountBar, remoteCountVal) = remoteCountRow.slider(
            EchoMuseRuntime.BURST_COUNT_MIN,
            EchoMuseRuntime.BURST_COUNT_MAX,
            EchoMuseRuntime.state.value.remoteBurstCount,
            format = { p -> L10n.t("${p} 張", "${p} 枚", "$p") },
        ) { p -> EchoMuseRuntime.setRemoteBurstCount(p) }
        remoteBurstCountSlider = remoteCountBar
        remoteBurstCountValue = remoteCountVal
        remoteCountBar.contentDescription = L10n.t("遠端連拍張數", "遠隔連写枚数", "Remote burst count")
        val remoteIntervalRow = row(L10n.t("遠端拍攝間隔", "遠隔撮影間隔", "Remote interval"))
        val (remoteIntervalBar, remoteIntervalVal) = remoteIntervalRow.slider(
            1, 20,
            (EchoMuseRuntime.state.value.remoteBurstIntervalTenths / 5).coerceIn(1, 20),
            format = { p -> "${p / 2}.${if (p % 2 == 0) 0 else 5}" + L10n.t("秒", "秒", "s") },
        ) { p -> EchoMuseRuntime.setRemoteBurstIntervalTenths(p * 5) }
        remoteBurstIntervalSlider = remoteIntervalBar
        remoteBurstIntervalValue = remoteIntervalVal
        remoteIntervalBar.contentDescription = L10n.t("遠端拍攝間隔", "遠隔撮影間隔", "Remote interval")
        val burstQualityRow = row(L10n.t("防盜連拍畫質", "防犯連写画質", "Security burst quality"))
        burstPhotoQualityHint = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        burstQualityRow.addView(burstPhotoQualityHint)
        burstPhotoQualityButtons = PhotoQuality.entries.associateWith { quality ->
            burstQualityRow.option(quality.displayLabel, optPadCompact) {
                EchoMuseRuntime.setBurstPhotoQuality(quality)
            }
        }
        val burstCountRow = row(L10n.t("防盜連拍張數", "防犯連写枚数", "Security burst count"))
        val (burstCountBar, burstCountVal) = burstCountRow.slider(
            EchoMuseRuntime.BURST_COUNT_MIN,
            EchoMuseRuntime.BURST_COUNT_MAX,
            EchoMuseRuntime.state.value.burstCount,
            format = { p -> L10n.t("${p} 張", "${p} 枚", "$p") },
        ) { p -> EchoMuseRuntime.setBurstCount(p) }
        burstCountSlider = burstCountBar
        burstCountValue = burstCountVal
        burstCountBar.contentDescription = L10n.t("防盜連拍張數", "防犯連写枚数", "Security burst count")
        val burstIntervalRow = row(L10n.t("防盜拍攝間隔", "防犯撮影間隔", "Security interval"))
        val (burstIntervalBar, burstIntervalVal) = burstIntervalRow.slider(
            1, 20,
            (EchoMuseRuntime.state.value.burstIntervalTenths / 5).coerceIn(1, 20),
            format = { p -> "${p / 2}.${if (p % 2 == 0) 0 else 5}" + L10n.t("秒", "秒", "s") },
        ) { p -> EchoMuseRuntime.setBurstIntervalTenths(p * 5) }
        burstIntervalSlider = burstIntervalBar
        burstIntervalValue = burstIntervalVal
        burstIntervalBar.contentDescription = L10n.t("防盜拍攝間隔", "防犯撮影間隔", "Security interval")
        val securityDelayRow = row(L10n.t("防盜啟動等待", "防犯開始待ち", "Security start delay"))
        val (delayBar, delayVal) = securityDelayRow.slider(
            0, EchoMuseRuntime.SECURITY_START_DELAY_MAX_MIN,
            EchoMuseRuntime.state.value.securityStartDelayMin,
            format = { p -> if (p == 0) L10n.t("立即", "すぐ", "Now") else L10n.t("${p} 分鐘後", "${p} 分後", "in ${p} min") },
        ) { p -> EchoMuseRuntime.setSecurityStartDelayMin(p) }
        securityDelaySlider = delayBar
        securityDelayValue = delayVal
        delayBar.contentDescription = L10n.t("防盜模式啟動前等待時間", "防犯モード開始までの待ち時間", "Wait before security mode starts")
        securityAlarmSwitch = android.widget.Switch(context).apply {
            contentDescription = L10n.t("防盜警報語音", "防犯警報音声", "Security alarm voice")
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setSecurityAlarmEnabled(isChecked) }
        }
        row(L10n.t("防盜警報語音", "防犯警報音声", "Security alarm voice")).addView(securityAlarmSwitch, switchW, switchH)
        val sensitivityRow = row(L10n.t("偵測靈敏度", "検知感度", "Motion sensitivity"))
        val (sensBar, sensVal) = sensitivityRow.slider(
            EchoMuseRuntime.SECURITY_SENSITIVITY_MIN,
            EchoMuseRuntime.SECURITY_SENSITIVITY_MAX,
            EchoMuseRuntime.state.value.securitySensitivity,
            format = { p -> "$p" },
        ) { p -> EchoMuseRuntime.setSecuritySensitivity(p) }
        securitySensitivitySlider = sensBar
        securitySensitivityValue = sensVal
        sensBar.contentDescription = L10n.t("移動偵測靈敏度", "動体検知の感度", "Motion detection sensitivity")
        val cooldownRow = row(L10n.t("偵測冷卻時間", "検知クールダウン", "Detection cooldown"))
        val (cooldownBar, cooldownVal) = cooldownRow.slider(
            1, 60,
            (EchoMuseRuntime.state.value.securityCooldownSec / 10).coerceIn(1, 60),
            format = { p ->
                val sec = p * 10
                if (sec < 60) L10n.t("${sec}秒", "${sec}秒", "${sec}s")
                else if (sec % 60 == 0) L10n.t("${sec / 60} 分鐘", "${sec / 60} 分", "${sec / 60} min")
                else L10n.t("${sec / 60} 分 ${sec % 60} 秒", "${sec / 60}分${sec % 60}秒", "${sec / 60}m ${sec % 60}s")
            },
        ) { p -> EchoMuseRuntime.setSecurityCooldownSec(p * 10) }
        securityCooldownSlider = cooldownBar
        securityCooldownValue = cooldownVal
        cooldownBar.contentDescription = L10n.t("偵測冷卻時間", "検知クールダウン", "Detection cooldown")
        val dailyLimitRow = row(L10n.t("每日傳送上限", "送信上限／日", "Daily send limit"))
        val (limitBar, limitVal) = dailyLimitRow.slider(
            1, 50,
            (EchoMuseRuntime.state.value.securityDailyLimit / 10).coerceIn(1, 50),
            format = { p -> L10n.t("${p * 10} 張", "${p * 10} 枚", "${p * 10}") },
        ) { p -> EchoMuseRuntime.setSecurityDailyLimit(p * 10) }
        securityDailyLimitSlider = limitBar
        securityDailyLimitValue = limitVal
        limitBar.contentDescription = L10n.t("防盜照片每日傳送上限", "防犯写真の1日の送信上限", "Max security photos per day")
        // layout33: night-mode auto schedule — automation
        // switch plus start/end time pickers. A manual night
        // toggle wins until the next scheduled edge.
        nightScheduleSwitch = android.widget.Switch(context).apply {
            contentDescription = L10n.t("夜間模式自動切換", "夜間モード自動切替", "Night mode schedule")
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setNightScheduleEnabled(isChecked) }
        }
        row(L10n.t("夜間模式自動切換", "夜間モード自動切替", "Night mode schedule")).addView(nightScheduleSwitch, switchW, switchH)
        fun nightTimeText(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)
        val nightStartRow = row(L10n.t("夜間開始時間", "夜間開始時刻", "Night start time"))
        nightStartButton = nightStartRow.option(
            nightTimeText(EchoMuseRuntime.state.value.nightStartMin),
        ) {
            val cur = EchoMuseRuntime.state.value.nightStartMin
            android.app.TimePickerDialog(
                this@MainActivity,
                { _, h, m -> EchoMuseRuntime.setNightStartMin(h * 60 + m) },
                cur / 60, cur % 60, true,
            ).show()
        }
        val nightEndRow = row(L10n.t("夜間結束時間", "夜間終了時刻", "Night end time"))
        nightEndButton = nightEndRow.option(
            nightTimeText(EchoMuseRuntime.state.value.nightEndMin),
        ) {
            val cur = EchoMuseRuntime.state.value.nightEndMin
            android.app.TimePickerDialog(
                this@MainActivity,
                { _, h, m -> EchoMuseRuntime.setNightEndMin(h * 60 + m) },
                cur / 60, cur % 60, true,
            ).show()
        }
        // Detection log: the settings list's last row. The
        // recording itself is always on (there is no toggle);
        // the row shows the current size against the cap and
        // opens the viewer. Downloads live on the web setup
        // screen (the viewer's QR button leads there).
        val detLog = row(L10n.t("偵測紀錄", "検知ログ", "Detection log"))
        detectionLogStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        detLog.addView(detectionLogStatus)
        detLog.option(L10n.t("查看", "見る", "View")) { showDetectionLog() }
        // Version readout (layout30): the very last settings
        // row, so the owner can tell at a glance which build
        // is installed after an update.
        val versionRow = row(L10n.t("版本", "バージョン", "Version"))
        versionRow.addView(
            label("${BuildConfig.VERSION_NAME}（code ${BuildConfig.VERSION_CODE}）", statusSize).apply {
                setTextColor(0xFFB4C1DF.toInt())
            },
        )
        // Exit button (layout35): centered on its own line at
        // the very bottom of settings, so the owner can stop
        // the app cleanly before an overwrite install instead
        // of updating it while it runs (which could show a
        // spurious "install failed" toast). Confirmation first
        // to prevent mis-taps.
        val exitY = firstRowY + rowIndex * rowPitch
        val exitW = if (portraitMode) spx(520) else 300
        val exitH = if (portraitMode) spx(96) else 44
        val exitButton = label(L10n.t("結束 App", "アプリを終了", "Quit app"), optTextSize, true).apply {
            gravity = Gravity.CENTER
            setTextColor(0xFFFFB4A2.toInt())
            background = roundedBg(0x22FF6B4A, optRadius, 0x66FF6B4A, 1)
            contentDescription = L10n.t("結束 App", "アプリを終了", "Quit app")
            setOnClickListener { confirmExitApp() }
        }
        content.place(exitButton, (canvasW - exitW) / 2, exitY, exitW, exitH)
    }

    /** Confirmation + clean exit (layout35). Unpins the task
     *  first when screen-pinned (kiosk mode), stops call /
     *  security / preview via the runtime, stops the
     *  foreground service, and finishes. Pairing/settings stay
     *  on disk, so relaunching works as usual. */
    private fun confirmExitApp() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L10n.t("要結束 App 嗎？", "アプリを終了しますか？", "Quit the app?"))
            .setMessage(
                L10n.t("通話和防盜模式也會停止。\n", "通話や防犯モードも止まります。\n", "Calls and security mode will also stop.\n") +
                    L10n.t("配對和設定不會消失，重新開啟即可照常使用。\n", "ペアリングや設定は消えないので、もう一度開けばいつも通り使えます。\n", "Pairing and settings are kept, so reopening works as usual.\n") +
                    L10n.t("更新（覆蓋安裝）前先結束會比較安心。", "アップデート（上書きインストール）の前に終了しておくと安心です。", "Quitting before an update (overinstall) is safer."),
            )
            .setNegativeButton(L10n.t("取消", "やめる", "Cancel"), null)
            .setPositiveButton(L10n.t("結束", "終了する", "Quit")) { _, _ ->
                try {
                    val am = getSystemService(ActivityManager::class.java)
                    if (am != null &&
                        am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
                    ) {
                        stopLockTask()
                    }
                } catch (_: Exception) {
                }
                EchoMuseRuntime.shutdownForExit()
                try {
                    stopService(Intent(this, EchoMuseService::class.java))
                } catch (_: Exception) {
                }
                finishAndRemoveTask()
                // Give cleanup a moment, then end the process so
                // nothing keeps running during the update.
                android.os.Handler(mainLooper).postDelayed({
                    android.os.Process.killProcess(android.os.Process.myPid())
                }, 400L)
            }
            .show()
    }

    /** The settings row's size readout for the detection
     *  log: current size against the 512 KB cap. */
    private fun detectionLogSizeText(bytes: Long): String {
        val kb = (bytes + 1023) / 1024
        return "${kb} KB / 512 KB"
    }

    /** Opens the detection log viewer with the current log
     *  content, newest first (the file itself stays oldest
     *  first; DetectionLogPolicy.displayText does the flip). */
    private fun showDetectionLog() {
        val text = EchoMuseRuntime.detectionLogText()
        detectionLogTextView.text =
            if (text.isBlank()) L10n.t("（尚無紀錄）", "（まだ記録がありません）", "(No log entries yet)")
            else jp.nuits.echomuse.board.DetectionLogPolicy.displayText(text)
        detectionLogOverlay.visibility = View.VISIBLE
    }

    /** The detection log viewer: title + close, a scrollable
     *  monospace text area, and a footer with the QR-download
     *  button (which starts a web setup session and shows
     *  that screen with the log-download QR up). */
    private fun buildDetectionLogOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF11172E.toInt())
        visibility = View.GONE
        isClickable = true
        val dm = resources.displayMetrics
        val pu = if (portraitMode) dm.widthPixels / 1080f else 1f
        fun spx(v: Int): Int = if (portraitMode) (v * pu).toInt() else v
        val canvasW = if (portraitMode) dm.widthPixels else 960
        val marginX = if (portraitMode) spx(56) else 40
        val titleSize = if (portraitMode) spx(52) else 30
        place(label(L10n.t("偵測紀錄", "検知ログ", "Detection log"), titleSize, true).apply { gravity = Gravity.CENTER_VERTICAL },
            marginX, if (portraitMode) spx(48) else 28, if (portraitMode) spx(500) else 300,
            if (portraitMode) spx(84) else 54)
        if (portraitMode) {
            place(
                centeredIconButton(R.drawable.ic_close, L10n.t("關閉", "閉じる", "Close"), spx(44), spx(48).toFloat()) {
                    overlay.visibility = View.GONE
                },
                canvasW - marginX - spx(96), spx(42), spx(96), spx(96),
            )
        } else {
            place(roundButton(R.drawable.ic_close, L10n.t("關閉", "閉じる", "Close")) { overlay.visibility = View.GONE }, 866, 28, 54, 54)
        }
        detectionLogTextView = TextView(context).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_PX, if (portraitMode) spx(30).toFloat() else 15f)
            setTextColor(Color.WHITE)
            gravity = Gravity.START
            setPadding(if (portraitMode) spx(24) else 12, 8, 12, 8)
        }
        val scroll = ScrollView(context)
        scroll.addView(
            detectionLogTextView,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
        )
        if (portraitMode) {
            place(scroll, marginX, spx(176), canvasW - marginX * 2, spx(1460))
            place(label(L10n.t("依最新順序顯示（持續記錄中・上限 512KB）", "新しい順に表示しています（記録は常時ON・上限512KB）", "Newest first (always recording, 512KB cap)"), spx(34)).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFFB4C1DF.toInt())
            }, marginX, spx(1660), canvasW - marginX * 2, spx(56))
            place(label(L10n.t("用 QR 下載", "QRでダウンロード", "Download via QR"), spx(40), true).apply {
                setTextColor(ink)
                background = roundedBg(mint, spx(38).toFloat())
                setOnClickListener { openLogDownloadQr() }
            }, marginX, spx(1750), canvasW - marginX * 2, spx(84))
        } else {
            place(scroll, marginX, 96, canvasW - marginX * 2, 292)
            place(label(L10n.t("依最新順序顯示（持續記錄中・上限 512KB）", "新しい順に表示しています（記録は常時ON・上限512KB）", "Newest first (always recording, 512KB cap)"), 16).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFFB4C1DF.toInt())
            }, marginX, 400, 560, 40)
            place(label(L10n.t("用 QR 下載", "QRでダウンロード", "Download via QR"), 17, true).apply {
                setTextColor(ink)
                background = roundedBg(mint, 24f)
                setOnClickListener { openLogDownloadQr() }
            }, 640, 398, 280, 48)
        }
    }

    /** From the log viewer to the web setup screen, with the
     *  QR switched to the detection-log download: one scan of
     *  that QR downloads the log (the URL carries the
     *  session's download-only token; no PIN step). */
    private fun openLogDownloadQr() {
        detectionLogOverlay.visibility = View.GONE
        settingsOverlay.visibility = View.GONE
        webSetupQrShowLog = true
        EchoMuseRuntime.startWebSetup()
        webSetupOverlay.visibility = View.VISIBLE
    }

    /** The web setup screen: while a web setup session runs, this
     *  replaces everything else and shows the session's PIN, the
     *  access URL as text (for typing into a PC browser) and a QR
     *  code of the URL only (for a phone). The PIN never appears
     *  on the standby screen. Closing the screen stops the server. */
    private fun buildWebSetupOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF11172E.toInt())
        visibility = View.GONE
        isClickable = true
        val dm = resources.displayMetrics
        val pu = if (portraitMode) dm.widthPixels / 1080f else 1f
        fun spx(v: Int): Int = if (portraitMode) (v * pu).toInt() else v
        val canvasW = if (portraitMode) dm.widthPixels else 960
        val marginX = if (portraitMode) spx(56) else 40
        val titleSize = if (portraitMode) spx(52) else 30
        place(label(L10n.t("Web 設定頁面", "Web設定ページ", "Web setup page"), titleSize, true).apply { gravity = Gravity.CENTER_VERTICAL },
            marginX, if (portraitMode) spx(48) else 28, if (portraitMode) spx(500) else 300,
            if (portraitMode) spx(84) else 54)
        if (portraitMode) {
            place(
                centeredIconButton(R.drawable.ic_close, L10n.t("關閉", "閉じる", "Close"), spx(44), spx(48).toFloat()) {
                    EchoMuseRuntime.stopWebSetup()
                    overlay.visibility = View.GONE
                },
                canvasW - marginX - spx(96), spx(42), spx(96), spx(96),
            )
        } else {
            place(roundButton(R.drawable.ic_close, L10n.t("關閉", "閉じる", "Close")) {
                EchoMuseRuntime.stopWebSetup()
                overlay.visibility = View.GONE
            }, 866, 28, 54, 54)
        }
        val noteText = L10n.t("請在連到同一個 Wi-Fi 的手機或電腦瀏覽器開啟 URL，並輸入 PIN。PIN 只會顯示在這個畫面。", "同じWi-FiにつながったスマホやPCのブラウザでURLを開き、PINを入力してください。PINはこの画面だけに表示されます。", "Open the URL in a browser on the same Wi-Fi and enter the PIN. The PIN is shown only on this screen.")
        if (portraitMode) {
            val qrSize = spx(600)
            webSetupQrPx = qrSize
            webSetupQrView = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
            place(webSetupQrView, (canvasW - qrSize) / 2, spx(220), qrSize, qrSize)
            place(label("PIN", spx(40)).apply { setTextColor(0xFFB4C1DF.toInt()) },
                0, spx(880), canvasW, spx(56))
            webSetupPinText = label("", spx(120), true)
            place(webSetupPinText, 0, spx(946), canvasW, spx(150))
            webSetupUrlCaption = label(L10n.t("存取用 URL", "アクセス用URL", "Access URL"), spx(40)).apply { setTextColor(0xFFB4C1DF.toInt()) }
            place(webSetupUrlCaption, 0, spx(1130), canvasW, spx(56))
            webSetupUrlText = label("", spx(44)).apply { typeface = Typeface.MONOSPACE }
            place(webSetupUrlText, 0, spx(1196), canvasW, spx(64))
            webSetupRemainText = label("", spx(44))
            place(webSetupRemainText, 0, spx(1300), canvasW, spx(64))
            webSetupScreenStatus = label("", spx(40)).apply { setTextColor(mint) }
            place(webSetupScreenStatus, 0, spx(1390), canvasW, spx(60))
            webSetupQrToggle = label("", spx(36), true).apply {
                background = roundedBg(0x12FFFFFF, spx(38).toFloat(), 0x2BFFFFFF, 1)
                setOnClickListener { toggleWebSetupQr() }
            }
            place(webSetupQrToggle, marginX, spx(1470), canvasW - marginX * 2, spx(76))
            place(label(noteText, spx(34)).apply { setTextColor(0xFF94A3B8.toInt()) },
                marginX, spx(1590), canvasW - marginX * 2, spx(130))
        } else {
            webSetupQrPx = 264
            webSetupQrView = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
            place(webSetupQrView, 56, 120, 264, 264)
            place(label("PIN", 20).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFFB4C1DF.toInt())
            }, 380, 108, 200, 30)
            webSetupPinText = label("", 68, true).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
            place(webSetupPinText, 380, 138, 520, 88)
            webSetupUrlCaption = label(L10n.t("存取用 URL", "アクセス用URL", "Access URL"), 20).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFFB4C1DF.toInt())
            }
            place(webSetupUrlCaption, 380, 238, 300, 30)
            webSetupUrlText = label("", 23).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                typeface = Typeface.MONOSPACE
            }
            place(webSetupUrlText, 380, 270, 540, 40)
            webSetupRemainText = label("", 24).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
            place(webSetupRemainText, 380, 326, 300, 36)
            webSetupScreenStatus = label("", 22).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(mint)
            }
            place(webSetupScreenStatus, 380, 366, 400, 34)
            webSetupQrToggle = label("", 15, true).apply {
                background = roundedBg(0x12FFFFFF, 22f, 0x2BFFFFFF, 1)
                setOnClickListener { toggleWebSetupQr() }
            }
            place(webSetupQrToggle, 692, 320, 228, 44)
            place(label(noteText, 16).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFF94A3B8.toInt())
            }, 56, 404, 850, 56)
        }
    }

    /** Renders a QR code of [text] (with its quiet zone) into a
     *  bitmap of about [targetPx] pixels square. */
    private fun qrBitmap(text: String, targetPx: Int): Bitmap {
        val modules = QrCode.encodeText(text)
        val n = modules.size
        val quiet = 4
        val scale = maxOf(1, targetPx / (n + quiet * 2))
        val size = (n + quiet * 2) * scale
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val canvas = Canvas(bmp)
        val paint = Paint().apply { color = Color.BLACK }
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (modules[y][x]) {
                    canvas.drawRect(
                        ((x + quiet) * scale).toFloat(), ((y + quiet) * scale).toFloat(),
                        ((x + quiet + 1) * scale).toFloat(), ((y + quiet + 1) * scale).toFloat(),
                        paint,
                    )
                }
            }
        }
        return bmp
    }

    /** Flips the web setup screen's QR between the access
     *  URL and the detection-log download URL. */
    private fun toggleWebSetupQr() {
        webSetupQrShowLog = !webSetupQrShowLog
        renderWebSetup(EchoMuseRuntime.state.value)
    }

    private fun renderWebSetup(st: EchoMuseUiState) {
        if (!::webSetupOverlay.isInitialized) return
        webSetupScreenStatus.text = st.webSetupStatusText
        if (st.webSetupActive) {
            webSetupPinText.text = st.webSetupPin
            // Two QR modes: the access URL (the PIN flow), and
            // the detection-log download URL, which carries
            // the session's download-only token — the token
            // itself is never printed as text, only encoded in
            // the QR.
            val logMode = webSetupQrShowLog && st.webSetupLogUrl.isNotEmpty()
            val qrText = if (logMode) st.webSetupLogUrl else st.webSetupUrl
            webSetupUrlCaption.text = if (logMode) L10n.t("下載偵測紀錄", "検知ログのダウンロード", "Detection log download") else L10n.t("存取用 URL", "アクセス用URL", "Access URL")
            webSetupUrlText.text =
                if (logMode) L10n.t("掃描 QR 即可下載", "QRを読み取るとダウンロードできます", "Scan the QR code to download") else st.webSetupUrl
            webSetupQrToggle.text = if (logMode) L10n.t("顯示存取用 QR", "アクセス用QRを表示", "Show access QR") else L10n.t("顯示偵測紀錄 QR", "検知ログのQRを表示", "Show log QR")
            val sec = st.webSetupRemainingSec
            webSetupRemainText.text = L10n.t("剩餘 %d:%02d", "残り %d:%02d", "%d:%02d left").format(sec / 60, sec % 60)
            if (qrText.isNotEmpty() && webSetupQrForText != qrText) {
                webSetupQrForText = qrText
                try {
                    webSetupQrView.setImageBitmap(qrBitmap(qrText, webSetupQrPx))
                } catch (e: Exception) {
                    EchoMuseRuntime.diagLog("Diag: WebSetup QR failed: " + e.message)
                }
            }
        } else {
            // The session is over: the PIN and URL are dead, so the
            // screen keeps only the outcome line.
            webSetupRemainText.text = ""
            webSetupPinText.text = "------"
            webSetupQrShowLog = false
        }
    }

    private fun showTokenInputDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val counterText = TextView(this).apply {
            text = L10n.t("0 / 48 字元（開頭 mgst_）", "0 / 48 文字（先頭 mgst_）", "0 / 48 chars (starts with mgst_)")
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = EditText(this).apply {
            hint = "mgst_..."
            setText("mgst_")
            setSelection(text.length)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val str = s?.toString()?.trim() ?: ""
                    val ok = GadgetStateStore.isValidSdkToken(str)
                    counterText.text = if (ok) L10n.t("${str.length} / 48 字元 ✓ 格式有效", "${str.length} / 48 文字 ✓ 有効な形式", "${str.length} / 48 chars ✓ valid format") else L10n.t("${str.length} / 48 字元", "${str.length} / 48 文字", "${str.length} / 48 chars")
                    counterText.setTextColor(if (ok) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
                }
            })
        }
        container.addView(counterText)
        container.addView(input)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L10n.t("輸入 Muse Gadget SDK Token", "Muse Gadget SDKトークンを入力", "Enter Muse Gadget SDK token"))
            .setView(container)
            .setPositiveButton(L10n.t("儲存", "保存", "Save")) { _, _ ->
                val res = EchoMuseRuntime.setSdkToken(input.text.toString())
                if (res.isFailure) {
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(L10n.t("Token 格式錯誤", "トークン形式エラー", "Token format error"))
                        .setMessage(res.exceptionOrNull()?.message ?: L10n.t("Token 無效", "無効なトークンです", "Invalid token"))
                        .setPositiveButton(L10n.t("重新輸入", "再入力", "Retry")) { _, _ -> showTokenInputDialog() }
                        .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
                        .show()
                }
            }
            .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
            .show()
    }

    /** ICS address editor for the standby calendar card. The
     *  addresses are secrets (anyone holding one can read that
     *  calendar): they are stored only in the on-device preferences
     *  and are never written to code, logs, or the repository. */
    private fun showCalendarInputDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val note = TextView(this).apply {
            text = L10n.t(
                "請貼上要顯示的行事曆 ICS 網址，一行一個（僅限 https，最多 ${IcsFeedPolicy.MAX_URL_LINES} 個、每個 ${IcsFeedPolicy.MAX_URL_LINE_CHARS} 字元・合計 ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS} 字元以內）。會顯示今天和明天的行程。",
                "表示したいカレンダーのICSアドレスを、1行に1つ貼ってください（httpsのみ、最大${IcsFeedPolicy.MAX_URL_LINES}件、1件${IcsFeedPolicy.MAX_URL_LINE_CHARS}文字・合計${IcsFeedPolicy.MAX_URL_TOTAL_CHARS}文字まで）。今日と明日の予定を表示します。",
                "Paste the calendar ICS addresses to show, one per line (https only, up to ${IcsFeedPolicy.MAX_URL_LINES} addresses, ${IcsFeedPolicy.MAX_URL_LINE_CHARS} chars each, ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS} total). Today's and tomorrow's events are shown.",
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = EditText(this).apply {
            hint = "https://example.com/calendar/basic.ics"
            setText(EchoMuseRuntime.calendarIcsUrlsText())
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            minLines = 3
            maxLines = 6
        }
        val counter = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        fun rejectMessage(reason: IcsUrlReject): String = when (reason) {
            IcsUrlReject.NOT_HTTPS -> L10n.t("只能使用 https 網址", "httpsのアドレスだけ使えます", "Only https addresses")
            IcsUrlReject.HAS_USER_INFO -> L10n.t("不能使用包含驗證資訊的網址", "認証情報を含むアドレスは使えません", "Addresses with credentials are not allowed")
            IcsUrlReject.MALFORMED -> L10n.t("網址格式不正確", "アドレスの形式が正しくありません", "Malformed address")
            IcsUrlReject.NON_PUBLIC_HOST -> L10n.t("不能使用私人網址", "プライベートアドレスは使えません", "Private addresses are not allowed")
            IcsUrlReject.TOO_MANY_LINES -> L10n.t("最多 ${IcsFeedPolicy.MAX_URL_LINES} 個", "最大${IcsFeedPolicy.MAX_URL_LINES}件まで", "Up to ${IcsFeedPolicy.MAX_URL_LINES} addresses")
            IcsUrlReject.LINE_TOO_LONG -> L10n.t("每個最多 ${IcsFeedPolicy.MAX_URL_LINE_CHARS} 字元", "1件${IcsFeedPolicy.MAX_URL_LINE_CHARS}文字まで", "Up to ${IcsFeedPolicy.MAX_URL_LINE_CHARS} chars each")
            IcsUrlReject.TOTAL_TOO_LONG -> L10n.t("合計最多 ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS} 字元", "合計${IcsFeedPolicy.MAX_URL_TOTAL_CHARS}文字まで", "Up to ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS} chars total")
        }
        fun refreshCounter() {
            val text = input.text.toString()
            val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            val total = lines.sumOf { it.length }
            when (val v = validateCalendarUrlsText(text)) {
                is IcsUrlsValidation.Ok -> {
                    counter.text = L10n.t(
                        "剩餘 ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS - total} 字元（${lines.size} / ${IcsFeedPolicy.MAX_URL_LINES} 個）",
                        "残り${IcsFeedPolicy.MAX_URL_TOTAL_CHARS - total}文字（${lines.size} / ${IcsFeedPolicy.MAX_URL_LINES}件）",
                        "${IcsFeedPolicy.MAX_URL_TOTAL_CHARS - total} chars left (${lines.size} / ${IcsFeedPolicy.MAX_URL_LINES})",
                    )
                    counter.setTextColor(0xFF94A3B8.toInt())
                }
                is IcsUrlsValidation.Ng -> {
                    counter.text = rejectMessage(v.reason)
                    counter.setTextColor(0xFFFF949A.toInt())
                }
            }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                refreshCounter()
            }

            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        container.addView(note)
        container.addView(input)
        container.addView(counter)
        refreshCounter()
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L10n.t("行程行事曆 (ICS)", "予定カレンダー (ICS)", "Schedule calendar (ICS)"))
            .setView(container)
            .setPositiveButton(L10n.t("儲存", "保存", "Save"), null)
            .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
            .create()
        dialog.show()
        // Save only while the input validates; an invalid input
        // keeps the dialog open with the reason shown under the
        // field. The runtime setter re-validates as a backstop, so
        // no path can store an address the policy rejects.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (EchoMuseRuntime.setCalendarIcsUrls(input.text.toString())) {
                dialog.dismiss()
            } else {
                refreshCounter()
            }
        }
    }

    /** Destination chat editor. The chat ID is a secret of the
     *  same class as the ICS addresses: stored only in the
     *  on-device preferences, never written to code, logs, or
     *  the repository. Saving with both fields empty clears the
     *  destination (back to the main chat). */
    private fun showDestinationInputDialog() {
        settingsDialogOpen = true
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val note = TextView(this).apply {
            text = L10n.t(
                "儲存接收通話的聊天室名稱與 ID。ID 只會儲存在這台裝置內。兩欄都留空儲存，就會把目標改回主聊天室。",
                "通話の宛先にするチャットの名前とIDを保存します。IDは端末の中だけに保存されます。両方空欄で保存すると、宛先をメインに戻します。",
                "Save the name and ID of the chat that receives calls. The ID is stored only on this device. Save with both fields empty to return to the main chat.",
                   )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val labelInput = EditText(this).apply {
            hint = L10n.t("名稱（例：櫃檯用）", "名前（例：受付用）", "Name (e.g. Reception)")
            setText(EchoMuseRuntime.destinationLabelText())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
        }
        val idInput = EditText(this).apply {
            hint = L10n.t("聊天室 ID", "チャットID", "Chat ID")
            setText(EchoMuseRuntime.destinationIdText())
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
        }
        val counter = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFFFF949A.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        container.addView(note)
        container.addView(labelInput)
        container.addView(idInput)
        container.addView(counter)
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L10n.t("目標聊天室", "宛先チャット", "Destination chat"))
            .setView(container)
            .setPositiveButton(L10n.t("儲存", "保存", "Save"), null)
            .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
            .create()
        dialog.setOnDismissListener {
            settingsDialogOpen = false
            settingsLastTouchMs = System.currentTimeMillis()
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val id = idInput.text.toString()
            val label = labelInput.text.toString()
            when {
                id.isBlank() && label.isBlank() -> {
                    EchoMuseRuntime.clearDestination()
                    dialog.dismiss()
                }
                EchoMuseRuntime.setDestination(id, label) -> dialog.dismiss()
                else -> counter.text = L10n.t(
                        "請確認 ID 與名稱（ID 不可有空白・最多 128 字元，名稱最多 40 字元）",
                        "IDと名前を確認してください（IDは空白なし・128文字まで、名前は40文字まで）",
                        "Check the ID and name (ID: no spaces, up to 128 chars; name: up to 40 chars)",
                                       )
            }
        }
    }

    /** Board region list picker shared by the three stages.
     *  [includeNone] adds a L10n.t("未選択", "未選択", "Not selected") entry at the top (prefecture
     *  stage only, matching the old cycle's clear state). */
    private fun showBoardRegionDialog(
        title: String,
        options: List<RegionOption>,
        currentCode: String?,
        includeNone: Boolean,
        emptyMessage: String,
        onSelect: (RegionOption?) -> Unit,
    ) {
        if (options.isEmpty()) {
            EchoMuseRuntime.ensureBoardRegionOptions()
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setMessage(emptyMessage)
                .setPositiveButton("OK", null)
                .show()
            return
        }
        settingsDialogOpen = true
        val offset = if (includeNone) 1 else 0
        val items = (if (includeNone) arrayOf(L10n.t("未選擇", "未選択", "Not selected")) else emptyArray()) +
            options.map { it.name }.toTypedArray()
        val checked = options.indexOfFirst { it.code == currentCode }
            .let { if (it < 0) (if (includeNone) 0 else -1) else it + offset }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setSingleChoiceItems(items, checked) { d, which ->
                onSelect(if (includeNone && which == 0) null else options[which - offset])
                d.dismiss()
            }
            .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
            .create()
        dialog.setOnDismissListener {
            settingsDialogOpen = false
            settingsLastTouchMs = System.currentTimeMillis()
        }
        dialog.show()
        // Land the list on the current selection instead of the
        // top, so a far-down prefecture is visible immediately.
        if (checked > 0) dialog.listView?.setSelection(checked)
    }

    private fun showBoardRegionPrefDialog() {
        val st = EchoMuseRuntime.state.value
        showBoardRegionDialog(
            title = L10n.t("天氣地區・都道府縣", "天気の地域・都道府県", "Weather region / prefecture"),
            options = st.boardPrefOptions,
            currentCode = st.boardRegion?.prefCode,
            includeNone = true,
            emptyMessage = L10n.t("地區清單載入中。請稍等一下再重新開啟。", "地域一覧を読み込み中です。少し待ってからもう一度開いてください。", "Loading the region list. Wait a moment and reopen."),
        ) { EchoMuseRuntime.selectBoardRegionPref(it) }
    }

    private fun showBoardRegionAreaDialog() {
        val st = EchoMuseRuntime.state.value
        showBoardRegionDialog(
            title = L10n.t("天氣地區・預報區域", "天気の地域・予報エリア", "Weather region / forecast area"),
            options = EchoMuseRuntime.boardAreaOptionsForCurrent(),
            currentCode = st.boardRegion?.areaCode,
            includeNone = false,
            emptyMessage = L10n.t("請先選擇都道府縣。", "先に都道府県を選んでください。", "Pick a prefecture first."),
        ) { option -> option?.let { EchoMuseRuntime.selectBoardRegionArea(it) } }
    }

    private fun showBoardRegionCityDialog() {
        val st = EchoMuseRuntime.state.value
        showBoardRegionDialog(
            title = L10n.t("天氣地區・市町村", "天気の地域・市町村", "Weather region / city"),
            options = EchoMuseRuntime.boardCityOptionsForCurrent(),
            currentCode = st.boardRegion?.cityCode,
            includeNone = false,
            emptyMessage = L10n.t("請先選擇都道府縣與預報區域。", "先に都道府県と予報エリアを選んでください。", "Pick a prefecture and forecast area first."),
        ) { option -> option?.let { EchoMuseRuntime.selectBoardRegionCity(it) } }
    }

    /** Destination delete picker: choose a saved entry, then
     *  confirm. Deleting the selected entry returns calls to
     *  the main chat. Labels only -- IDs stay out of the list. */
    private fun showDestinationDeleteDialog() {
        val entries = EchoMuseRuntime.destinationEntries()
        if (entries.isEmpty()) {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(L10n.t("刪除目標聊天室", "宛先チャットを削除", "Delete destination chat"))
                .setMessage(L10n.t("沒有已儲存的目標聊天室。", "登録されている宛先チャットはありません。", "No destination chats registered."))
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val selectedId = EchoMuseRuntime.destinationIdText()
        var confirmShown = false
        settingsDialogOpen = true
        val items = entries.map {
            it.label + if (it.id == selectedId) L10n.t("（已選擇）", "（選択中）", " (selected)") else ""
        }.toTypedArray()
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L10n.t("要刪除的目標聊天室", "削除する宛先チャット", "Destination chat to delete"))
            .setItems(items) { _, which ->
                val entry = entries[which]
                confirmShown = true
                settingsDialogOpen = true
                val confirm = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(L10n.t("刪除目標聊天室", "宛先チャットを削除", "Delete destination chat"))
                    .setMessage(
                        L10n.t(
                            "要刪除「${entry.label}」的儲存紀錄嗎？",
                            "「${entry.label}」の登録を削除しますか？",
                            "Delete the saved destination \"${entry.label}\"?",
                        ) + if (entry.id == selectedId) L10n.t(
                            "\n目前正使用這個目標，刪除後將改回主聊天室。",
                            "\n選択中のため、宛先はメインに戻ります。",
                            "\nIt is currently selected, so calls will return to the main chat.",
                                                        ) else ""
                    )
                    .setPositiveButton(L10n.t("刪除", "削除", "Delete")) { _, _ ->
                        EchoMuseRuntime.deleteDestination(entry.id)
                    }
                    .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
                    .create()
                confirm.setOnDismissListener {
                    settingsDialogOpen = false
                    settingsLastTouchMs = System.currentTimeMillis()
                }
                confirm.show()
            }
            .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
            .create()
        dialog.setOnDismissListener {
            // If the confirm dialog followed, it owns clearing
            // the flag; otherwise clear it here.
            if (!confirmShown) {
                settingsDialogOpen = false
                settingsLastTouchMs = System.currentTimeMillis()
            }
        }
        dialog.show()
    }

    /** Slideshow pin picker: one of the stored photos, or none
     *  (the show rotates). Photos are labeled by number + stored
     *  size only. */
    private fun showSlideshowPinDialog() {
        val st = EchoMuseRuntime.state.value
        if (st.slideshowCount == 0) {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(L10n.t("背景照片", "背景写真", "Background photos"))
                .setMessage(L10n.t("尚未新增照片。請從 Web 設定頁面新增。", "写真が登録されていません。Web設定ページから追加してください。", "No photos registered. Add them from the web setup page."))
                .setPositiveButton("OK", null)
                .show()
            return
        }
        settingsDialogOpen = true
        val sizes = EchoMuseRuntime.slideshowEntrySizes()
        val items = arrayOf(L10n.t("不固定（幻燈片播放）", "固定しない（スライドショー）", "No pin (slideshow)")) + sizes.mapIndexed { i, bytes ->
            L10n.t("照片 ${i + 1}（${(bytes + 1023) / 1024} KB）", "写真${i + 1}（${(bytes + 1023) / 1024} KB）", "Photo ${i + 1} (${(bytes + 1023) / 1024} KB)")
        }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L10n.t("要固定的照片", "固定する写真", "Photo to pin"))
            .setSingleChoiceItems(items, st.slideshowPinnedIndex + 1) { d, which ->
                EchoMuseRuntime.setSlideshowPinned(if (which == 0) null else which - 1)
                d.dismiss()
            }
            .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
            .create()
        dialog.setOnDismissListener {
            settingsDialogOpen = false
            settingsLastTouchMs = System.currentTimeMillis()
        }
        dialog.show()
    }

    /** Slideshow delete picker: multi-select bulk delete, plus
     *  a delete-all button. Deleting the pinned photo clears
     *  the pin and the show resumes with what is left. */
    private fun showSlideshowDeleteDialog() {
        val st = EchoMuseRuntime.state.value
        if (st.slideshowCount == 0) {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(L10n.t("背景照片", "背景写真", "Background photos"))
                .setMessage(L10n.t("尚未新增照片。請從 Web 設定頁面新增。", "写真が登録されていません。Web設定ページから追加してください。", "No photos registered. Add them from the web setup page."))
                .setPositiveButton("OK", null)
                .show()
            return
        }
        settingsDialogOpen = true
        val sizes = EchoMuseRuntime.slideshowEntrySizes()
        val labels = sizes.mapIndexed { i, bytes ->
            L10n.t("照片 ${i + 1}（${(bytes + 1023) / 1024} KB）", "写真${i + 1}（${(bytes + 1023) / 1024} KB）", "Photo ${i + 1} (${(bytes + 1023) / 1024} KB)") +
                if (i == st.slideshowPinnedIndex) "・固定中" else ""
        }.toTypedArray()
        val checked = BooleanArray(sizes.size)
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L10n.t("刪除背景照片", "背景写真を削除", "Delete background photos"))
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(L10n.t("刪除所選", "選択を削除", "Delete selected")) { _, _ ->
                EchoMuseRuntime.deleteSlideshowPhotos(checked.indices.filter { checked[it] })
            }
            .setNeutralButton(L10n.t("全部刪除", "すべて削除", "Delete all")) { _, _ ->
                EchoMuseRuntime.deleteSlideshowPhotos(sizes.indices.toList())
            }
            .setNegativeButton(L10n.t("取消", "キャンセル", "Cancel"), null)
            .create()
        dialog.setOnDismissListener {
            settingsDialogOpen = false
            settingsLastTouchMs = System.currentTimeMillis()
        }
        dialog.show()
    }

    /** Display name of a slideshow transition pattern. */
    private fun transitionLabel(transition: SlideTransition): String = when (transition) {
        SlideTransition.CROSSFADE -> L10n.t("淡入淡出", "クロスフェード", "Crossfade")
        SlideTransition.SLIDE -> L10n.t("滑動", "スライド", "Slide")
        SlideTransition.BLACK_FADE -> L10n.t("淡出至黑", "黒フェード", "Fade to black")
        SlideTransition.SLOW_ZOOM -> L10n.t("緩慢縮放", "ゆっくりズーム", "Slow zoom")
        SlideTransition.NONE -> L10n.t("無效果", "パターンなし", "None")
        SlideTransition.RANDOM -> L10n.t("隨機", "ランダム", "Random")
    }

    private fun updateCallRemainingText() {
        if (!::callRemainingText.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val endsAt = st.callEndsAtElapsedMs
        val text = if (st.callPhase != CallPhase.IDLE && endsAt > 0L) {
            val remainMs = (endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            val totalSec = (remainMs + 999L) / 1000L
            L10n.t("剩餘 %d:%02d", "残り %d:%02d", "%d:%02d left").format(totalSec / 60, totalSec % 60)
        } else {
            ""
        }
        if (callRemainingText.text.toString() != text) {
            callRemainingText.text = text
        }
        callRemainingText.visibility = if (text.isEmpty()) View.INVISIBLE else View.VISIBLE
    }

    /**
     * Settings idle auto-return: closes the settings overlay
     * (or an optionally-opened setup step) after
     * SettingsTimeout.TIMEOUT_MS without a touch, returning to
     * the standby screen. Never fires while the web setup
     * overlay is up (that session has its own countdown), while
     * the BLE pairing window is open, or while a settings
     * dialog is showing.
     */
    private fun checkSettingsAutoReturn() {
        if (!::settingsOverlay.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val settingsVisible = settingsOverlay.visibility == View.VISIBLE
        val setupOverride = st.effectiveStage == ScreenStage.SETUP && st.setupOverrideStep != null
        if (settingsVisible || setupOverride) {
            if (!settingsWasOpen) {
                settingsWasOpen = true
                settingsLastTouchMs = System.currentTimeMillis()
            }
        } else {
            settingsWasOpen = false
        }
        val webVisible = ::webSetupOverlay.isInitialized &&
            webSetupOverlay.visibility == View.VISIBLE
        val enabled = (settingsVisible || setupOverride) && !webVisible &&
            !st.pairingWindowOpen && !settingsDialogOpen
        if (SettingsTimeout.isDue(System.currentTimeMillis(), settingsLastTouchMs, enabled)) {
            if (settingsVisible) settingsOverlay.visibility = View.GONE
            if (::detectionLogOverlay.isInitialized) detectionLogOverlay.visibility = View.GONE
            if (setupOverride) EchoMuseRuntime.openSetupStep(null)
            settingsWasOpen = false
        }
    }

    /**
     * Background slideshow driver (1 s tick): no photos means
     * the plain background, exactly as before the feature. A
     * pinned photo holds the show on it; otherwise the photo
     * advances every SlideshowPolicy.SLIDE_INTERVAL_MS with the
     * selected transition pattern (RANDOM resolves per switch).
     * A manifest change (add / delete / pin) restarts the show
     * from the pinned photo or the first one.
     */
    private fun tickSlideshow() {
        if (slideSurfaces.isEmpty()) return
        val st = EchoMuseRuntime.state.value
        val count = st.slideshowCount
        if (count == 0) {
            if (slidesActive) hideSlides()
            slideLoadedVersion = st.slideshowVersion
            return
        }
        val now = System.currentTimeMillis()
        val pinned = st.slideshowPinnedIndex.takeIf { it in 0 until count }
        when {
            st.slideshowVersion != slideLoadedVersion -> {
                slideLoadedVersion = st.slideshowVersion
                slideIndex = pinned ?: 0
                slideLastSwitchMs = now
                showSlide(slideIndex, animate = false)
            }
            pinned != null -> {
                if (slideIndex != pinned) {
                    slideIndex = pinned
                    showSlide(slideIndex, animate = true)
                }
            }
            count > 1 && now - slideLastSwitchMs >= st.slideshowIntervalSec * 1000L -> {
                slideIndex = (slideIndex + 1) % count
                slideLastSwitchMs = now
                showSlide(slideIndex, animate = true)
            }
        }
    }

    private fun showSlide(index: Int, animate: Boolean) {
        val file = EchoMuseRuntime.slideshowPhotoFile(index) ?: return
        val bitmap = try {
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            null
        } ?: return
        val transition = if (animate) {
            EchoMuseRuntime.state.value.slideshowTransition.resolve(slideRandom.nextInt())
        } else {
            SlideTransition.NONE
        }
        if (!slidesActive) {
            slidesActive = true
            slideLakeViews.forEach { it.visibility = View.GONE }
            slideScrims.forEach { it.visibility = View.VISIBLE }
        }
        slideSurfaces.forEach { it.show(bitmap, transition, EchoMuseRuntime.state.value.slideshowIntervalSec * 1000L) }
    }

    private fun hideSlides() {
        slidesActive = false
        slideSurfaces.forEach { it.hide() }
        slideScrims.forEach { it.visibility = View.GONE }
        slideLakeViews.forEach { it.visibility = View.VISIBLE }
    }

    private fun updateClockText() {
        if (!::clockTextView.isInitialized) return
        val now = LocalDateTime.now()
        val timeText = TIME_FMT.format(now)
        val dateText = when (L10n.lang) {
            L10n.Lang.ZH -> DATE_FMT_ZH.format(now)
            L10n.Lang.JA -> DATE_FMT_JA.format(now)
            L10n.Lang.EN -> DATE_FMT_EN.format(now)
        }
        if (clockTextView.text.toString() != timeText) {
            clockTextView.text = timeText
        }
        if (dateTextView.text.toString() != dateText) {
            dateTextView.text = dateText
        }
    }

    private fun scheduleAutoScrollResume() {
        lastAutoScrollResetJob?.cancel()
        lastAutoScrollResetJob = uiScope.launch {
            delay(4000L)
            userScrolledUp = false
            jumpLatestBtn.visibility = View.GONE
            scrollCaptionToBottom()
        }
    }

    private var lastAppliedDimBrightness: Boolean? = null
    private var lastRenderedStage: ScreenStage? = null
    // layout33: last applied banner placement/text, so an
    // unchanged banner does not re-request layout (and
    // bringToFront) on every state emission. During connect /
    // avatar sync / board refresh the state can emit many
    // times a second; layout29 re-applied banner layoutParams
    // unconditionally, thrashing the main thread.
    private var lastBannerKey: String? = null

    private fun renderState(st: EchoMuseUiState) {
        val stage = st.effectiveStage
        if (stage != lastRenderedStage) {
            lastRenderedStage = stage
            applyImmersiveFullscreen()
            if (stage == ScreenStage.CALL) {
                // Always dismiss settings overlay when a call starts so the Hang-up button is never covered.
                settingsOverlay.visibility = View.GONE
                userScrolledUp = false
                jumpLatestBtn.visibility = View.GONE
                lastLiveVideoW = 0
                lastLiveVideoH = 0
            }
        }
        val applyLowBrightness = st.nightDimEnabled && stage != ScreenStage.CALL
        dimScrimView.visibility = if (applyLowBrightness) View.VISIBLE else View.GONE
        // layout25: camera toggle / preview overlay / banner.
        renderCameraToggle(st)
        renderSecurityToggle(st)
        if (::cameraOverlay.isInitialized) {
            val showPreview = st.cameraPreviewActive
            // layout27: also re-layout when the orientation or
            // screen size changed since the overlay was last
            // sized (rotation while previewing left it at the
            // old orientation's size/position).
            val dmNow = resources.displayMetrics
            // layout29: the caption column's centre in root
            // coordinates, from its global visible rect. The
            // landscape call canvas is scaled (960x480 design
            // -> screen), so captionScrollView.width is the
            // unscaled design width while getLocationOnScreen
            // is scaled: centre = loc + width/2 sat ~138px
            // left of the real centre on the Rakuten Hand
            // (scale 1.5, caption 552 design px wide), which
            // is why the landscape preview was not centred.
            // The visible rect is already in scaled screen
            // coordinates in both orientations.
            val captionRect = android.graphics.Rect()
            val captionReadyNow = ::captionScrollView.isInitialized &&
                captionScrollView.isLaidOut &&
                captionScrollView.getGlobalVisibleRect(captionRect) &&
                captionRect.width() > 0 && captionRect.height() > 0
            val rootLocNow = IntArray(2).also { rootFrame.getLocationOnScreen(it) }
            val previewCenterX: Float
            val previewCenterY: Float
            if (captionReadyNow) {
                previewCenterX = captionRect.centerX() - rootLocNow[0].toFloat()
                previewCenterY = if (portraitMode) {
                    // Portrait: a little below the caption
                    // centre (layout27, unchanged).
                    captionRect.top - rootLocNow[1] +
                        captionRect.height() * 0.56f
                } else {
                    // Landscape: dead centre of the caption
                    // card (design y 24..456, centre 240/480).
                    captionRect.centerY() - rootLocNow[1].toFloat()
                }
            } else if (portraitMode) {
                previewCenterX = dmNow.widthPixels * 0.5f
                previewCenterY = dmNow.heightPixels * 0.60f
            } else {
                // Caption design centre x=668/960, y=240/480.
                previewCenterX = dmNow.widthPixels * (668f / 960f)
                previewCenterY = dmNow.heightPixels * 0.5f
            }
            val previewNeedsLayout = showPreview &&
                (cameraOverlay.visibility != View.VISIBLE ||
                    cameraOverlayPortrait != portraitMode ||
                    cameraOverlayScreenW != dmNow.widthPixels ||
                    cameraOverlayScreenH != dmNow.heightPixels ||
                    kotlin.math.abs(previewCenterX - cameraOverlayCenterX) > 4f ||
                    kotlin.math.abs(previewCenterY - cameraOverlayCenterY) > 4f)
            if (previewNeedsLayout) {
                // Size the card to the preview's upright aspect
                // ratio (layout26). layout25 used a fixed
                // landscape-ish card (height = width * 0.82) in
                // both orientations, so portrait content (3:4)
                // was stretched sideways. The TextureView sits
                // inside 10px side/top margins and a 44px label
                // strip at the bottom; size the card from the
                // texture size so the texture itself matches
                // the content aspect exactly.
                val dm = resources.displayMetrics
                val rotationDegrees = when (
                    @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation
                ) {
                    Surface.ROTATION_90 -> 90
                    Surface.ROTATION_180 -> 180
                    Surface.ROTATION_270 -> 270
                    else -> 0
                }
                val previewInfo = try {
                    CameraController.previewInfo(this)
                } catch (_: Exception) {
                    null
                }
                val contentAspect = previewInfo?.let {
                    CameraController.displayedPreviewAspect(it, rotationDegrees)
                } ?: (4f / 3f)
                val maxTexW = if (portraitMode) {
                    dm.widthPixels * 0.62f - 20f
                } else {
                    // layout27: landscape preview a bit bigger.
                    dm.widthPixels * 0.38f - 20f
                }
                val maxTexH = dm.heightPixels *
                    (if (portraitMode) 0.52f else 0.68f) - 54f
                var texW = maxTexW
                var texH = texW / contentAspect
                if (texH > maxTexH) {
                    texH = maxTexH
                    texW = texH * contentAspect
                }
                val lp = cameraOverlay.layoutParams as FrameLayout.LayoutParams
                lp.width = (texW + 20f).toInt()
                lp.height = (texH + 54f).toInt()
                // Position over the middle of the chat/caption
                // column (owner request, layout26; was top-
                // right in layout25). Portrait sits a little
                // below the caption centre (layout27; was
                // above centre in layout26), landscape dead
                // centre. Slightly translucent so captions
                // behind it are not completely hidden.
                cameraOverlay.alpha = 0.92f
                // Centre computed above from the caption
                // card's global visible rect (layout29).
                val centerX = previewCenterX
                val centerY = previewCenterY
                lp.gravity = Gravity.TOP or Gravity.START
                lp.leftMargin = (centerX - lp.width / 2f).toInt()
                    .coerceIn(8, maxOf(8, dm.widthPixels - lp.width - 8))
                lp.topMargin = (centerY - lp.height / 2f).toInt()
                    .coerceIn(8, maxOf(8, dm.heightPixels - lp.height - 8))
                lp.rightMargin = 0
                cameraOverlay.layoutParams = lp
                cameraOverlayPortrait = portraitMode
                cameraOverlayScreenW = dm.widthPixels
                cameraOverlayScreenH = dm.heightPixels
                cameraOverlayCenterX = centerX
                cameraOverlayCenterY = centerY
                cameraOverlay.visibility = View.VISIBLE
                cameraOverlay.bringToFront()
                // Rotate upright once laid out (landscape
                // arrives 90 degrees sideways without this).
                if (previewInfo != null) {
                    cameraPreviewView.post {
                        cameraPreviewView.setTransform(
                            CameraController.previewTransform(
                                cameraPreviewView,
                                previewInfo,
                                rotationDegrees,
                            )
                        )
                    }
                }
                cameraPreviewView.surfaceTexture?.let {
                    CameraController.bindPreviewSurface(it)
                }
            } else if (!showPreview && cameraOverlay.visibility == View.VISIBLE) {
                cameraOverlay.visibility = View.GONE
                cameraOverlayPortrait = null
            }
        }
        if (::cameraBanner.isInitialized) {
            // layout28: the persistent security banner (waiting
            // countdown / watching / sending) takes the banner
            // while security mode is active, so the watch state
            // is always visible on standby and call screens.
            // layout29: a remote-operation banner (遠隔でオン /
            // 遠隔撮影中) outranks both, so remote camera use
            // is always visible on the device itself.
            // layout34: the read-aloud banner outranks all
            // others while a photo reply is being spoken.
            val bannerText = st.speechStatusText.ifEmpty {
                st.remoteStatusText.ifEmpty {
                    st.securityStatusText.ifEmpty { st.cameraStatusText }
                }
            }
            // layout29: in portrait the banner sits at the very
            // bottom instead of the top, where it covered the
            // top-right button group and made it hard to tap.
            // During a call it rides just above the bottom
            // 割り込む/終了 buttons (28px inset + 84px tall in
            // the 1080-wide portrait design space); on standby
            // it hugs the bottom edge, below the talk button
            // and clear of every button. Landscape keeps the
            // top placement. layout33: only re-applied when the
            // placement key (orientation / stage / text) actually
            // changes, so rotation still moves it but steady
            // state emissions do not thrash layout.
            val bannerKey = "$portraitMode|$stage|$bannerText"
            if (bannerKey != lastBannerKey) {
                lastBannerKey = bannerKey
                val lp = cameraBanner.layoutParams as FrameLayout.LayoutParams
                if (portraitMode) {
                    val u = resources.displayMetrics.widthPixels / 1080f
                    lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    lp.topMargin = 0
                    lp.bottomMargin = if (stage == ScreenStage.CALL) {
                        ((28 + 84 + 16) * u).toInt()
                    } else {
                        14
                    }
                    lp.leftMargin = 16
                    lp.rightMargin = 16
                } else {
                    lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    lp.topMargin = 14
                    lp.bottomMargin = 0
                    lp.leftMargin = 0
                    lp.rightMargin = 0
                }
                cameraBanner.layoutParams = lp
                if (bannerText.isEmpty()) {
                    cameraBanner.visibility = View.GONE
                } else {
                    if (cameraBanner.text != bannerText) {
                        cameraBanner.text = bannerText
                    }
                    cameraBanner.visibility = View.VISIBLE
                    cameraBanner.bringToFront()
                }
            }
        }
        if (lastAppliedDimBrightness != applyLowBrightness) {
            lastAppliedDimBrightness = applyLowBrightness
            val lp = window.attributes
            lp.screenBrightness = if (applyLowBrightness) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }
        if (portraitMode) {
            // Charge-priority cap (see tickBatteryMonitor): night dim
            // always wins; during a call the cap never applies.
            val cap = chargeCapActive && !applyLowBrightness && stage != ScreenStage.CALL
            if (lastChargeCapApplied != cap) {
                lastChargeCapApplied = cap
                if (cap) {
                    val lp = window.attributes
                    lp.screenBrightness = 0.30f
                    window.attributes = lp
                } else if (!applyLowBrightness) {
                    val lp = window.attributes
                    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = lp
                }
            }
        }

        // Perimeter frame signal
        val sig = when {
            st.callPhase == CallPhase.CONNECTING || st.callPhase == CallPhase.WAKING_VM ->
                PerimeterFrameView.SignalMode.CONNECTING
            st.callPhase == CallPhase.LISTENING -> PerimeterFrameView.SignalMode.LISTENING
            st.callPhase == CallPhase.THINKING -> PerimeterFrameView.SignalMode.THINKING
            st.callPhase == CallPhase.SPEAKING -> PerimeterFrameView.SignalMode.SPEAKING
            st.errorSeverity == ErrorSeverity.AUTH_REQUIRED -> PerimeterFrameView.SignalMode.ERROR
            st.errorSeverity == ErrorSeverity.NETWORK_WARNING -> PerimeterFrameView.SignalMode.WARNING
            else -> PerimeterFrameView.SignalMode.OFF
        }
        perimeterView.setSignal(sig, applyLowBrightness)
        perimeterView.setCountdownStyle(st.countdownFrameWidthDp, st.countdownFrameColor)
        // The frame follows its lead setting; hangupSeconds is
        // also published for the last-5s header text, so gate
        // the frame on the window the service computed (0 =
        // frame off or not yet inside the lead).
        perimeterView.setCountdown(
            if (sig == PerimeterFrameView.SignalMode.LISTENING && st.hangupWindowSec > 0) {
                st.hangupDeadlineElapsedMs
            } else {
                0L
            },
            st.hangupWindowSec,
        )

        standbyContainer.visibility = if (stage == ScreenStage.STANDBY) View.VISIBLE else View.GONE
        callContainer.visibility = if (stage == ScreenStage.CALL) View.VISIBLE else View.GONE
        setupContainer.visibility = if (stage == ScreenStage.SETUP) View.VISIBLE else View.GONE

        if (stage != ScreenStage.STANDBY) walk.stop()
        // The live H.264 decoder and local avatar clips share the hardware decoder.
        if (stage == ScreenStage.SETUP || (stage == ScreenStage.CALL && st.callUsesVideo)) releaseClip()
        ensureStillBitmapLoaded(st.avatarAssets)

        when (stage) {
            ScreenStage.STANDBY -> renderStandby(st)
            ScreenStage.CALL -> renderCall(st)
            ScreenStage.SETUP -> renderSetup(st)
        }
        if (settingsOverlay.visibility == View.VISIBLE) renderSettings(st)
        if (::webSetupOverlay.isInitialized && webSetupOverlay.visibility == View.VISIBLE) renderWebSetup(st)
        applyKioskMode(st.kioskEnabled)
    }

    // Kiosk (always-foreground): pin this task while the setting is on. The in-app
    // settings overlay stays reachable, so the user can turn it off at any time.
    // On builds where lock task is unavailable this silently falls back to normal.
    private fun applyKioskMode(enabled: Boolean) {
        // Phones never pin the app: the user must be able to leave
        // the standby screen and use the phone normally.
        if (portraitMode) return
        try {
            val am = getSystemService(ActivityManager::class.java) ?: return
            val locked = am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
            if (enabled && !locked) {
                try {
                    startLockTask()
                    EchoMuseRuntime.diagLog("Diag: Kiosk startLockTask ok")
                } catch (e: Exception) {
                    EchoMuseRuntime.diagLog("Diag: Kiosk startLockTask failed: " + e.message)
                }
            } else if (!enabled && locked) {
                try {
                    stopLockTask()
                    EchoMuseRuntime.diagLog("Diag: Kiosk stopLockTask ok")
                } catch (e: Exception) {
                    EchoMuseRuntime.diagLog("Diag: Kiosk stopLockTask failed: " + e.message)
                }
            }
        } catch (_: Exception) {
            // Lock task not permitted on this device/build: continue unpinned.
        }
    }

    private fun renderStandby(st: EchoMuseUiState) {
        val muted = st.hardwareMicMuted || st.softwareMicMuted
        val blocked = muted && st.errorSeverity == ErrorSeverity.NONE
        standbyPrimaryCard.isEnabled = !blocked
        talk.isEnabled = !blocked
        val action = when (st.errorSeverity) {
            ErrorSeverity.AUTH_REQUIRED -> L10n.t("開始重新配對", "再ペアリングを開始", "Start re-pairing")
            ErrorSeverity.NETWORK_WARNING -> L10n.t("重新連線", "再接続", "Reconnect")
            else -> when {
                !blocked -> L10n.t("點一下說話", "タップして話す", "Tap to talk")
                st.softwareMicMuted && !st.hardwareMicMuted -> L10n.t("點麥克風圖示開啟", "マイクアイコンをタップでON", "Tap the mic icon to turn on")
                else -> L10n.t("用機身上方按鈕開啟麥克風", "本体上部のボタンでマイクをON", "Turn the mic on with the top button")
            }
        }
        if (talk.text != action) {
            // Restore full size before measuring (autosize may
            // have shrunk it for a previous longer label), then
            // pad only as much as the pill width allows: the old
            // fixed 109px inset each side left 82px of the
            // 300-wide landscape pill, wrapping L10n.t("タップして話す", "タップして話す", "Tap to talk")
            // vertically. Portrait (MATCH_PARENT) keeps 109.
            talk.setTextSize(TypedValue.COMPLEX_UNIT_PX, talkTextPx.toFloat())
            talk.text = action
            val pillW = (talk.layoutParams as? FrameLayout.LayoutParams)?.width ?: -1
            var contentW = talk.paint.measureText(action) +
                if (blocked || st.errorSeverity != ErrorSeverity.NONE) 0 else 40
            // layout23: in landscape the pill is a fixed 300 wide,
            // so a long label (L10n.t("マイクアイコンをタップでON", "マイクアイコンをタップでON", "Tap the mic icon to turn on"))
            // would ellipsize. Scale the text down just enough
            // to fit inside the pill's 12px insets instead.
            // Portrait keeps its full size (MATCH_PARENT pill).
            if (!portraitMode && pillW > 0 && contentW > pillW - 24) {
                val fitPx = (talkTextPx * (pillW - 24) / contentW)
                    .coerceAtLeast(13f)
                talk.setTextSize(TypedValue.COMPLEX_UNIT_PX, fitPx)
                contentW = talk.paint.measureText(action) +
                    if (blocked || st.errorSeverity != ErrorSeverity.NONE) 0 else 40
            }
            val inset = when {
                blocked || st.errorSeverity != ErrorSeverity.NONE -> 12
                pillW > 0 -> ((pillW - contentW) / 2).toInt().coerceIn(12, 109)
                else -> 109
            }
            talk.setPadding(inset, 0, inset, 0)
            if (portraitMode) {
                talk.background = roundedBg(if (blocked) 0x20FFFFFF else mint, 37f)
                talk.setTextColor(if (blocked) Color.WHITE else ink)
            } else {
                // layout22: landscape talk pill uses the same
                // frosted translucent white (0x20FFFFFF) as the
                // mic-off state, instead of the loud mint, so it
                // sits quietly with the other cards. layout23:
                // text/icon are white in every state -- the dark
                // ink (and greyed blocked text) was hard to read
                // on the real device.
                talk.background = roundedBg(0x20FFFFFF, 37f)
                talk.setTextColor(Color.WHITE)
            }
            if (blocked || st.errorSeverity != ErrorSeverity.NONE) talk.setCompoundDrawables(null, null, null, null)
            else talk.icon(R.drawable.ic_mic, 30, if (portraitMode) ink else Color.WHITE)
        }
        if (micState.tag != muted) {
            micState.tag = muted
            micState.contentDescription = if (muted) L10n.t("麥克風 OFF", "マイクOFF", "Mic OFF") else L10n.t("麥克風 ON", "マイクON", "Mic ON")
            micIcon?.setImageResource(if (muted) R.drawable.ic_muted else R.drawable.ic_mic)
            micIcon?.setColorFilter(if (muted) 0xFFFF949A.toInt() else Color.WHITE)
        }
        if (standbyNightBtn.tag != st.nightDimEnabled) {
            standbyNightBtn.tag = st.nightDimEnabled
            nightIcon?.setImageResource(
                if (st.nightDimEnabled) R.drawable.ic_sun else R.drawable.ic_moon
            )
            standbyNightBtn.contentDescription = if (st.nightDimEnabled) L10n.t("一般亮度", "通常の明るさ", "Normal brightness") else L10n.t("夜間模式", "夜間モード", "Night mode")
        }
        pinnedNoticeView.text = st.pinnedNotice.ifEmpty { if (!st.linkConnected) st.linkStatusText else "" }
        if (::destLabelView.isInitialized) {
            val destText = L10n.t("目標：", "宛先：", "To: ") + st.destLabel
            if (destLabelView.text.toString() != destText) {
                destLabelView.text = destText
                layoutDestPlate()
            }
        }
        val hasAvatar = st.errorSeverity == ErrorSeverity.NONE && st.avatarAssets.hasAnyMedia
        standbyPrimaryTitle.visibility = if (hasAvatar) View.GONE else View.VISIBLE
        if (hasAvatar) {
            if (loadedStillBitmap != null) {
                standbyAvatarImage.setImageBitmap(loadedStillBitmap)
                standbyAvatarImage.visibility = View.VISIBLE
            } else {
                standbyAvatarImage.visibility = View.GONE
            }
            showClip(standbyAvatarVideo, st.avatarAssets.idleClip, st.avatarAssets)
            standbyPrimaryCard.setOnClickListener {
                EchoMuseRuntime.startVoiceCall()
            }
            standbyPrimaryCard.setOnLongClickListener(null)
        } else {
            releaseClip()
            standbyAvatarVideo.visibility = View.GONE
            standbyAvatarImage.visibility = View.GONE
            standbyPrimaryTitle.text = st.errorMessage.ifEmpty { st.museName } +
                if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) L10n.t("\n長按開啟 Wi-Fi 設定", "\n長押しでWi-Fi設定", "\nLong-press for Wi-Fi settings") else ""
            standbyPrimaryCard.setOnClickListener {
                when (st.errorSeverity) {
                    ErrorSeverity.AUTH_REQUIRED -> EchoMuseRuntime.openSetupStep(2)
                    ErrorSeverity.NETWORK_WARNING -> EchoMuseRuntime.reconnectNow()
                    else -> EchoMuseRuntime.startVoiceCall()
                }
            }
            standbyPrimaryCard.setOnLongClickListener(null)
            if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) {
                standbyPrimaryCard.setOnLongClickListener {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    true
                }
            }
        }
        renderBoard(st)
        renderAnniversaries(st)
    }

    // ---- Standby board (weather / warnings) ----

    private fun renderBoard(st: EchoMuseUiState) {
        val board = st.board
        val enabled = st.boardEnabled && st.boardRegion != null
        val heading = st.boardRegion?.heading ?: ""
        if (::weeklyHeading.isInitialized && weeklyHeading.text.toString() != heading) {
            weeklyHeading.text = heading
        }
        val precip = if (enabled) board.precipText else null
        if (precip != lastPrecipText) {
            lastPrecipText = precip
            precipPanel.visibility = if (precip.isNullOrEmpty()) View.GONE else View.VISIBLE
            if (!precip.isNullOrEmpty()) precipTextView.text = precip
            // The landscape anniversary card stretches under the
            // clock only while the precip panel is not there.
            layoutLandscapeAnniv(wide = precip.isNullOrEmpty())
        }
        val days: List<BoardDay> = if (enabled) board.weekly else emptyList()
        val weeklyKey = (L10n.code() + "|") + days.joinToString("|") {
            it.dateLabel + it.weekdayLabel + it.weatherCode + it.tempMax + "/" + it.tempMin +
                if (it.tempsActual) "A" else ""
        }
        if (weeklyKey != lastWeeklyKey) {
            lastWeeklyKey = weeklyKey
            weeklyPanel.visibility = if (days.isEmpty()) View.GONE else View.VISIBLE
            days.take(7).forEachIndexed { i, day ->
                val col = weeklyColumns[i]
                col.root.visibility = View.VISIBLE
                col.date.text = if (L10n.english) day.dateLabel.removeSuffix("日") else day.dateLabel
                col.weekday.text = when (L10n.lang) {
                    L10n.Lang.EN -> mapOf("月" to "Mon", "火" to "Tue", "水" to "Wed", "木" to "Thu", "金" to "Fri", "土" to "Sat", "日" to "Sun")[day.weekdayLabel] ?: day.weekdayLabel
                    L10n.Lang.JA -> day.weekdayLabel
                    L10n.Lang.ZH -> mapOf("月" to "一", "火" to "二", "水" to "三", "木" to "四", "金" to "五", "土" to "六", "日" to "日")[day.weekdayLabel] ?: day.weekdayLabel
                }
                col.weekday.setTextColor(
                    when (day.weekdayLabel) {
                        "日" -> 0xFFFF949A.toInt()
                        "土" -> 0xFF8ECBFF.toInt()
                        else -> Color.WHITE
                    }
                )
                col.icon.kind = weatherKind(day.weatherCode)
                col.temps.text = if (day.tempMax != null || day.tempMin != null) {
                    "${day.tempMax?.toString() ?: "—"}°/${day.tempMin?.toString() ?: "—"}°"
                } else {
                    "—"
                }
                // AMeDAS actuals (today after 17:00) read in
                // light orange, apart from the white forecast
                // columns.
                col.temps.setTextColor(
                    if (day.tempsActual) 0xFFFFB37A.toInt() else Color.WHITE,
                )
            }
            for (i in days.size until weeklyColumns.size) {
                weeklyColumns[i].root.visibility = View.INVISIBLE
            }
        }
        val warnText = if (enabled) board.warningText else null
        val signature = listOf(
            warnText, board.warningLevel, board.specialWarning,
        ).joinToString("||")
        if (signature != bandSignature) {
            bandSignature = signature
            restartBand(warnText, board.warningLevel, board.specialWarning)
        }
        if (portraitMode) renderPortraitBoardExtras(st) else { renderLandscapeWeather(st); updateLandscapeCalendarCard() }
    }

    private fun setPortraitBandOffset(bandVisible: Boolean) {
        if (portraitMode) return
        val lp = standbyPortrait.layoutParams as? FrameLayout.LayoutParams ?: return
        // v9.2: with the calendar card shown, the shrunken avatar
        // already sits near the top edge (disc top at panel y=10);
        // shifting the whole group up by 26 would clip it. In that
        // state the group stays put and the weekly panel takes the
        // whole lift instead (see setWeeklyBandOffset).
        val target = if (bandVisible && !landscapeCalShown) -2 else 24
        if (lp.topMargin != target) {
            lp.topMargin = target
            standbyPortrait.layoutParams = lp
        }
    }

    // v8.3: the portrait shift alone left the weekly panel's temperature
    // row dipping under the info band (temps bottom 452 vs band top 444).
    // When the band is visible, also lift the weekly panel inside the
    // portrait group by 16px (352 -> 336): temps bottom becomes 436,
    // which stays above the band even at the burn-in drift's worst
    // downward shift (+4). The avatar rim ends at 332 inside the group,
    // so a 4px gap remains. No band -> 352, exactly the old layout.
    private fun setWeeklyBandOffset(bandVisible: Boolean) {
        if (portraitMode) return
        if (!::weeklyPanel.isInitialized) return
        val lp = weeklyPanel.layoutParams as? FrameLayout.LayoutParams ?: return
        // v9.2: with the calendar card shown, the portrait group no
        // longer shifts up (see setPortraitBandOffset), so the panel
        // absorbs the full lift: 352 -> 310 puts its top at panel
        // y=334 (temps bottom 436), the same clearance as the
        // classic two-part offset, and the card above it compresses
        // instead (see applyLandscapeCalendarLayout).
        // Weekly panel is a panel-level bottom strip now
        // (top 370, height 102, bottom 472 with the temps row
        // ending 8px above the panel bottom); lift it above
        // the info band (top 444) when the band shows.
        val target = if (bandVisible) 340 else 370
        if (lp.topMargin != target) {
            lp.topMargin = target
            weeklyPanel.layoutParams = lp
        }
    }

    // v8.4: the left group had no band offset, so the talk button's
    // frame dipped under the info band (button bottom 446 vs band top
    // 444, and 450 at the burn-in drift's worst downward shift +4).
    // When the band is visible, lift the whole left group -- clock
    // block and talk button -- by 10px (clock top 88 -> 78, talk top
    // 372 -> 362): the button bottom becomes 436, which stays above
    // the band even at the drift's worst (+4 -> 440 < 444). The
    // group's internal spacing is untouched (precip panel bottom 356,
    // talk top 362, the same 6px gap as without the band), and the
    // walk swap only translates these views, so both the normal and
    // swapped arrangements keep the same clearance. No band ->
    // original margins, exactly the old layout.
    private fun setLeftBandOffset(bandVisible: Boolean) {
        if (portraitMode) return
        if (!::clockGroup.isInitialized || !::talk.isInitialized) return
        val clockLp = clockGroup.layoutParams as? FrameLayout.LayoutParams ?: return
        val clockTarget = if (bandVisible) 14 else 24
        if (clockLp.topMargin != clockTarget) {
            clockLp.topMargin = clockTarget
            clockGroup.layoutParams = clockLp
        }
        val talkLp = talk.layoutParams as? FrameLayout.LayoutParams ?: return
        val talkTarget = if (bandVisible) 380 else 398
        if (talkLp.topMargin != talkTarget) {
            talkLp.topMargin = talkTarget
            talk.layoutParams = talkLp
        }
    }

    private fun restartBand(
        warnText: String?,
        level: BoardAlertLevel,
        special: Boolean,
    ) {
        bandJob?.cancel()
        bandJob = null
        val segments = ArrayList<String>()
        if (warnText != null) segments += warnText
        landscapeCalBand = segments.isNotEmpty()
        if (segments.isEmpty()) {
            infoBand.visibility = View.GONE
            infoBand.alpha = 1f
            setPortraitBandOffset(false)
            setWeeklyBandOffset(false)
            setLeftBandOffset(false)
            if (!portraitMode) layoutLandscapeAnniv(annivWide ?: true)
            return
        }
        infoBand.setBandStyle(level == BoardAlertLevel.WARNING)
        infoBand.alpha = 1f
        infoBand.visibility = View.VISIBLE
        if (portraitMode) {
            // Phone: the warning is a static card inserted into the
            // stack; the cards below simply shift down. No marquee
            // (the label wraps) and no band offsets.
            val bg = if (level == BoardAlertLevel.WARNING) 0xFFC62828.toInt() else 0xFFF59E0B.toInt()
            infoBand.background = roundedBg(bg, 36f)
            infoBand.setSegmentText(segments.joinToString("　"))
            infoBand.setCentered(true)
            return
        }
        setPortraitBandOffset(true)
        setWeeklyBandOffset(true)
        setLeftBandOffset(true)
        layoutLandscapeAnniv(annivWide ?: true)
        bandJob = uiScope.launch {
            val t0 = SystemClock.uptimeMillis()
            suspend fun pause(ms: Long) {
                var waited = 0L
                while (waited < ms) {
                    val chunk = minOf(200L, ms - waited)
                    delay(chunk)
                    waited += chunk
                    if (special) {
                        infoBand.alpha =
                            if (((SystemClock.uptimeMillis() - t0) / 700L) % 2L == 0L) 1f else 0.5f
                    }
                }
            }
            var segIdx = 0
            while (isActive) {
                if (!standbyContainer.isShown) {
                    pause(400L)
                    continue
                }
                val text = segments[segIdx % segments.size]
                infoBand.setSegmentText(text)
                val textW = infoBand.textWidthPx()
                if (textW <= 960f - 48f) {
                    infoBand.setCentered(true)
                    pause(if (segments.size > 1) 6_000L else 1_000L)
                } else {
                    infoBand.setCentered(false)
                    infoBand.setScrollOffset(0f)
                    pause(2_000L)
                    val distance = textW - 960f + 64f
                    val stepMs = 33L
                    val stepPx = 60f * stepMs / 1000f // ~60 px/s marquee
                    var moved = 0f
                    while (isActive && moved < distance) {
                        moved += stepPx
                        infoBand.setScrollOffset(-moved.coerceAtMost(distance))
                        if (special) {
                            infoBand.alpha =
                                if (((SystemClock.uptimeMillis() - t0) / 700L) % 2L == 0L) 1f else 0.5f
                        }
                        delay(stepMs)
                    }
                    pause(1_200L)
                }
                segIdx++
            }
        }
    }

    // ---- Landscape (Echo) calendar card ----

    private fun setLandscapeLp(view: View, x: Int, y: Int, w: Int, h: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.leftMargin == x && lp.topMargin == y && lp.width == w && lp.height == h) return
        lp.leftMargin = x
        lp.topMargin = y
        lp.width = w
        lp.height = h
        view.layoutParams = lp
    }

    /**
     * Applies the avatar / card geometry for the calendar card's
     * shown state. layout21 hid the top-right icon buttons by
     * default; layout22 grows the disc further: its top aligns
     * with the weather card's top (panel y=24 = group y=0, the
     * portrait group sits at panel (640,24)).
     *
     * Shown: disc 230 at group (45,0)..(275,230), halo 246 /
     * rim 238 around the same center (160,115). The plate
     * straddles the disc's bottom rim (center y=221, spans
     * 206..236), leaving an 8px gap to the calendar card top
     * (group y=244) -- the same gap as between the card bottom
     * (panel y=362) and the weekly strip (y=370). Buttons draw
     * in front of the disc when tapped back on.
     *
     * Hidden: disc 308 at group (6,0), top likewise aligned;
     * plate center y=299 spans 284..314, clear of the weekly
     * strip (group y=346, or 316 while the info band is up).
     */
    private fun applyLandscapeCalendarLayout(shown: Boolean) {
        landscapeCalShown = shown
        if (shown) {
            // Halo/rim share the disc center (160,115).
            setLandscapeLp(standbyAvatarHalo, 37, -8, 246, 246)
            standbyAvatarHalo.background = roundedBg(0x17FFFFFF, 123f)
            setLandscapeLp(standbyAvatarRim, 41, -4, 238, 238)
            standbyAvatarRim.background = roundedBg(0x75FFFFFF, 119f)
            setLandscapeLp(standbyPrimaryCard, 45, 0, 230, 230)
            standbyPrimaryCard.background = roundedBg(Color.WHITE, 115f)
            standbyPrimaryCard.outlineProvider = roundedOutline(115f)
            setLandscapeLp(standbyAvatarImage, 10, 20, 211, 211)
            setLandscapeLp(standbyAvatarVideo, 10, 20, 211, 211)
            standbyPrimaryTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20f)
            standbyPrimaryTitle.setPadding(34, 0, 34, 0)
            // Plate spans group y=206..236, 8px above the
            // calendar card top (group y=244).
            destPlateCenterX = 160
            destPlateBottomY = 221
        } else {
            setLandscapeLp(standbyAvatarHalo, 2, -4, 316, 316)
            standbyAvatarHalo.background = roundedBg(0x17FFFFFF, 158f)
            setLandscapeLp(standbyAvatarRim, 4, -2, 312, 312)
            standbyAvatarRim.background = roundedBg(0x75FFFFFF, 156f)
            setLandscapeLp(standbyPrimaryCard, 6, 0, 308, 308)
            standbyPrimaryCard.background = roundedBg(Color.WHITE, 154f)
            standbyPrimaryCard.outlineProvider = roundedOutline(154f)
            setLandscapeLp(standbyAvatarImage, 13, 28, 282, 282)
            setLandscapeLp(standbyAvatarVideo, 13, 28, 282, 282)
            standbyPrimaryTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, 27f)
            standbyPrimaryTitle.setPadding(54, 0, 54, 0)
            // Plate spans group y=284..314.
            destPlateCenterX = 160
            destPlateBottomY = 299
        }
        layoutDestPlate()
        val cardH = if (landscapeCalBand) 66 else 94
        setLandscapeLp(landscapeCalCard, 0, 244, 300, cardH)
        // Viewport height is an exact multiple of the 27px row
        // (54 = two rows, 27 = one row while the info band is
        // up), so a row-snapped scroll position never leaves a
        // half row at the bottom edge (layout15; cardH - 38
        // gave 56, showing a 2px sliver of the next row).
        val viewH = if (landscapeCalBand) 27 else 54
        val vpLp = landscapeCalViewport.layoutParams as FrameLayout.LayoutParams
        if (vpLp.height != viewH) {
            vpLp.height = viewH
            landscapeCalViewport.layoutParams = vpLp
        }
        val fadeLp = landscapeCalFade.layoutParams as FrameLayout.LayoutParams
        val fadeTop = 34 + viewH - 22
        if (fadeLp.topMargin != fadeTop) {
            fadeLp.topMargin = fadeTop
            landscapeCalFade.layoutParams = fadeLp
        }
        setPortraitBandOffset(landscapeCalBand)
        setWeeklyBandOffset(landscapeCalBand)
    }

    // Event text matches the weekly forecast's date labels (15px),
    // as does the time column. All-day events get a faint mint
    // wash across the row so they read as day-spanning at a
    // glance, distinct from timed rows; the 終日 label stays.
    private fun landscapeCalEventRow(time: String, title: String, allDay: Boolean): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        if (allDay) {
            row.setPadding(6, 0, 6, 0)
            row.background = roundedBg(0x2A3DD598, 6f, 0, 0)
        }
        row.addView(
            label(time, 15).apply {
                setTextColor(0xFFB4C1DF.toInt())
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(128, 27),
        )
        row.addView(
            label(title, 15).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, 27, 1f),
        )
        return row
    }

    private fun landscapeCalNoteRow(text: String, color: Int): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(
            label(text, 15).apply {
                setTextColor(color)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, 27, 1f),
        )
        return row
    }

    /**
     * Rebuilds the landscape calendar card from the current state.
     * The display decision is the shared calendarCardDisplay (the
     * same four states as the phone's card); the card shows one
     * day at a time — the tab selection from
     * calTabSelectedDate — and calendarTabDisplay picks that
     * day's rows or its empty label. The auto-scroll restarts
     * with each rebuild, so it always applies to the selected
     * day's list. Key-guarded: it only rebuilds when the display
     * actually changes, so the per-second clock tick can call it
     * freely.
     */
    private fun updateLandscapeCalendarCard() {
        if (portraitMode || !::landscapeCalCard.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val zone = java.time.ZoneId.systemDefault()
        val nowLdt = LocalDateTime.now()
        val today = nowLdt.toLocalDate()
        val selected = calTabSelectedDate(today)
        val groups = bucketizeCalendarEvents(st.calendarEvents, nowLdt, zone)
        val display = calendarCardDisplay(
            st.calendarFetchStatus, groups, today, st.calendarMessage,
        )
        val key = today.toString() + "|" + st.calendarSource.name + "|" +
            st.calendarFetchStatus.name + "|" + (st.calendarMessage ?: "") + "|" +
            landscapeCalBand + "|tab=" + selected + "|" +
            groups.joinToString("|") { g ->
                g.dayLabel + g.events.joinToString(",") { e -> e.startMs.toString() + ":" + e.summary }
            }
        if (key == lastLandscapeCalKey) return
        lastLandscapeCalKey = key
        val show = display !is CalendarCardDisplay.Hidden
        applyLandscapeCalendarLayout(show)
        if (!show) {
            landscapeCalCard.visibility = View.GONE
            stopLandscapeCalScroll()
            return
        }
        styleCalTab(landscapeCalTabToday, calTabOffset == 0, 11f)
        styleCalTab(landscapeCalTabTomorrow, calTabOffset == 1, 11f)
        landscapeCalRows.removeAllViews()
        landscapeCalRows.translationY = 0f
        // Row factories (not views) so an overflowing list can be
        // built twice: the duplicate copy below the first is what
        // makes the auto-scroll wrap seamlessly (layout18) — the
        // first event follows the last one from below instead of
        // the whole list snapping back to the top.
        val rowFactories = mutableListOf<() -> LinearLayout>()
        when (display) {
            is CalendarCardDisplay.Hidden -> Unit
            is CalendarCardDisplay.FetchFailed ->
                rowFactories += { landscapeCalNoteRow(L10n.t("載入失敗", "取得失敗", "Failed to load"), 0xFFFF949A.toInt()) }
            is CalendarCardDisplay.Message ->
                rowFactories += { landscapeCalNoteRow(display.text, 0xFFFF949A.toInt()) }
            is CalendarCardDisplay.Events -> {
                when (val tab = calendarTabDisplay(display.groups, selected, today)) {
                    is CalendarTabDisplay.Events -> {
                        val dayStartMs = tab.group.date.atStartOfDay(zone).toInstant().toEpochMilli()
                        for (e in tab.group.events.take(12)) {
                            val timeLabel = calendarTimeLabel(e, dayStartMs, zone)
                            rowFactories += {
                                landscapeCalEventRow(timeLabel, e.summary, e.allDay)
                            }
                        }
                    }
                    is CalendarTabDisplay.Empty ->
                        rowFactories += { landscapeCalNoteRow(tab.label, Color.WHITE) }
                }
            }
        }
        landscapeCalContentH = rowFactories.size * 27
        val viewportH =
            (landscapeCalViewport.layoutParams as FrameLayout.LayoutParams).height
        val copies = if (landscapeCalContentH > viewportH) 2 else 1
        repeat(copies) {
            for (factory in rowFactories) {
                landscapeCalRows.addView(
                    factory(),
                    LinearLayout.LayoutParams(MATCH_PARENT, 27),
                )
            }
        }
        // Pin the rows container to its full content height.
        // As WRAP_CONTENT inside the 54px viewport it was
        // measured AT_MOST 54, so every row past the second
        // was measured with height 0 — the scroll stepped
        // through blank space and events 3+ never appeared
        // (layout15 on-device). An explicit height makes the
        // viewport clip a genuinely tall child instead.
        val rowsLp = landscapeCalRows.layoutParams as FrameLayout.LayoutParams
        rowsLp.height = landscapeCalRows.childCount * 27
        landscapeCalRows.layoutParams = rowsLp
        landscapeCalCard.visibility = View.VISIBLE
        landscapeCalCard.post { restartLandscapeCalScroll() }
    }

    private fun stopLandscapeCalScroll() {
        landscapeCalJob?.cancel()
        landscapeCalJob = null
        if (::landscapeCalRows.isInitialized) landscapeCalRows.translationY = 0f
        if (::landscapeCalFade.isInitialized) landscapeCalFade.visibility = View.GONE
    }

    /**
     * Auto-scroll for the landscape calendar card: when the rows
     * overflow the fixed frame, the content crawls up smoothly
     * — this is a standby display, so nobody swipes it — in a
     * seamless loop (layout18): a duplicate copy of the rows
     * sits below the first, so after the last event the first
     * one follows from below with no snap back to the top,
     * matching how the owner reads the anniversary block.
     * Titles
     * ellipsize with …; there is deliberately
     * no horizontal marquee, so the only movement is vertical.
     * No scrollbar thumb (layout19). (The old bottom fade covered most of
     * the bottom row and made it look sliced even when fully
     * scrolled, so it stays hidden now.)
     */
    private fun restartLandscapeCalScroll() {
        stopLandscapeCalScroll()
        if (landscapeCalCard.visibility != View.VISIBLE) return
        // The rows container is measured AT_MOST the viewport, so
        // its measured height never exceeds the frame even when
        // the rows overflow — v9.2 read exactly that height, got
        // maxOff = 0 on every rebuild, and the scroll job (and
        // the fade) never started. Row heights are fixed
        // at 27px, so the content height is computed from the row
        // count, and the viewport height from its layout params.
        // One copy's height; when overflowing, the rows container
        // holds two copies (see updateLandscapeCalendarCard) and
        // the offset cycles over a single copy, which is exactly
        // where the duplicate begins — so wrapping the offset
        // back by contentH is invisible.
        val contentH = landscapeCalContentH
        val viewH = (landscapeCalViewport.layoutParams as FrameLayout.LayoutParams).height
        if (contentH <= viewH) return
        landscapeCalFade.visibility = View.GONE
        landscapeCalJob = uiScope.launch {
            suspend fun pause(ms: Long) {
                var waited = 0L
                while (waited < ms) {
                    val chunk = minOf(200L, ms - waited)
                    delay(chunk)
                    waited += chunk
                }
            }
            // Brief rest at the top so the first events can be
            // read before the crawl starts; after that it loops
            // continuously with no end pause — the duplicate
            // copy makes the wrap seamless (layout18).
            landscapeCalRows.translationY = 0f
            pause(2_500L)
            // Smooth crawl (~14px/s, a row in ~2s) rather than
            // row steps — the owner found the stepping busy.
            // The offset cycles over one copy's height: at
            // off == contentH the duplicate's first row sits
            // exactly where the original first row sat at
            // off == 0, so subtracting contentH changes nothing
            // on screen. No blank steps: the rows container is
            // pinned to its full (two-copy) height (see
            // updateLandscapeCalendarCard).
            var off = 0f
            var lastFrameNanos = 0L
            while (isActive) {
                if (!standbyContainer.isShown) {
                    pause(400L)
                    lastFrameNanos = 0L
                    continue
                }
                // Frame-synced (layout17): delay(16) is not
                // vsync-aligned, so steps landed unevenly.
                val frameNanos = awaitFrameNanos()
                if (lastFrameNanos > 0L) {
                    val dtMs = ((frameNanos - lastFrameNanos) / 1_000_000L)
                        .coerceIn(0L, 50L)
                    off += 14f * dtMs / 1_000f
                    if (off >= contentH) off -= contentH
                    landscapeCalRows.translationY = -off
                }
                lastFrameNanos = frameNanos
            }
        }
    }


    /** Suspends until the next display frame (vsync), returning
     *  its frame time in nanoseconds. */
    private suspend fun awaitFrameNanos(): Long =
        suspendCancellableCoroutine { cont ->
            Choreographer.getInstance().postFrameCallback { frameTimeNanos ->
                if (cont.isActive) cont.resume(frameTimeNanos)
            }
        }

    private fun renderCall(st: EchoMuseUiState) {
        updateCallRemainingText()
        callName.text = "" // name display removed; wave icon only
        // Header text follows the frame lead setting so text
        // and frame start counting down together (lead 15s ->
        // text from あと15秒, lead 30s -> from あと30秒). Only
        // when the frame is off (lead 0) does the text keep its
        // own last-5s warning.
        val textLeadSec = if (st.countdownFrameLeadSec > 0) {
            st.countdownFrameLeadSec
        } else {
            5
        }
        val countdown = st.callPhase == CallPhase.LISTENING &&
            st.hangupSeconds in 1..textLeadSec
        callHeaderText.setTextColor(if (countdown) st.countdownFrameColor else mint)
        callHeaderText.text = when (st.callPhase) {
            CallPhase.CONNECTING -> L10n.t("連線中", "接続中", "Connecting")
            CallPhase.WAKING_VM -> L10n.t("啟動中（通常 5〜15 秒）", "起動しています（通常5〜15秒）", "Starting up (usually 5-15s)")
            CallPhase.LISTENING -> if (countdown) L10n.t("${st.hangupSeconds} 秒後結束　說話即可繼續", "あと${st.hangupSeconds}秒で終了　話すと続きます", "Ending in ${st.hangupSeconds}s — speak to continue") else L10n.t("聆聽中", "聞いています", "Listening")
            CallPhase.THINKING -> L10n.t("思考中", "考えています", "Thinking")
            CallPhase.SPEAKING -> L10n.t("${st.museName} 說話中", "${st.museName} が話しています", "${st.museName} is speaking")
            CallPhase.IDLE -> ""
        }
        // Keep the surface attached while waiting for the first live frame.
        val live = st.callUsesVideo && st.liveVideoActive
        callLiveVideoView.visibility = when {
            live -> View.VISIBLE
            st.callUsesVideo -> View.INVISIBLE
            else -> View.GONE
        }
        if (live && st.liveVideoWidth > 0 && st.liveVideoHeight > 0 &&
            (st.liveVideoWidth != lastLiveVideoW || st.liveVideoHeight != lastLiveVideoH)) {
            lastLiveVideoW = st.liveVideoWidth
            lastLiveVideoH = st.liveVideoHeight
            applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
        }
        val assets = st.avatarAssets
        val clip = if (st.callUsesVideo) null else when (st.callPhase) {
            CallPhase.CONNECTING, CallPhase.WAKING_VM -> assets.wakingClip ?: assets.idleClip
            CallPhase.THINKING -> assets.workingClip ?: assets.idleClip
            else -> assets.idleClip
        }
        showClip(callAvatarVideo, clip, assets)
        val still = !live && loadedStillBitmap != null
        if (still) callAvatarImage.setImageBitmap(loadedStillBitmap)
        callAvatarImage.visibility = if (still) View.VISIBLE else View.GONE
        val visualize = !live && !still && clip == null
        stageVisualizer.visibility = if (visualize) View.VISIBLE else View.GONE
        if (visualize) stageVisualizer.updateState(st.callPhase, st.micRms)
        applyCaptionScale(st.captionScalePercent)
        val transcript = st.transcriptText.ifBlank {
            if (st.callPhase == CallPhase.LISTENING) L10n.t("請說話。", "どうぞ、お話しください。", "Go ahead, please speak.") else ""
        }
        if (transcript != lastRenderedTranscript) {
            lastRenderedTranscript = transcript
            captionTextView.text = transcript
            if (!userScrolledUp) scrollCaptionToBottom()
        }
        bargeInBtn.visibility = if (st.callPhase == CallPhase.SPEAKING) View.VISIBLE else View.GONE
    }

    private fun renderSetup(st: EchoMuseUiState) {
        val step = st.effectiveSetupStep
        setupCloseBtn.visibility = if (st.hasSdkToken && st.isPaired) View.VISIBLE else View.GONE

        setupPrimaryBtn.background = roundedBg(if (step == 2 && st.pairingWindowOpen) 0xFFF59E0B.toInt() else mint, 30f)
        when (step) {
            1 -> {
                setupStepHeader.text = L10n.t("SDK Token", "SDKトークン", "SDK token")
                setupTitle.text = L10n.t("設定 Token", "トークンの登録", "Register token")
                setupStatus.text = if (st.hasSdkToken) {
                    L10n.t("已設定: ${st.sdkTokenMasked}\n(${st.sdkTokenFingerprint})", "登録済み: ${st.sdkTokenMasked}\n(${st.sdkTokenFingerprint})", "Registered: ${st.sdkTokenMasked}\n(${st.sdkTokenFingerprint})")
                } else {
                    L10n.t("請設定在 gadgets.muse.ai 的 Settings > SDK tokens 核發的 48 字元 Token（mgst_...）。", "gadgets.muse.ai の Settings > SDK tokens で発行した 48文字のトークン（mgst_...）を登録してください。", "Register the 48-character token (mgst_...) issued under Settings > SDK tokens at gadgets.muse.ai.")
                }
                if (st.hasSdkToken) {
                    setupPrimaryBtn.text = L10n.t("下一步：配對 ▶", "次へ：ペアリング ▶", "Next: pairing ▶")
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(2) }
                    setupSecondaryBtn.visibility = View.VISIBLE
                    setupSecondaryBtn.text = L10n.t("變更", "変更", "Change")
                    setupSecondaryBtn.setOnClickListener { showTokenInputDialog() }
                } else {
                    setupPrimaryBtn.text = L10n.t("在畫面上輸入 Token", "画面でトークンを入力", "Enter token on screen")
                    setupPrimaryBtn.setOnClickListener { showTokenInputDialog() }
                    setupSecondaryBtn.visibility = View.GONE
                }

                setupHelpTitle.text = L10n.t("從電腦設定時", "PCから登録する場合", "Registering from a PC")
                setupHelp.text = L10n.t("用 USB 連接，在 repo 根目錄執行以下指令。\npwsh scripts/set-sdk-token.ps1 mgst_...", "USBで接続し、リポジトリ直下で次のコマンドを実行します。\npwsh scripts/set-sdk-token.ps1 mgst_...", "Connect via USB and run this from the repository root:\npwsh scripts/set-sdk-token.ps1 mgst_...")
            }
            2 -> {
                setupStepHeader.text = L10n.t("Bluetooth 配對", "Bluetooth ペアリング", "Bluetooth pairing")
                setupTitle.text = "${st.bleName}"
                if (st.pairingWindowOpen) {
                    val mm = st.pairingRemainingSec / 60
                    val ss = st.pairingRemainingSec % 60
                    setupStatus.text = L10n.t("📡 等待連線中（剩餘 %02d:%02d）\n%s", "📡 受付中（残り %02d:%02d）\n%s", "📡 Listening (%02d:%02d left)\n%s").format(mm, ss, st.pairingStatusText)
                    setupPrimaryBtn.text = L10n.t("停止等待連線", "受付を停止", "Stop listening")

                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.stopBlePairing() }
                } else {
                    setupStatus.text = st.pairingStatusText.ifEmpty { L10n.t("開始等待後，10 分鐘內可以連線。", "受付を開始すると、10分間接続できます。", "Start listening to allow connections for 10 minutes.") }
                    setupPrimaryBtn.text = L10n.t("開始等待連線（10 分鐘）", "受付を開始（10分間）", "Start listening (10 min)")
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.startBlePairing() }
                }
                setupSecondaryBtn.visibility = View.VISIBLE
                setupSecondaryBtn.text = L10n.t("◀ Token", "◀ トークン", "◀ Token")
                setupSecondaryBtn.setOnClickListener {
                    EchoMuseRuntime.stopBlePairing()
                    EchoMuseRuntime.openSetupStep(1)
                }

                setupHelpTitle.text = L10n.t("用手機的 Muse App 連線", "スマホの Muse アプリで接続", "Connect from the Muse app")
                setupHelp.text = L10n.t("在 Settings → Devices → Developer mode 啟用「Allow community devices」。\n", "Settings → Devices → Developer mode で「Allow community devices」を有効にします。\n", "Enable \"Allow community devices\" under Settings → Devices → Developer mode.\n") +
                    L10n.t("從「Add Device」選擇上方裝置，並連接到顯示的 Wi-Fi。", "「Add Device」から上のデバイスを選び、表示されたWi-Fiに接続してください。", "Pick the device above under \"Add Device\" and join the Wi-Fi it shows.")
            }
            else -> {
                setupStepHeader.text = L10n.t("連線完成", "接続完了", "Connected")
                setupTitle.text = L10n.t("✓ 已與 ${st.museName} 配對完成", "✓ ${st.museName} とペアリング完了", "✓ Paired with ${st.museName}")
                setupStatus.text = L10n.t("節點 ID: ${st.nodeId}\n狀態: ${st.linkStatusText}", "ノードID: ${st.nodeId}\n状態: ${st.linkStatusText}", "Node ID: ${st.nodeId}\nStatus: ${st.linkStatusText}")
                setupPrimaryBtn.text = L10n.t("開始智慧顯示 ▶", "スマートディスプレイを開始 ▶", "Start smart display ▶")

                setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(null) }
                setupSecondaryBtn.visibility = View.GONE

                setupHelpTitle.text = L10n.t("使用方式", "使い方", "How to use")
                setupHelp.text = L10n.t("・說「Hey Muse」，或按下待機畫面的「點一下說話」，就會開始即時語音對話。\n", "・「Hey Muse」と話しかけるか、待機画面の「タップして話す」を押すとリアルタイム音声対話が始まります。\n", "- Say \"Hey Muse\" or tap \"Tap to talk\" on the standby screen to start a realtime voice chat.\n") +
                    L10n.t("・說「さようなら」（再見），或按下右下角的「結束」，就會回到待機時鐘。", "・「さようなら」と言うか右下の「終了」を押すと待機時計に戻ります。", "- Say goodbye or tap \"End\" at the bottom right to return to the standby clock.")
            }
        }
    }

    private fun renderSettings(st: EchoMuseUiState) {
        // Matches the option-button corner radius used when the
        // overlay was built (larger on the portrait phone layout).
        val optRadius = if (portraitMode) resources.displayMetrics.widthPixels / 1080f * 38f else 24f
        fun TextView.selectOption(selected: Boolean) {
            if (tag == selected) return
            tag = selected
            isSelected = selected
            setTextColor(if (selected) ink else Color.WHITE)
            background = if (selected) roundedBg(mint, optRadius) else roundedBg(0x12FFFFFF, optRadius, 0x2BFFFFFF, 1)
        }
        if (wakeSwitch.isChecked != st.wakeWordEnabled) wakeSwitch.isChecked = st.wakeWordEnabled
        if (screenOffWakeSwitch.isChecked != st.screenOffWakeEnabled) {
            screenOffWakeSwitch.isChecked = st.screenOffWakeEnabled
        }
        wakeEngineButtons.forEach { (engine, button) -> button.selectOption(engine == st.wakeEngine) }
        micOwnerButtons.forEach { (owner, button) -> button.selectOption(owner == st.micOwner) }
        // The sensitivity chips only mean something while the wake
        // word is on: with it off they are greyed out and do not
        // take taps. The dim state is part of each chip's render
        // key (not a one-shot override after selectOption), so a
        // later render can never repaint the selected chip back to
        // mint while the toggle is off -- that was the bug behind
        // "OFFにしてもグレーアウトしない": the flip-only override
        // was undone by the next render's selectOption call.
        sensitivityDimmed = !st.wakeWordEnabled
        sensitivityCaption.setTextColor(if (sensitivityDimmed) 0xFF5B6B8C.toInt() else 0xFFB4C1DF.toInt())
        fun TextView.selectSensitivity(selected: Boolean) {
            val key: Any = if (sensitivityDimmed) "dim" else selected
            if (tag == key) return
            tag = key
            isSelected = selected && !sensitivityDimmed
            isEnabled = !sensitivityDimmed
            isClickable = !sensitivityDimmed
            when {
                sensitivityDimmed -> {
                    setTextColor(0xFF5B6B8C.toInt())
                    background = roundedBg(0x08FFFFFF, optRadius, 0x14FFFFFF, 1)
                }
                selected -> {
                    setTextColor(ink)
                    background = roundedBg(mint, optRadius)
                }
                else -> {
                    setTextColor(Color.WHITE)
                    background = roundedBg(0x12FFFFFF, optRadius, 0x2BFFFFFF, 1)
                }
            }
        }
        sensitivityButtons.forEach { (level, button) -> button.selectSensitivity(level == st.wakeSensitivity) }
        modeButtons.forEachIndexed { i, button -> button.selectOption((i == 1) == st.videoCallEnabled) }
        languageButtons.forEachIndexed { i, button -> button.selectOption(i == st.uiLang.ordinal) }
        sessionLimitButtons.forEach { (sec, button) -> button.selectOption(sec == st.sessionLimitSec) }
        // Slider sync: never fight the finger currently
        // dragging a bar (its own listener already updated
        // the value label and the runtime state).
        if (!captionScaleSlider.isPressed) {
            captionScaleSlider.progress = st.captionScalePercent
            captionScaleValue.text = "${st.captionScalePercent}%"
        }
        if (!silenceTimeoutSlider.isPressed) {
            silenceTimeoutSlider.progress =
                if (st.silenceTimeoutSec == 0) 118
                else (st.silenceTimeoutSec - 3).coerceIn(0, 117)
            silenceTimeoutValue.text =
                if (st.silenceTimeoutSec == 0) L10n.t("永不結束", "切らない", "Never") else L10n.t("${st.silenceTimeoutSec}秒", "${st.silenceTimeoutSec}秒", "${st.silenceTimeoutSec}s")
        }
        if (!frameLeadSlider.isPressed) {
            frameLeadSlider.progress = st.countdownFrameLeadSec
            frameLeadValue.text =
                if (st.countdownFrameLeadSec == 0) L10n.t("不顯示", "出さない", "Off")
                else L10n.t("${st.countdownFrameLeadSec}秒前", "${st.countdownFrameLeadSec}秒前", "${st.countdownFrameLeadSec}s before")
        }
        if (!frameWidthSlider.isPressed) {
            frameWidthSlider.progress = st.countdownFrameWidthDp
            frameWidthValue.text = "${st.countdownFrameWidthDp}dp"
        }
        frameColorButtons.forEach { (color, button) ->
            val selected = color == st.countdownFrameColor
            button.background = roundedBg(
                color, optRadius,
                if (selected) Color.WHITE else 0,
                if (selected) 4 else 0,
            )
            button.setTextColor(ink)
        }
        if (kioskSwitch.isChecked != st.kioskEnabled) kioskSwitch.isChecked = st.kioskEnabled
        detectionLogStatus.text = detectionLogSizeText(EchoMuseRuntime.detectionLogSizeBytes())
        if (boardSwitch.isChecked != st.boardEnabled) boardSwitch.isChecked = st.boardEnabled
        val region = st.boardRegion
        regionPrefButton.text = region?.prefName ?: L10n.t("未選擇", "未選択", "Not selected")
        regionAreaButton.text = region?.areaName ?: "—"
        regionCityButton.text = region?.cityName ?: "—"
        listOf(regionPrefButton, regionAreaButton, regionCityButton).forEach { btn ->
            btn.setTextColor(ink)
            btn.background = roundedBg(mint, optRadius)
        }
        tokenStatus.text = if (st.hasSdkToken) L10n.t("已設定", "登録済み", "Registered") else L10n.t("未設定", "未登録", "Not registered")
        pairStatus.text = st.bleName + " ・ " + if (st.isPaired) st.linkStatusText else L10n.t("未連線", "未接続", "Not connected")
        calendarSourceButtons.forEach { (source, button) ->
            button.selectOption(source == st.calendarSource)
        }
        val deviceCalText = when (st.deviceCalendarStatus) {
            DeviceCalendarStatus.OK -> L10n.t("裝置 OK", "端末OK", "Device OK")
            DeviceCalendarStatus.NO_PERMISSION -> L10n.t("裝置:需要權限", "端末:許可が必要", "Device: permission needed")
            DeviceCalendarStatus.NO_CALENDAR -> L10n.t("裝置:無行事曆", "端末:カレンダーなし", "Device: no calendar")
            DeviceCalendarStatus.FAILED -> L10n.t("裝置:載入失敗", "端末:取得失敗", "Device: load failed")
            DeviceCalendarStatus.UNKNOWN -> L10n.t("裝置:未確認", "端末:未確認", "Device: unknown")
        }
        calendarStatus.text = when (st.calendarSource) {
            CalendarSource.ICS ->
                if (st.calendarIcsSet) L10n.t("ICS 已設定", "ICS設定済み", "ICS set") else L10n.t("ICS 未設定", "ICS未設定", "ICS not set")
            CalendarSource.DEVICE -> deviceCalText
            CalendarSource.BOTH ->
                (if (st.calendarIcsSet) L10n.t("ICS 已設定", "ICS設定済み", "ICS set") else L10n.t("ICS 未設定", "ICS未設定", "ICS not set")) +
                    "・" + deviceCalText
        }
        calendarPermissionButton.visibility =
            if (st.deviceCalendarStatus == DeviceCalendarStatus.NO_PERMISSION ||
                checkSelfPermission(Manifest.permission.READ_CALENDAR) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                View.VISIBLE
            } else {
                View.GONE
            }
        destStatus.text = st.destLabel +
            if (st.destEntryCount > 0) L10n.t("（${st.destEntryCount} 個）", "（${st.destEntryCount}件）", " (${st.destEntryCount})") else ""
        slideshowStatus.text = when {
            st.slideshowCount == 0 -> L10n.t("未設定", "未登録", "Not registered")
            st.slideshowPinnedIndex >= 0 -> L10n.t("${st.slideshowCount} 張・固定中", "${st.slideshowCount}枚・固定中", "${st.slideshowCount} photos, pinned")
            else -> L10n.t("${st.slideshowCount} 張", "${st.slideshowCount}枚", "${st.slideshowCount} photos")
        }
        transitionButton.text = transitionLabel(st.slideshowTransition)
        photoQualityButtons.forEach { (quality, button) ->
            button.selectOption(quality == st.photoQuality)
        }
        photoQualityHint.text = st.photoQuality.displaySizeHint
        remotePhotoQualityButtons.forEach { (quality, button) ->
            button.selectOption(quality == st.remotePhotoQuality)
        }
        remotePhotoQualityHint.text = st.remotePhotoQuality.displaySizeHint
        if (!remoteBurstCountSlider.isPressed) {
            remoteBurstCountSlider.progress = st.remoteBurstCount
            remoteBurstCountValue.text = L10n.t("${st.remoteBurstCount} 張", "${st.remoteBurstCount} 枚", "${st.remoteBurstCount}")
        }
        if (!remoteBurstIntervalSlider.isPressed) {
            val p = (st.remoteBurstIntervalTenths / 5).coerceIn(1, 20)
            remoteBurstIntervalSlider.progress = p
            remoteBurstIntervalValue.text = "${p / 2}.${if (p % 2 == 0) 0 else 5}" + L10n.t("秒", "秒", "s")
        }
        burstPhotoQualityButtons.forEach { (quality, button) ->
            button.selectOption(quality == st.burstPhotoQuality)
        }
        burstPhotoQualityHint.text = st.burstPhotoQuality.displaySizeHint
        if (!burstCountSlider.isPressed) {
            burstCountSlider.progress = st.burstCount
            burstCountValue.text = L10n.t("${st.burstCount} 張", "${st.burstCount} 枚", "${st.burstCount}")
        }
        if (!burstIntervalSlider.isPressed) {
            val p = (st.burstIntervalTenths / 5).coerceIn(1, 20)
            burstIntervalSlider.progress = p
            burstIntervalValue.text = "${p / 2}.${if (p % 2 == 0) 0 else 5}" + L10n.t("秒", "秒", "s")
        }
        if (!securityDelaySlider.isPressed) {
            securityDelaySlider.progress = st.securityStartDelayMin
            securityDelayValue.text =
                if (st.securityStartDelayMin == 0) L10n.t("立即", "すぐ", "Now")
                else L10n.t("${st.securityStartDelayMin} 分鐘後", "${st.securityStartDelayMin} 分後", "in ${st.securityStartDelayMin} min")
        }
        if (photoReplySpeechSwitch.isChecked != st.photoReplySpeechEnabled) photoReplySpeechSwitch.isChecked = st.photoReplySpeechEnabled
        if (securityAlarmSwitch.isChecked != st.securityAlarmEnabled) securityAlarmSwitch.isChecked = st.securityAlarmEnabled
        if (!securitySensitivitySlider.isPressed) {
            securitySensitivitySlider.progress = st.securitySensitivity
            securitySensitivityValue.text = "${st.securitySensitivity}"
        }
        if (!securityCooldownSlider.isPressed) {
            val p = (st.securityCooldownSec / 10).coerceIn(1, 60)
            securityCooldownSlider.progress = p
            val sec = p * 10
            securityCooldownValue.text = if (sec < 60) L10n.t("${sec}秒", "${sec}秒", "${sec}s")
                else if (sec % 60 == 0) L10n.t("${sec / 60} 分鐘", "${sec / 60} 分", "${sec / 60} min")
                else L10n.t("${sec / 60} 分 ${sec % 60} 秒", "${sec / 60}分${sec % 60}秒", "${sec / 60}m ${sec % 60}s")
        }
        if (!securityDailyLimitSlider.isPressed) {
            val p = (st.securityDailyLimit / 10).coerceIn(1, 50)
            securityDailyLimitSlider.progress = p
            securityDailyLimitValue.text = L10n.t("${p * 10} 張", "${p * 10} 枚", "${p * 10}")
        }
        if (nightScheduleSwitch.isChecked != st.nightScheduleEnabled) {
            nightScheduleSwitch.isChecked = st.nightScheduleEnabled
        }
        val nightStartText = "%02d:%02d".format(st.nightStartMin / 60, st.nightStartMin % 60)
        if (nightStartButton.text != nightStartText) nightStartButton.text = nightStartText
        val nightEndText = "%02d:%02d".format(st.nightEndMin / 60, st.nightEndMin % 60)
        if (nightEndButton.text != nightEndText) nightEndButton.text = nightEndText
    }

    private fun stillCacheKey(assets: AvatarAssets): String? {
        val file = assets.stillFile?.takeIf { it.isFile } ?: return null
        return "${assets.ownerKey}|${file.absolutePath}|${assets.revision}|${assets.stillVersion}|${file.lastModified()}|${file.length()}"
    }

    private fun ensureStillBitmapLoaded(assets: AvatarAssets) {
        val key = stillCacheKey(assets)
        if (key == loadedStillKey) return
        loadedStillKey = key
        val path = assets.stillFile?.takeIf { it.isFile }?.absolutePath
        loadedStillBitmap = if (path != null) {
            try {
                BitmapFactory.decodeFile(path)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun avatarVideo() = TextureView(this).apply {
        visibility = View.GONE
        isOpaque = false
        val view = this
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (resumed && view.isShown) renderState(EchoMuseRuntime.state.value)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                if (view === clipTarget) clipPlayer?.let { applyAspectFitMatrix(view, it.videoWidth, it.videoHeight) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (view === clipTarget) releaseClip()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    private fun showClip(view: TextureView, file: File?, assets: AvatarAssets) {
        view.visibility = if (file == null) View.GONE else View.VISIBLE
        if (view === clipTarget && playingClip == file && playingAssets == assets) return
        releaseClip()
        if (!resumed || file == null) return
        val texture = view.surfaceTexture ?: return
        val player = MediaPlayer()
        clipPlayer = player
        clipTarget = view
        playingClip = file
        playingAssets = assets
        try {
            player.setDataSource(file.absolutePath)
            val surface = Surface(texture)
            try {
                player.setSurface(surface)
            } finally {
                surface.release()
            }
            player.setVolume(0f, 0f)
            player.isLooping = true
            player.setOnVideoSizeChangedListener { mp, w, h ->
                if (mp === clipPlayer) applyAspectFitMatrix(view, w, h)
            }
            player.setOnPreparedListener { if (it === clipPlayer) it.start() }
            player.setOnErrorListener { mp, _, _ ->
                if (mp === clipPlayer) releaseClip()
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            releaseClip()
        }
    }

    private fun releaseClip() {
        val player = clipPlayer
        clipPlayer = null
        clipTarget = null
        playingClip = null
        playingAssets = null
        player?.release()
    }

    private fun applyAspectFitMatrix(view: TextureView, videoW: Int, videoH: Int) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val viewAspect = vw / vh
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > viewAspect) {
            scaleX = 1f
            scaleY = viewAspect / videoAspect
        } else {
            scaleX = videoAspect / viewAspect
            scaleY = 1f
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        view.setTransform(m)
    }

    private fun roundedOutline(radiusPx: Float): ViewOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private fun roundedBg(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int = 0,
        strokeWidthPx: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
