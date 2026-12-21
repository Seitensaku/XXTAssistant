package com.xxtcracked.mobile.plugin.exam

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.random.Random

class ExamAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "ExamAccessibilitySvc"
        private const val TARGET_CHAOXING_PKG = "com.chaoxing.mobile"
        private const val SELF_PLUGIN_PKG = "com.XxtAssistant.mobile.plugin.exam"
        private const val MAX_TRAVERSE_DEPTH = 48
        private const val MAX_VISITED_NODES = 2500
        private const val MAX_SNAPSHOT_NODES = 200
        private const val SCREENSHOT_RETRY_DELAY_MS = 600L

        @Volatile
        var instance: ExamAccessibilityService? = null

        fun isConnected(): Boolean = instance != null

        fun isEnabledInSystemSettings(context: Context): Boolean {
            val appCtx = context.applicationContext
            val enabled = runCatching {
                Settings.Secure.getString(
                    appCtx.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull().orEmpty()
            if (enabled.isBlank()) return false
            val pkg = appCtx.packageName
            val fullName = "$pkg/${ExamAccessibilityService::class.java.name}"
            val shortName = "$pkg/.${ExamAccessibilityService::class.java.simpleName}"
            return enabled.split(':').any {
                it.equals(fullName, ignoreCase = true) || it.equals(shortName, ignoreCase = true)
            }
        }

        suspend fun awaitConnected(
            context: Context,
            timeoutMs: Long = 1500L,
        ): ExamAccessibilityService? {
            instance?.let { return it }
            if (!isEnabledInSystemSettings(context)) return null
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                delay(100L)
                instance?.let { return it }
            }
            return instance
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var latestSnapshot: List<UiNodeInfo> = emptyList()

    @Volatile
    private var latestEventPackage: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()?.trim().orEmpty()
        if (pkg.isNotEmpty()) {
            latestEventPackage = pkg
        }
    }

    override fun onInterrupt() {
        // No persistent speech/feedback state to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        setSoftKeyboardHidden(false)
        if (instance === this) {
            instance = null
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        setSoftKeyboardHidden(false)
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun isSoftKeyboardVisible(): Boolean =
        runCatching {
            val (screenW, screenH) = getScreenSize()
            val rect = Rect()
            windows?.any { win ->
                if (win.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@any false
                win.getBoundsInScreen(rect)
                rect.intersect(0, 0, screenW, screenH) && rect.width() > 0 && rect.height() > 40
            } == true
        }.getOrDefault(false)

    fun setSoftKeyboardHidden(hidden: Boolean) {
        val mode = if (hidden) SHOW_MODE_HIDDEN else SHOW_MODE_AUTO
        runCatching {
            softKeyboardController.setShowMode(mode)
        }
    }

    suspend fun dismissSoftKeyboardIfVisible() {
        setSoftKeyboardHidden(true)
        delay(260L)
        if (isSoftKeyboardVisible()) {
            runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
            delay(260L)
        }
    }

    fun getNodeById(nodeId: Int): UiNodeInfo? =
        latestSnapshot.firstOrNull { it.id == nodeId }

    fun getScreenBounds(): Pair<Int, Int> = getScreenSize()

    fun dismissOverlayBack(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)

    fun snapshotVisibleNodes(): List<UiNodeInfo> {
        val (screenW, screenH) = getScreenSize()
        val root = obtainTargetRootNode() ?: return emptyList<UiNodeInfo>().also {
            latestSnapshot = it
        }

        val dedupMap = LinkedHashMap<String, UiNodeInfo>()
        var visitedCount = 0

        fun traverse(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_TRAVERSE_DEPTH || visitedCount >= MAX_VISITED_NODES || dedupMap.size >= MAX_SNAPSHOT_NODES) {
                return
            }
            visitedCount++

            if (node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val left = rect.left.coerceAtLeast(0)
                val top = rect.top.coerceAtLeast(0)
                val right = rect.right.coerceAtMost(screenW)
                val bottom = rect.bottom.coerceAtMost(screenH)

                if (right > left && bottom > top) {
                    val text = node.text?.toString()?.trim().orEmpty()
                    val contentDesc = node.contentDescription?.toString()?.trim().orEmpty()
                    val className = node.className?.toString().orEmpty()
                    val clickable = node.isClickable
                    val editable = isNodeEditable(node, className)

                    val width = right - left
                    val height = bottom - top
                    val isGiantEmptyContainer =
                        width >= (screenW * 0.95f).toInt() &&
                            height >= (screenH * 0.85f).toInt() &&
                            text.isEmpty() &&
                            contentDesc.isEmpty() &&
                            !editable

                    if (!isGiantEmptyContainer && (text.isNotEmpty() || contentDesc.isNotEmpty() || clickable || editable)) {
                        val key = "$left,$top,$right,$bottom"
                        val existing = dedupMap[key]
                        if (existing == null) {
                            dedupMap[key] = UiNodeInfo(
                                id = 0,
                                text = text,
                                contentDesc = contentDesc,
                                className = className,
                                clickable = clickable,
                                editable = editable,
                                left = left,
                                top = top,
                                right = right,
                                bottom = bottom,
                            )
                        } else {
                            dedupMap[key] = existing.copy(
                                text = existing.text.ifEmpty { text },
                                contentDesc = existing.contentDesc.ifEmpty { contentDesc },
                                className = if (text.isNotEmpty() || contentDesc.isNotEmpty()) className else existing.className,
                                clickable = existing.clickable || clickable,
                                editable = existing.editable || editable,
                            )
                        }
                    }
                }
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                if (visitedCount >= MAX_VISITED_NODES || dedupMap.size >= MAX_SNAPSHOT_NODES) break
                val child = node.getChild(i) ?: continue
                try {
                    traverse(child, depth + 1)
                } finally {
                    safeRecycle(child)
                }
            }
        }

        try {
            traverse(root, 0)
        } finally {
            safeRecycle(root)
        }

        val result = dedupMap.values.mapIndexed { index, info ->
            info.copy(id = index + 1)
        }
        latestSnapshot = result
        return result
    }

    suspend fun clickRect(left: Int, top: Int, right: Int, bottom: Int): Boolean {
        if (right <= left || bottom <= top) return false
        val (screenW, screenH) = getScreenSize()
        val width = right - left
        val height = bottom - top

        val jitterX = if (width > 12) Random.nextInt(-4, 5).toFloat() else 0f
        val jitterY = if (height > 12) Random.nextInt(-4, 5).toFloat() else 0f

        val cx = ((left + right) / 2f + jitterX)
            .coerceIn((left + 1).toFloat(), (right - 1).coerceAtLeast(left + 1).toFloat())
            .coerceIn(0f, (screenW - 1).coerceAtLeast(0).toFloat())
        val cy = ((top + bottom) / 2f + jitterY)
            .coerceIn((top + 1).toFloat(), (bottom - 1).coerceAtLeast(top + 1).toFloat())
            .coerceIn(0f, (screenH - 1).coerceAtLeast(0).toFloat())

        val path = Path().apply {
            moveTo(cx, cy)
        }
        val durationMs = Random.nextLong(55L, 86L)
        return dispatchPathGesture(path, durationMs)
    }

    suspend fun clickPoint(x: Float, y: Float): Boolean {
        val (screenW, screenH) = getScreenSize()
        if (screenW <= 0 || screenH <= 0) return false
        val maxX = (screenW - 1).coerceAtLeast(1).toFloat()
        val maxY = (screenH - 1).coerceAtLeast(1).toFloat()
        val px = (x + Random.nextInt(-2, 3).toFloat()).coerceIn(1f, maxX)
        val py = (y + Random.nextInt(-2, 3).toFloat()).coerceIn(1f, maxY)

        val path = Path().apply {
            moveTo(px, py)
        }
        val durationMs = Random.nextLong(55L, 86L)
        return dispatchPathGesture(path, durationMs)
    }

    suspend fun fillNodeById(nodeId: Int, text: String): Boolean {
        val targetInfo = getNodeById(nodeId)
            ?: snapshotVisibleNodes().firstOrNull { it.id == nodeId }
            ?: return false

        // 1. Try silent ACTION_FOCUS + ACTION_SET_TEXT before tapping, avoiding IME pop-up & clipboard banner.
        var filled = tryDirectSetText(targetInfo, text)
        var didTapToFocus = false

        // 2. Fallback: hide IME mode, tap to focus, then try ACTION_SET_TEXT or clipboard ACTION_PASTE.
        if (!filled) {
            setSoftKeyboardHidden(true)
            didTapToFocus = true
            clickRect(targetInfo.left, targetInfo.top, targetInfo.right, targetInfo.bottom)
            delay(160L)
            filled = performFocusedSetTextOrPaste(targetInfo, text)
        }

        if (filled || didTapToFocus || isSoftKeyboardVisible()) {
            dismissSoftKeyboardIfVisible()
        }
        return filled
    }

    private fun tryDirectSetText(targetInfo: UiNodeInfo, text: String): Boolean {
        val root = obtainTargetRootNode() ?: return false
        var targetNode: AccessibilityNodeInfo? = null
        try {
            targetNode = findLiveNodeMatchingBounds(root, targetInfo) ?: return false
            targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val setTextArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            return targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)
        } finally {
            if (targetNode != null) {
                safeRecycle(targetNode)
            }
            safeRecycle(root)
        }
    }

    private suspend fun performFocusedSetTextOrPaste(targetInfo: UiNodeInfo, text: String): Boolean {
        val root = obtainTargetRootNode() ?: return false
        var targetNode: AccessibilityNodeInfo? = null
        var focusedNode: AccessibilityNodeInfo? = null
        try {
            targetNode = findLiveNodeMatchingBounds(root, targetInfo)
            focusedNode = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

            val candidate = targetNode ?: focusedNode ?: return false
            candidate.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

            val setTextArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (candidate.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)) {
                return true
            }

            // Fallback for WebView inputs where ACTION_SET_TEXT is unavailable/ignored.
            val clipboardOk = withContext(Dispatchers.Main) {
                runCatching {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        ?: return@runCatching false
                    cm.setPrimaryClip(ClipData.newPlainText("exam_answer", text))
                    true
                }.getOrDefault(false)
            }
            if (!clipboardOk) return false

            delay(60L)
            if (!candidate.isShowingHintText) {
                val existingLen = candidate.text?.length ?: 0
                if (existingLen > 0) {
                    val selArgs = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                    }
                    runCatching {
                        candidate.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                    }
                }
            }
            if (candidate.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                return true
            }
            if (focusedNode != null && focusedNode !== candidate && focusedNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                return true
            }
            return false
        } finally {
            if (focusedNode != null && focusedNode !== targetNode) {
                safeRecycle(focusedNode)
            }
            if (targetNode != null) {
                safeRecycle(targetNode)
            }
            safeRecycle(root)
        }
    }

    suspend fun takeScreenshotBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }

        var attempt = takeScreenshotOnce()
        if (attempt is ScreenshotAttempt.Failure &&
            attempt.errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
        ) {
            Log.w(TAG, "takeScreenshot rate-limited; retrying after ${SCREENSHOT_RETRY_DELAY_MS}ms")
            delay(SCREENSHOT_RETRY_DELAY_MS)
            attempt = takeScreenshotOnce()
        }

        return when (attempt) {
            is ScreenshotAttempt.Success -> {
                val bmp = attempt.bitmap
                if (isAllBlackFrame(bmp)) {
                    Log.w(TAG, "takeScreenshot returned all-black frame; discarding")
                    bmp.recycle()
                    null
                } else {
                    bmp
                }
            }
            is ScreenshotAttempt.Failure -> {
                Log.w(TAG, "takeScreenshot failed with errorCode=${attempt.errorCode}")
                null
            }
        }
    }

    private sealed class ScreenshotAttempt {
        data class Success(val bitmap: Bitmap) : ScreenshotAttempt()
        data class Failure(val errorCode: Int) : ScreenshotAttempt()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun takeScreenshotOnce(): ScreenshotAttempt =
        suspendCancellableCoroutine { cont ->
            val settled = AtomicBoolean(false)
            val callback = object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    var softwareBitmap: Bitmap? = null
                    val hwBuf = screenshot.hardwareBuffer
                    try {
                        val hwBmp = Bitmap.wrapHardwareBuffer(hwBuf, screenshot.colorSpace)
                        if (hwBmp != null) {
                            try {
                                softwareBitmap = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hwBmp.recycle()
                            }
                        }
                    } catch (t: Throwable) {
                        Log.e(TAG, "Failed to decode screenshot HardwareBuffer", t)
                    } finally {
                        runCatching { hwBuf.close() }
                    }

                    if (settled.compareAndSet(false, true) && cont.isActive) {
                        if (softwareBitmap != null) {
                            cont.resume(ScreenshotAttempt.Success(softwareBitmap))
                        } else {
                            cont.resume(ScreenshotAttempt.Failure(-1))
                        }
                    } else {
                        softwareBitmap?.recycle()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (settled.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(ScreenshotAttempt.Failure(errorCode))
                    }
                }
            }

            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)
            } catch (t: Throwable) {
                Log.e(TAG, "takeScreenshot threw exception", t)
                if (settled.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(ScreenshotAttempt.Failure(-1))
                }
            }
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
                if (Color.alpha(px) > 4 &&
                    (Color.red(px) > 4 || Color.green(px) > 4 || Color.blue(px) > 4)
                ) {
                    return false
                }
            }
        }
        return true
    }

    suspend fun scrollDown(): Boolean {
        val (screenW, screenH) = getScreenSize()
        if (screenW <= 0 || screenH <= 0) return false

        val maxX = (screenW - 1).coerceAtLeast(1).toFloat()
        val maxY = (screenH - 1).coerceAtLeast(1).toFloat()
        val x = (screenW * 0.5f + Random.nextInt(-4, 5)).coerceIn(1f, maxX)
        val startY = (screenH * 0.75f).coerceIn(1f, maxY)
        val endY = (screenH * 0.25f).coerceIn(1f, maxY)

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        return dispatchPathGesture(path, 320L)
    }

    private suspend fun dispatchPathGesture(path: Path, durationMs: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()

        return suspendCancellableCoroutine { cont ->
            val settled = AtomicBoolean(false)
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (settled.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(true)
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (settled.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(false)
                    }
                }
            }

            val dispatched = runCatching {
                dispatchGesture(gesture, callback, mainHandler)
            }.getOrDefault(false)

            if (!dispatched && settled.compareAndSet(false, true) && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    private fun obtainTargetRootNode(): AccessibilityNodeInfo? {
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
        if (activeRoot != null) {
            val pkg = activeRoot.packageName?.toString().orEmpty()
            if (pkg != SELF_PLUGIN_PKG) {
                return activeRoot
            }
            safeRecycle(activeRoot)
        }

        val windowList = runCatching { windows }.getOrNull().orEmpty()
        var fallbackRoot: AccessibilityNodeInfo? = null
        for (win in windowList) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val winRoot = runCatching { win.root }.getOrNull() ?: continue
            val pkg = winRoot.packageName?.toString().orEmpty()
            if (pkg == TARGET_CHAOXING_PKG) {
                if (fallbackRoot != null) safeRecycle(fallbackRoot)
                return winRoot
            }
            if (pkg != SELF_PLUGIN_PKG && fallbackRoot == null) {
                fallbackRoot = winRoot
            } else {
                safeRecycle(winRoot)
            }
        }
        return fallbackRoot
    }

    private fun findLiveNodeMatchingBounds(
        root: AccessibilityNodeInfo,
        target: UiNodeInfo,
    ): AccessibilityNodeInfo? {
        var bestMatch: AccessibilityNodeInfo? = null
        var bestScore = Int.MAX_VALUE
        var visited = 0

        fun search(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_TRAVERSE_DEPTH || visited >= MAX_VISITED_NODES) return
            visited++

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val dx = abs(rect.left - target.left) + abs(rect.right - target.right)
            val dy = abs(rect.top - target.top) + abs(rect.bottom - target.bottom)
            val dist = dx + dy

            val className = node.className?.toString().orEmpty()
            val editable = isNodeEditable(node, className)
            val isExactOrNear = dist <= 16
            val containsTargetCenter =
                rect.contains((target.left + target.right) / 2, (target.top + target.bottom) / 2)

            if ((isExactOrNear || (editable && containsTargetCenter)) && node.isVisibleToUser) {
                // Prefer editable nodes when bounds tie.
                val adjustedScore = if (editable) dist else dist + 100
                if (adjustedScore < bestScore) {
                    val copy = obtainCopy(node)
                    if (copy != null) {
                        if (bestMatch != null) safeRecycle(bestMatch!!)
                        bestMatch = copy
                        bestScore = adjustedScore
                    }
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (visited >= MAX_VISITED_NODES) break
                val child = node.getChild(i) ?: continue
                try {
                    search(child, depth + 1)
                } finally {
                    safeRecycle(child)
                }
            }
        }

        search(root, 0)
        return bestMatch
    }

    private fun isNodeEditable(node: AccessibilityNodeInfo, className: String): Boolean {
        if (node.isEditable) return true
        if (className.endsWith("EditText")) return true
        return node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
    }

    private fun getScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            } else {
                @Suppress("DEPRECATION")
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealMetrics(metrics)
                if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                    return metrics.widthPixels to metrics.heightPixels
                }
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun obtainCopy(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AccessibilityNodeInfo(node)
        } else {
            @Suppress("DEPRECATION")
            AccessibilityNodeInfo.obtain(node)
        }

    private fun safeRecycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }
}
