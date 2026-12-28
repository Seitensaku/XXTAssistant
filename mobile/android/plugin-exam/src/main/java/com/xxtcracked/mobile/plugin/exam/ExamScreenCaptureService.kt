package com.xxtcracked.mobile.plugin.exam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CaptureGeometry(
    val screenWidth: Int,
    val screenHeight: Int,
    val cropScreenLeft: Float,
    val cropScreenTop: Float,
    val cropScreenWidth: Float,
    val cropScreenHeight: Float,
)

object ExamScreenCaptureHolder {

    private const val FRESH_FRAME_WAIT_MS = 280L
    private const val RECENT_FRAME_WINDOW_MS = 140L

    private val frameLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateListeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

    @Volatile
    private var ready: Boolean = false

    @Volatile
    var lastGeometry: CaptureGeometry? = null
        internal set

    @Volatile
    var lastBlackFrameDetected: Boolean = false
        internal set

    private var latestBitmap: Bitmap? = null
    private var latestTimestampMs: Long = 0L
    private var pendingWaiter: CompletableDeferred<Bitmap?>? = null

    fun isReady(): Boolean = ready

    fun addStateListener(listener: (Boolean) -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: (Boolean) -> Unit) {
        stateListeners.remove(listener)
    }

    internal fun setReady(value: Boolean) {
        ready = value
        if (!value) {
            synchronized(frameLock) {
                latestBitmap?.recycle()
                latestBitmap = null
                latestTimestampMs = 0L
                pendingWaiter?.complete(null)
                pendingWaiter = null
            }
            lastGeometry = null
        }
        mainHandler.post {
            for (listener in stateListeners) {
                runCatching { listener(value) }
            }
        }
    }

    internal fun onNewFrame(bitmap: Bitmap) {
        val waiterToComplete: CompletableDeferred<Bitmap?>?
        val copyForWaiter: Bitmap?
        synchronized(frameLock) {
            latestBitmap?.recycle()
            latestBitmap = bitmap
            latestTimestampMs = SystemClock.uptimeMillis()
            waiterToComplete = pendingWaiter
            pendingWaiter = null
            copyForWaiter = waiterToComplete?.let {
                runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            }
        }
        waiterToComplete?.complete(copyForWaiter)
    }

    suspend fun captureFrame(): Bitmap? {
        if (!ready) return null

        val now = SystemClock.uptimeMillis()
        val deferred: CompletableDeferred<Bitmap?>?
        val immediateCopy: Bitmap?

        synchronized(frameLock) {
            val current = latestBitmap
            if (current != null && (now - latestTimestampMs) <= RECENT_FRAME_WINDOW_MS) {
                immediateCopy = runCatching { current.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                deferred = null
            } else {
                immediateCopy = null
                val newWaiter = CompletableDeferred<Bitmap?>()
                pendingWaiter?.complete(null)
                pendingWaiter = newWaiter
                deferred = newWaiter
            }
        }

        val candidate = immediateCopy ?: run {
            val awaited = withTimeoutOrNull(FRESH_FRAME_WAIT_MS) {
                deferred?.await()
            }
            awaited ?: synchronized(frameLock) {
                if (pendingWaiter === deferred) {
                    pendingWaiter = null
                }
                latestBitmap?.let { bmp ->
                    runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                }
            }
        } ?: return null

        if (isAllBlackFrame(candidate)) {
            lastBlackFrameDetected = true
            candidate.recycle()
            return null
        }
        lastBlackFrameDetected = false
        return candidate
    }

    private fun isAllBlackFrame(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true

        val cols = 16
        val rows = 16
        for (r in 1..rows) {
            val y = ((r.toFloat() / (rows + 1)) * h).toInt().coerceIn(0, h - 1)
            for (c in 1..cols) {
                val x = ((c.toFloat() / (cols + 1)) * w).toInt().coerceIn(0, w - 1)
                val px = bitmap.getPixel(x, y)
                val alpha = Color.alpha(px)
                val red = Color.red(px)
                val green = Color.green(px)
                val blue = Color.blue(px)
                if (alpha > 4 && (red > 4 || green > 4 || blue > 4)) {
                    return false
                }
            }
        }
        return true
    }
}

class ExamScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    @Volatile
    private var stopped = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCaptureAndSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureAndSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultData == null) {
                    ExamScreenCaptureHolder.setReady(false)
                    stopSelf()
                    return START_NOT_STICKY
                }
                startProjection(resultCode, resultData)
            }
        }
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, resultData: Intent) {
        stopped = false
        ensureChannel()
        val notification = buildNotification()

        // Android 14-17 (targetSdk >= 34) requires startForeground(MEDIA_PROJECTION) BEFORE getMediaProjection().
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        }.onFailure {
            ExamScreenCaptureHolder.setReady(false)
            stopSelf()
            return
        }

        releaseProjectionResources()

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val projection = runCatching { mpm?.getMediaProjection(resultCode, resultData) }.getOrNull()
        if (projection == null) {
            ExamScreenCaptureHolder.setReady(false)
            stopCaptureAndSelf()
            return
        }
        mediaProjection = projection

        val thread = HandlerThread("ExamScreenCapture").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler

        // Android 14+ requires registering MediaProjection.Callback BEFORE createVirtualDisplay().
        projection.registerCallback(projectionCallback, handler)

        val spec = computeCaptureSpec()
        val reader = ImageReader.newInstance(spec.capW, spec.capH, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener({ ir ->
            if (stopped) return@setOnImageAvailableListener
            val image = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer ?: return@setOnImageAvailableListener
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                if (pixelStride <= 0) return@setOnImageAvailableListener
                val rowPadding = rowStride - pixelStride * spec.capW
                val bmpWidth = spec.capW + rowPadding / pixelStride

                val rawBitmap = Bitmap.createBitmap(bmpWidth, spec.capH, Bitmap.Config.ARGB_8888)
                rawBitmap.copyPixelsFromBuffer(buffer)

                val croppedBitmap = Bitmap.createBitmap(
                    rawBitmap,
                    spec.cropLeft,
                    spec.cropTop,
                    spec.cropWidth,
                    spec.cropHeight,
                )
                rawBitmap.recycle()

                ExamScreenCaptureHolder.lastGeometry = spec.geometry
                ExamScreenCaptureHolder.onNewFrame(croppedBitmap)
            } catch (_: Throwable) {
                // Ignore transient rotation / buffer errors
            } finally {
                runCatching { image.close() }
            }
        }, handler)

        val vd = runCatching {
            projection.createVirtualDisplay(
                "XxtAssistantExamCapture",
                spec.capW,
                spec.capH,
                spec.dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
        }.getOrNull()

        if (vd == null) {
            ExamScreenCaptureHolder.setReady(false)
            stopCaptureAndSelf()
            return
        }
        virtualDisplay = vd
        ExamScreenCaptureHolder.lastGeometry = spec.geometry
        ExamScreenCaptureHolder.setReady(true)
    }

    private data class CaptureSpec(
        val capW: Int,
        val capH: Int,
        val dpi: Int,
        val cropLeft: Int,
        val cropTop: Int,
        val cropWidth: Int,
        val cropHeight: Int,
        val geometry: CaptureGeometry,
    )

    private fun computeCaptureSpec(): CaptureSpec {
        val dm = getSystemService(DisplayManager::class.java)
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val displayCtx = if (display != null) createDisplayContext(display) else this
        val wm = displayCtx.getSystemService(WindowManager::class.java)

        var screenW = resources.displayMetrics.widthPixels.coerceAtLeast(360)
        var screenH = resources.displayMetrics.heightPixels.coerceAtLeast(640)
        var dpi = resources.displayMetrics.densityDpi.coerceAtLeast(160)

        var insetLeft = 0
        var insetTop = 0
        var insetRight = 0
        var insetBottom = 0

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            runCatching {
                val metrics = wm.maximumWindowMetrics
                val b = metrics.bounds
                if (b.width() > 0 && b.height() > 0) {
                    screenW = b.width()
                    screenH = b.height()
                }
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars(),
                )
                insetLeft = insets.left.coerceAtLeast(0)
                insetTop = insets.top.coerceAtLeast(0)
                insetRight = insets.right.coerceAtLeast(0)
                insetBottom = insets.bottom.coerceAtLeast(0)
            }
        } else if (wm != null) {
            val outMetrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay?.getRealMetrics(outMetrics)
            if (outMetrics.widthPixels > 0 && outMetrics.heightPixels > 0) {
                screenW = outMetrics.widthPixels
                screenH = outMetrics.heightPixels
                dpi = outMetrics.densityDpi.coerceAtLeast(160)
            }
        }

        if (insetTop == 0) {
            insetTop = getSystemDimenPx("status_bar_height")
        }
        if (insetBottom == 0) {
            insetBottom = getSystemDimenPx("navigation_bar_height")
        }

        val scale = min(1f, MAX_SIDE.toFloat() / max(screenW, screenH).toFloat())
        val capW = ((screenW * scale).roundToInt().coerceAtLeast(160)) and 1.inv()
        val capH = ((screenH * scale).roundToInt().coerceAtLeast(160)) and 1.inv()

        val cropLeft = (insetLeft * scale).roundToInt().coerceIn(0, capW / 4)
        val cropTop = (insetTop * scale).roundToInt().coerceIn(0, capH / 4)
        val cropRight = (capW - (insetRight * scale).roundToInt()).coerceIn(cropLeft + 100, capW)
        val cropBottom = (capH - (insetBottom * scale).roundToInt()).coerceIn(cropTop + 100, capH)

        val cropW = (cropRight - cropLeft).coerceAtLeast(100)
        val cropH = (cropBottom - cropTop).coerceAtLeast(100)

        val geometry = CaptureGeometry(
            screenWidth = screenW,
            screenHeight = screenH,
            cropScreenLeft = cropLeft / scale,
            cropScreenTop = cropTop / scale,
            cropScreenWidth = cropW / scale,
            cropScreenHeight = cropH / scale,
        )

        return CaptureSpec(
            capW = capW,
            capH = capH,
            dpi = dpi,
            cropLeft = cropLeft,
            cropTop = cropTop,
            cropWidth = cropW,
            cropHeight = cropH,
            geometry = geometry,
        )
    }

    private fun getSystemDimenPx(name: String): Int {
        val resId = resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else 0
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.capture_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.capture_channel_desc)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, ExamSetupActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            3101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, ExamScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            3102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_exam_notif)
            .setContentTitle(getString(R.string.capture_notif_title))
            .setContentText(getString(R.string.capture_notif_text))
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(
                Notification.Action.Builder(
                    null as android.graphics.drawable.Icon?,
                    getString(R.string.capture_notif_stop),
                    stopPi,
                ).build(),
            )
            .build()
    }

    private fun releaseProjectionResources() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null

        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null

        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
    }

    private fun stopCaptureAndSelf() {
        if (stopped) {
            stopSelf()
            return
        }
        stopped = true
        releaseProjectionResources()
        ExamScreenCaptureHolder.setReady(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // When the user swipes/clears the exam plugin from Recents, stop screen capture cleanly.
        stopCaptureAndSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (!stopped) {
            stopped = true
            releaseProjectionResources()
            ExamScreenCaptureHolder.setReady(false)
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.XxtAssistant.mobile.plugin.exam.action.CAPTURE_START"
        const val ACTION_STOP = "com.XxtAssistant.mobile.plugin.exam.action.CAPTURE_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "exam_screen_capture_v1"
        private const val NOTIF_ID = 20042
        private const val MAX_SIDE = 1280

        fun stop(context: Context) {
            val intent = Intent(context, ExamScreenCaptureService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }
    }
}
