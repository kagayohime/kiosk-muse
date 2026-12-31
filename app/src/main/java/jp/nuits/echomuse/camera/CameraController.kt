package jp.nuits.echomuse.camera

import jp.nuits.echomuse.L10n

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** One captured still, already fitted to the SDK's 2 MiB cap. */
data class CapturedPhoto(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    /** True when the raw max-quality JPEG exceeded 2 MiB and had
     *  to be re-encoded / resized down to fit. */
    val wasReduced: Boolean,
)

/**
 * Photo quality steps (layout28), chosen separately for the
 * normal snapshot and for the future security burst. The shot
 * itself is always taken at maximum resolution / quality 100;
 * the step then decides the long-edge cap and the JPEG quality
 * of the image that is sent. MAX keeps the raw camera JPEG
 * untouched (the layout25 behaviour); the other steps
 * downscale + re-encode. Size hints are rough on-device
 * estimates for the front camera's 3:4 stills.
 */
enum class PhotoQuality(
    val label: String,
    /** Long-edge cap in px; 0 = the camera's maximum. */
    val maxLongEdgePx: Int,
    val jpegQuality: Int,
    /** Short size estimate shown beside the settings chips. */
    val sizeHint: String,
    /** Fuller description for the web setup page (Traditional Chinese). */
    val detail: String,
    val detailJa: String,
    val detailEn: String,
) {
    MAX("最高", 0, 100, "約1〜2MB", "最高解析度・JPEG品質100・約1〜2MB", "最大解像度・JPEG品質100・約1〜2MB", "Max resolution, JPEG quality 100, ~1-2MB"),
    HIGH("高", 1600, 90, "約0.5〜1MB", "長邊1600px・JPEG品質90・約0.5〜1MB", "長辺1600px・JPEG品質90・約0.5〜1MB", "Long edge 1600px, JPEG quality 90, ~0.5-1MB"),
    MEDIUM("中", 1280, 85, "約200〜400KB", "長邊1280px・JPEG品質85・約200〜400KB", "長辺1280px・JPEG品質85・約200〜400KB", "Long edge 1280px, JPEG quality 85, ~200-400KB"),
    LOW("低", 800, 80, "約100〜200KB", "長邊800px・JPEG品質80・約100〜200KB", "長辺800px・JPEG品質80・約100〜200KB", "Long edge 800px, JPEG quality 80, ~100-200KB"),
    ;

    /** layout36: settings-chip label in the UI language. The
     *  Japanese [label] stays the canonical value (status JSON,
     *  web setup, remote settings vocabulary). */
    val displayLabel: String
        get() = when (this) {
            MAX -> L10n.t(label, label, "Max")
            HIGH -> L10n.t(label, label, "High")
            MEDIUM -> L10n.t(label, label, "Med")
            LOW -> L10n.t(label, label, "Low")
        }

    /** Web setup description in the UI language. */
    val displayDetail: String
        get() = L10n.t(detail, detailJa, detailEn)

    val displaySizeHint: String
        get() = L10n.t(sizeHint, sizeHint, sizeHint.replace("約", "~"))

    companion object {
        fun parse(name: String?, fallback: PhotoQuality): PhotoQuality =
            entries.firstOrNull { it.name == name } ?: fallback
    }
}

/**
 * Front-camera still capture for the "Muse見て" feature
 * (layout25). Two-stage flow driven by device commands:
 *
 *  1. [openPreview] starts the front camera and streams into the
 *     TextureView the UI overlay provides via [bindPreviewSurface]
 *     (the user checks what is in frame first).
 *  2. [captureAndClose] takes the still at the camera's maximum
 *     JPEG resolution and quality 100, then closes the camera.
 *     The chosen [PhotoQuality] step is applied to the sent
 *     image (MAX = untouched); if the result still exceeds the
 *     SDK's 2 MiB attachment cap it is re-encoded further
 *     (quality steps first, then resize), only as much as
 *     needed to fit.
 *  3. [close] cancels the preview without a shot.
 *
 * The camera is never opened while the feature toggle is off;
 * that gate lives in the runtime, this object only runs the
 * hardware once asked. All entry points are serialized on
 * [mutex] so a preview, a shot and a cancel cannot interleave.
 */
object CameraController {
    private const val MAX_BYTES = 2 * 1024 * 1024

    private val mutex = Mutex()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var previewSurface: Surface? = null
    /** layout28 security watch: low-res YUV reader feeding the
     *  frame-difference motion detector while the JPEG reader
     *  stays ready for burst stills in the same session. */
    private var motionReader: ImageReader? = null
    @Volatile
    var securityOpen: Boolean = false
        private set
    /** layout29 remote capture: a camera session opened just
     *  for a remote burst (security mode off). While the
     *  security watch is up the burst borrows that session
     *  instead and this stays false. */
    @Volatile
    var remoteOpen: Boolean = false
        private set
    @Volatile
    private var motionListener: (() -> Unit)? = null
    @Volatile
    private var motionThresholdFraction: Float = 0.03f
    private var prevMotionGrid: ByteArray? = null
    private var motionStreak: Int = 0
    private var lastMotionFrameMs: Long = 0L
    private var securityOpenedAtMs: Long = 0L
    private var sensorOrientation: Int = 270
    private var frontFacing: Boolean = true
    private var jpegSize: Size? = null

    /** Completed by the UI when the overlay TextureView's surface
     *  is ready (or replaced by a fresh deferred on close). */
    @Volatile
    private var surfaceWaiter = CompletableDeferred<SurfaceTexture>()

    @Volatile
    var previewOpen: Boolean = false
        private set

    /** UI hook: the preview overlay's TextureView became ready. */
    fun bindPreviewSurface(texture: SurfaceTexture) {
        if (!surfaceWaiter.isCompleted) surfaceWaiter.complete(texture)
    }

    /** UI hook: the overlay went away; forget its surface. */
    fun unbindPreviewSurface() {
        surfaceWaiter = CompletableDeferred()
    }

    private fun ensureHandler(): Handler {
        handler?.let { return it }
        val t = HandlerThread("kiosk-camera").apply { start() }
        thread = t
        return Handler(t.looper).also { handler = it }
    }

    private class CameraChoice(
        val id: String,
        val characteristics: CameraCharacteristics,
        val front: Boolean,
    )

    private fun chooseCamera(context: Context): CameraChoice {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        var fallback: CameraChoice? = null
        for (id in manager.cameraIdList) {
            val chars = manager.getCameraCharacteristics(id)
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            val choice = CameraChoice(id, chars, facing == CameraCharacteristics.LENS_FACING_FRONT)
            if (choice.front) return choice
            if (fallback == null) fallback = choice
        }
        return fallback ?: throw IllegalStateException("找不到相機")
    }

    private fun largestJpegSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: throw IllegalStateException("無法取得相機解析度資訊")
        val sizes = map.getOutputSizes(ImageFormat.JPEG)
            ?: throw IllegalStateException("不支援 JPEG 拍攝")
        // Highest quality first (owner request): the largest
        // resolution the front camera offers.
        return sizes.maxByOrNull { it.width.toLong() * it.height }
            ?: throw IllegalStateException("不支援 JPEG 拍攝")
    }

    private fun previewSize(chars: CameraCharacteristics, jpeg: Size): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: return Size(1280, 720)
        // Match the still's aspect ratio (in sensor coordinates,
        // so orientation does not matter: compare the long/short
        // ratio) so the preview frames exactly what the photo
        // will contain. Among near-matches take the largest up
        // to roughly 720p/960p: crisp enough to frame the shot
        // without heating the phone. layout25 took the largest
        // area regardless of aspect, which could pick e.g. a
        // 16:9 preview for a 4:3 still.
        val target = maxOf(jpeg.width, jpeg.height).toFloat() /
            minOf(jpeg.width, jpeg.height).coerceAtLeast(1)
        fun aspectError(s: Size): Float {
            val r = maxOf(s.width, s.height).toFloat() /
                minOf(s.width, s.height).coerceAtLeast(1)
            return kotlin.math.abs(r - target)
        }
        val capped = sizes.filter {
            maxOf(it.width, it.height) <= 1280 && minOf(it.width, it.height) <= 960
        }
        val pool = capped.ifEmpty { sizes.toList() }
        val bestError = pool.minOfOrNull { aspectError(it) } ?: return Size(1280, 720)
        return pool
            .filter { aspectError(it) <= bestError + 0.02f }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: Size(1280, 720)
    }

    /** Low resolution for motion detection: the smallest YUV
     *  size that is still at least 320x240-ish, capped at
     *  640x480, so frame differencing stays cheap on the
     *  Snapdragon 480 and the JPEG still can share the session. */
    private fun motionSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)
            ?: return Size(320, 240)
        val capped = sizes.filter { it.width <= 640 && it.height <= 480 }
        val pool = capped.ifEmpty { sizes.toList() }
        return pool.minByOrNull {
            kotlin.math.abs(it.width.toLong() * it.height - 320L * 240L)
        } ?: Size(320, 240)
    }

    /**
     * Frame-difference motion detection on the Y plane,
     * sampled onto a 64x48 grid and throttled to ~6 fps. A
     * frame counts as motion when the fraction of grid cells
     * whose brightness moved by more than 28 exceeds
     * [motionThresholdFraction]; two consecutive such frames
     * fire [motionListener] once (the runtime then applies
     * its burst / cooldown / daily-limit policy). The first
     * two seconds after opening are ignored while auto
     * exposure settles, and the baseline updates every
     * processed frame so slow light changes are absorbed.
     */
    private fun onMotionFrame(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastMotionFrameMs < 150L) return
            lastMotionFrameMs = now
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val gridW = 64
            val gridH = 48
            val grid = ByteArray(gridW * gridH)
            for (gy in 0 until gridH) {
                val y = (gy * image.height / gridH).coerceAtMost(image.height - 1)
                for (gx in 0 until gridW) {
                    val x = (gx * image.width / gridW).coerceAtMost(image.width - 1)
                    val idx = y * rowStride + x * pixelStride
                    grid[gy * gridW + gx] =
                        if (idx in 0 until buffer.capacity()) buffer.get(idx) else 0
                }
            }
            val prev = prevMotionGrid
            prevMotionGrid = grid
            if (prev == null || now - securityOpenedAtMs < 2_000L) {
                motionStreak = 0
                return
            }
            var changed = 0
            for (i in grid.indices) {
                val diff = (grid[i].toInt() and 0xFF) - (prev[i].toInt() and 0xFF)
                if (diff > 28 || diff < -28) changed++
            }
            val fraction = changed.toFloat() / grid.size
            if (fraction >= motionThresholdFraction) {
                motionStreak++
                if (motionStreak >= 2) {
                    motionStreak = 0
                    motionListener?.invoke()
                }
            } else {
                motionStreak = 0
            }
        } catch (_: Exception) {
            // A dropped frame must never kill the watch.
        } finally {
            image.close()
        }
    }

    /** What the UI needs to size the preview card before the
     *  camera opens: the stream size that will be used and how
     *  the sensor sits relative to the device's natural
     *  orientation. */
    data class PreviewInfo(
        val size: Size,
        val sensorOrientation: Int,
        val frontFacing: Boolean,
    )

    fun previewInfo(context: Context): PreviewInfo {
        val choice = chooseCamera(context)
        val jpeg = largestJpegSize(choice.characteristics)
        return PreviewInfo(
            size = previewSize(choice.characteristics, jpeg),
            sensorOrientation =
                choice.characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270,
            frontFacing = choice.front,
        )
    }

    /**
     * Aspect ratio (width / height) of the preview as it
     * appears upright on screen for the given display
     * rotation, after [previewTransform] rotates it upright:
     * portrait content in portrait use (e.g. 3:4), landscape
     * in landscape use (4:3). Relative rotation 90/270 means
     * width and height swap. layout25 sized the card as a
     * fixed landscape-ish shape in both orientations and
     * applied no transform, so in landscape the preview was
     * both sideways and stretched (verified on device).
     */
    fun displayedPreviewAspect(info: PreviewInfo, displayRotationDegrees: Int): Float {
        val relative = if (info.frontFacing) {
            (info.sensorOrientation + displayRotationDegrees) % 360
        } else {
            (info.sensorOrientation - displayRotationDegrees + 360) % 360
        }
        val w = info.size.width.toFloat()
        val h = info.size.height.toFloat().coerceAtLeast(1f)
        return if (relative == 90 || relative == 270) h / w else w / h
    }

    @SuppressLint("MissingPermission")
    private suspend fun openDevice(
        context: Context,
        withPreview: Boolean,
        withMotion: Boolean = false,
    ): CameraDevice {
        val choice = chooseCamera(context)
        frontFacing = choice.front
        sensorOrientation =
            choice.characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
        val size = largestJpegSize(choice.characteristics)
        jpegSize = size
        val h = ensureHandler()
        val imageReader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
        reader = imageReader
        val surfaces = mutableListOf(imageReader.surface)
        if (withMotion) {
            val mSize = motionSize(choice.characteristics)
            val yuvReader = ImageReader.newInstance(
                mSize.width, mSize.height, ImageFormat.YUV_420_888, 2,
            )
            motionReader = yuvReader
            yuvReader.setOnImageAvailableListener({ r -> onMotionFrame(r) }, h)
            surfaces.add(yuvReader.surface)
        }
        if (withPreview) {
            val texture = withTimeout(5_000L) { surfaceWaiter.await() }
            val pSize = previewSize(choice.characteristics, size)
            texture.setDefaultBufferSize(pSize.width, pSize.height)
            val surface = Surface(texture)
            previewSurface = surface
            surfaces.add(surface)
        }
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cam = suspendCoroutine<CameraDevice> { cont ->
            manager.openCamera(
                choice.id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) = cont.resume(camera)
                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        cont.resumeWithException(IllegalStateException("相機已中斷連線"))
                    }
                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        cont.resumeWithException(IllegalStateException("相機錯誤 ($error)"))
                    }
                },
                h,
            )
        }
        device = cam
        val sess = suspendCoroutine<CameraCaptureSession> { cont ->
            @Suppress("DEPRECATION")
            cam.createCaptureSession(
                surfaces,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) = cont.resume(s)
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        cont.resumeWithException(IllegalStateException("無法建立相機拍攝工作階段"))
                    }
                },
                h,
            )
        }
        session = sess
        return cam
    }

    private fun startRepeatingPreview() {
        val cam = device ?: return
        val sess = session ?: return
        val surface = previewSurface ?: motionReader?.surface ?: return
        val request = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }.build()
        sess.setRepeatingRequest(request, null, handler)
    }

    /**
     * Stage 1: open the front camera and show the preview. The
     * UI must have bound its TextureView surface (the runtime
     * flips the preview state first, then calls this).
     */
    suspend fun openPreview(context: Context) {
        mutex.withLock {
            if (securityOpen) {
                throw IllegalStateException("保全模式中無法開啟預覽")
            }
            if (remoteOpen) {
                throw IllegalStateException("遠端拍攝中無法開啟預覽")
            }
            if (previewOpen) return
            try {
                openDevice(context, withPreview = true)
                startRepeatingPreview()
                previewOpen = true
            } catch (e: Exception) {
                closeLocked()
                throw e
            }
        }
    }

    /**
     * Stage 2: take the still (from the open preview when there
     * is one, otherwise opening the camera just for the shot)
     * and close the camera either way.
     */
    suspend fun captureAndClose(
        context: Context,
        quality: PhotoQuality = PhotoQuality.MAX,
    ): CapturedPhoto {
        mutex.withLock {
            if (remoteOpen) {
                throw IllegalStateException("遠端拍攝中")
            }
            if (securityOpen) {
                // A normal snapshot during the security watch
                // borrows the watch session and leaves it up.
                val raw = captureStill(context)
                return applyQuality(raw, quality)
            }
            try {
                if (device == null) {
                    openDevice(context, withPreview = false)
                }
                val raw = captureStill(context)
                return applyQuality(raw, quality)
            } finally {
                closeLocked()
            }
        }
    }

    /**
     * layout28 security watch: opens the front camera with a
     * low-res YUV stream for motion detection plus the JPEG
     * reader for burst stills. [sensitivity] 1 (least
     * sensitive) .. 10 (most) maps to the changed-cell
     * fraction that counts as motion. Any open preview is
     * closed first. [onMotion] fires on the camera thread;
     * the runtime hops to its own scope and applies burst /
     * cooldown / daily-limit policy there.
     */
    suspend fun openSecurity(
        context: Context,
        sensitivity: Int,
        onMotion: () -> Unit,
    ) {
        // layout29: never tear down a remote burst that is
        // using the camera; wait for it to finish first (the
        // wait is outside the mutex so its captures proceed).
        while (true) {
            while (remoteOpen) delay(300L)
            var opened = false
            mutex.withLock {
                if (securityOpen) {
                    opened = true
                    return@withLock
                }
                if (remoteOpen) return@withLock
                closeLocked()
                motionThresholdFraction = motionThresholdFor(sensitivity)
                motionListener = onMotion
                prevMotionGrid = null
                motionStreak = 0
                lastMotionFrameMs = 0L
                try {
                    openDevice(context, withPreview = false, withMotion = true)
                    startRepeatingPreview()
                    securityOpenedAtMs = android.os.SystemClock.elapsedRealtime()
                    securityOpen = true
                    opened = true
                } catch (e: Exception) {
                    motionListener = null
                    closeLocked()
                    throw e
                }
            }
            if (opened) return
        }
    }

    /**
     * layout29 remote capture session (security mode off):
     * opens the front camera once for a whole burst so the
     * interval between shots is the configured one, not
     * reopen time. Throws when the security watch already
     * owns the camera — the runtime then borrows that
     * session via [captureSecurityStill] instead.
     */
    suspend fun openRemote(context: Context) {
        mutex.withLock {
            if (securityOpen) {
                throw IllegalStateException("保全模式監控中")
            }
            if (remoteOpen) return
            closeLocked()
            try {
                openDevice(context, withPreview = false)
                remoteOpen = true
            } catch (e: Exception) {
                closeLocked()
                throw e
            }
        }
    }

    /** One still from the open remote session. */
    suspend fun captureRemoteStill(
        context: Context,
        quality: PhotoQuality,
    ): CapturedPhoto {
        mutex.withLock {
            if (!remoteOpen) {
                throw IllegalStateException("遠端拍攝尚未開始")
            }
            val raw = captureStill(context)
            return applyQuality(raw, quality)
        }
    }

    /** Ends the remote session and closes the camera.
     *  Never tears down the security watch. */
    suspend fun closeRemote() {
        mutex.withLock {
            if (remoteOpen) closeLocked()
        }
    }

    /** Changed-cell fraction for sensitivity 1..10: 10% down
     *  to 0.8%, roughly exponential (5 -> about 3.3%). */
    fun motionThresholdFor(sensitivity: Int): Float {
        val s = sensitivity.coerceIn(1, 10)
        return (0.10 * Math.pow(0.08, (s - 1) / 9.0)).toFloat()
    }

    /** Updates the detector sensitivity while watching. */
    fun setMotionSensitivity(sensitivity: Int) {
        motionThresholdFraction = motionThresholdFor(sensitivity)
    }

    /** One burst still from the open security session. */
    suspend fun captureSecurityStill(
        context: Context,
        quality: PhotoQuality,
    ): CapturedPhoto {
        mutex.withLock {
            if (!securityOpen) {
                throw IllegalStateException("保全模式尚未開始")
            }
            val raw = captureStill(context)
            return applyQuality(raw, quality)
        }
    }

    /** Ends the security watch and closes the camera.
     *  A remote burst borrowing the watch session will see
     *  its next capture fail and report the partial count;
     *  a remote session of its own is left alone. */
    suspend fun closeSecurity() {
        mutex.withLock {
            motionListener = null
            if (!remoteOpen) closeLocked()
        }
    }

    /** Cancel: close the preview without taking a photo.
     *  Never tears down the security watch or a remote burst. */
    suspend fun close() {
        mutex.withLock {
            if (!securityOpen && !remoteOpen) closeLocked()
        }
    }

    private fun closeLocked() {
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { motionReader?.close() } catch (_: Exception) {}
        try { previewSurface?.release() } catch (_: Exception) {}
        session = null
        device = null
        reader = null
        motionReader = null
        previewSurface = null
        previewOpen = false
        securityOpen = false
        remoteOpen = false
        prevMotionGrid = null
        motionStreak = 0
        surfaceWaiter = CompletableDeferred()
    }

    private suspend fun captureStill(context: Context): ByteArray {
        val cam = device ?: throw IllegalStateException("相機尚未開啟")
        val sess = session ?: throw IllegalStateException("相機尚未開啟")
        val imageReader = reader ?: throw IllegalStateException("相機尚未開啟")
        val result = CompletableDeferred<ByteArray>()
        imageReader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage()
            if (image != null) {
                try {
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    if (!result.isCompleted) result.complete(bytes)
                } catch (e: Exception) {
                    if (!result.isCompleted) result.completeExceptionally(e)
                } finally {
                    image.close()
                }
            }
        }, handler)
        val rotation = displayRotationDegrees(context)
        val jpegOrientation = if (frontFacing) {
            (sensorOrientation + rotation) % 360
        } else {
            (sensorOrientation - rotation + 360) % 360
        }
        val request = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(imageReader.surface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            // Always capture at the highest quality; the
            // PhotoQuality step (and the 2 MiB cap) reduce the
            // sent image afterwards, never the source shot.
            set(CaptureRequest.JPEG_QUALITY, 100.toByte())
            set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
        }.build()
        sess.capture(request, null, handler)
        return withTimeout(10_000L) { result.await() }
    }

    private fun displayRotationDegrees(context: Context): Int {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        @Suppress("DEPRECATION")
        return when (wm?.defaultDisplay?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    /**
     * Applies the chosen [PhotoQuality] step to the raw shot.
     * MAX keeps the max-resolution / quality-100 JPEG untouched
     * unless it exceeds the SDK's 2 MiB cap. The other steps
     * downscale to their long-edge cap and re-encode at their
     * JPEG quality. Either way, a result over the cap is then
     * re-encoded at descending quality, and only resized if
     * quality alone is not enough (the layout25 safety net).
     */
    private suspend fun applyQuality(
        raw: ByteArray,
        quality: PhotoQuality,
    ): CapturedPhoto =
        withContext(Dispatchers.Default) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            if (quality == PhotoQuality.MAX && raw.size <= MAX_BYTES) {
                return@withContext CapturedPhoto(raw, bounds.outWidth, bounds.outHeight, false)
            }
            var bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                ?: throw IllegalStateException("無法讀取拍攝影像")
            // The camera JPEG may carry its rotation only in
            // EXIF; re-encoding would drop it, so bake the
            // orientation into the pixels first.
            bitmap = applyExifRotation(raw, bitmap)
            val longEdge = maxOf(bitmap.width, bitmap.height)
            if (quality.maxLongEdgePx > 0 && longEdge > quality.maxLongEdgePx) {
                val scale = quality.maxLongEdgePx.toFloat() / longEdge
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }
            fun encode(q: Int): ByteArray {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, q, out)
                return out.toByteArray()
            }
            val first = encode(quality.jpegQuality)
            if (first.size <= MAX_BYTES) {
                return@withContext CapturedPhoto(first, bitmap.width, bitmap.height, true)
            }
            var q = minOf(95, quality.jpegQuality - 5)
            while (q >= 60) {
                val bytes = encode(q)
                if (bytes.size <= MAX_BYTES) {
                    return@withContext CapturedPhoto(bytes, bitmap.width, bitmap.height, true)
                }
                q -= 5
            }
            while (bitmap.width > 640 && bitmap.height > 480) {
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * 0.85f).toInt(),
                    (bitmap.height * 0.85f).toInt(),
                    true,
                )
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
                val bytes = encode(minOf(85, quality.jpegQuality))
                if (bytes.size <= MAX_BYTES) {
                    return@withContext CapturedPhoto(bytes, bitmap.width, bitmap.height, true)
                }
            }
            CapturedPhoto(
                encode(minOf(70, quality.jpegQuality)),
                bitmap.width,
                bitmap.height,
                true,
            )
        }

    private fun applyExifRotation(jpeg: ByteArray, bitmap: Bitmap): Bitmap {
        val orientation = try {
            val exif = android.media.ExifInterface(java.io.ByteArrayInputStream(jpeg))
            exif.getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Exception) {
            android.media.ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    /**
     * TextureView transform for the preview (the standard
     * Camera2 configureTransform). Verified on device
     * 2026-12-31: in portrait the stream already arrives
     * upright, but in landscape it is rotated 90 degrees
     * sideways (plants lying on their side), because layout25
     * never applied a transform. For display rotation
     * 90/270 this rotates the texture back upright
     * (-90/+90 respectively) and center-crops so the aspect
     * ratio is not stretched; the UI also sizes the card to
     * [displayedPreviewAspect] so the crop is ~zero.
     */
    fun previewTransform(
        view: TextureView,
        info: PreviewInfo,
        displayRotationDegrees: Int,
    ): Matrix {
        val matrix = Matrix()
        if (view.width <= 0 || view.height <= 0) return matrix
        val centerX = view.width / 2f
        val centerY = view.height / 2f
        when (displayRotationDegrees) {
            90, 270 -> {
                val viewRect = android.graphics.RectF(
                    0f, 0f, view.width.toFloat(), view.height.toFloat(),
                )
                val bufferRect = android.graphics.RectF(
                    0f, 0f, info.size.height.toFloat(), info.size.width.toFloat(),
                )
                bufferRect.offset(
                    centerX - bufferRect.centerX(),
                    centerY - bufferRect.centerY(),
                )
                matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
                val scale = maxOf(
                    view.height.toFloat() / info.size.height.coerceAtLeast(1),
                    view.width.toFloat() / info.size.width.coerceAtLeast(1),
                )
                matrix.postScale(scale, scale, centerX, centerY)
                // ROTATION_90 -> -90 (counter-clockwise, matches
                // the on-device screenshot), ROTATION_270 -> +90.
                matrix.postRotate(
                    (90 * (displayRotationDegrees / 90 - 2)).toFloat(),
                    centerX,
                    centerY,
                )
            }
            180 -> matrix.postRotate(180f, centerX, centerY)
            else -> Unit // portrait: already upright on device
        }
        return matrix
    }
}
