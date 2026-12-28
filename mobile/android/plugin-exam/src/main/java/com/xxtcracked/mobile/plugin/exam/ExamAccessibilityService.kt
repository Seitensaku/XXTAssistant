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
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.random.Random

class ExamAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "ExamAccessibilitySvc"
        private const val TARGET_CHAOXING_PKG = "com.chaoxing.mobile"
        private const val SELF_PLUGIN_PKG = "com.XxtAssistant.mobile.plugin.exam"
        private const val SYSTEM_UI_PKG = "com.android.systemui"
        private val SYSTEM_UI_PACKAGES = setOf(
            SYSTEM_UI_PKG,
            "com.hihonor.systemui",
            "com.huawei.systemui",
            "com.miui.systemui",
            "com.coloros.systemui",
            "com.vivo.systemui",
        )
        private const val MAX_TRAVERSE_DEPTH = 48
        private const val MAX_VISITED_NODES = 2500
        private const val MAX_SNAPSHOT_NODES = 200
        private const val SCREENSHOT_RETRY_DELAY_MS = 600L

        private val systemUiVisibilityListeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

        @Volatile
        var instance: ExamAccessibilityService? = null

        fun addSystemUiVisibilityListener(listener: (Boolean) -> Unit) {
            systemUiVisibilityListeners.add(listener)
        }

        fun removeSystemUiVisibilityListener(listener: (Boolean) -> Unit) {
            systemUiVisibilityListeners.remove(listener)
        }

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

    @Volatile
    private var lastSystemUiOverlayVisible: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastSystemUiOverlayVisible = isNotificationShadeOrLiveCardOpen()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()?.trim().orEmpty()
        if (pkg.isNotEmpty()) {
            latestEventPackage = pkg
        }
        val evType = event?.eventType ?: 0
        if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            evType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            isSystemUiPackage(pkg) ||
            pkg == TARGET_CHAOXING_PKG
        ) {
            updateSystemUiVisibilityState()
        }
    }

    private fun isSystemUiPackage(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        return pkg in SYSTEM_UI_PACKAGES || pkg.endsWith(".systemui")
    }

    private data class SystemUiOverlayInfo(
        val bounds: Rect,
        val isFullShade: Boolean,
        val showsExamCard: Boolean,
        val summaryHint: String,
    )

    private data class StatusBarChipCandidate(
        val rect: Rect,
        val priority: Int,
        val label: String,
    )

    private fun updateSystemUiVisibilityState() {
        val open = isNotificationShadeOrLiveCardOpen()
        if (open != lastSystemUiOverlayVisible) {
            lastSystemUiOverlayVisible = open
            Log.d(TAG, "SystemUI notification/live-card visible=$open")
            for (listener in systemUiVisibilityListeners) {
                runCatching { listener(open) }
            }
        }
    }

    fun isNotificationShadeOrLiveCardOpen(): Boolean = inspectSystemUiOverlay() != null

    private fun isActiveWindowSystemUi(): Boolean {
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        return try {
            if (!isSystemUiPackage(activeRoot.packageName?.toString())) return false
            val rect = Rect()
            activeRoot.getBoundsInScreen(rect)
            val (screenW, screenH) = getScreenSize()
            // Ignore narrow SystemUI widgets like the Volume dialog even if temporarily focused.
            rect.width() >= (screenW * 0.50f).toInt() || rect.height() >= (screenH * 0.55f).toInt()
        } finally {
            safeRecycle(activeRoot)
        }
    }

    private fun inspectSystemUiOverlay(): SystemUiOverlayInfo? {
        val (screenW, screenH) = getScreenSize()
        val statusBarH = getSystemDimenPx("status_bar_height").coerceAtLeast(48)
        val navBarH = getSystemDimenPx("navigation_bar_height").coerceAtLeast(36)

        val windowList = runCatching { windows }.getOrNull().orEmpty()
        val rect = Rect()
        var bestOverlay: SystemUiOverlayInfo? = null

        for (win in windowList) {
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val root = runCatching { win.root }.getOrNull() ?: continue
            try {
                if (!isSystemUiPackage(root.packageName?.toString())) continue
                win.getBoundsInScreen(rect)
                val w = rect.width()
                val h = rect.height()
                if (w <= 0 || h <= 0) continue

                val isStaticStatusBar = rect.top <= 6 && rect.bottom <= statusBarH + 28
                val isStaticNavBar = rect.top >= screenH - navBarH - 28 && rect.bottom >= screenH - 6
                val isEdgeSliver = w < screenW / 4 && h > screenH / 2
                // Exclude narrow VolumeDialog / floating pill timers, thin split-screen dividers,
                // and lower-half screenshot/clipboard preview popups.
                val isNarrowSystemWidget = w < (screenW * 0.45f).toInt() && h < (screenH * 0.65f).toInt()
                val isThinDivider = w < 120 || h < 120
                val isLowerHalfPopup = rect.top > (screenH * 0.45f).toInt() && h < (screenH * 0.55f).toInt()
                if (isStaticStatusBar || isStaticNavBar || isEdgeSliver ||
                    isNarrowSystemWidget || isThinDivider || isLowerHalfPopup
                ) {
                    continue
                }

                val isFull = win.isFocused || win.isActive || h >= (screenH * 0.65f).toInt()
                val summary = collectBriefOverlayText(root)
                val showsExam = containsExamCardText(summary)
                val info = SystemUiOverlayInfo(
                    bounds = Rect(rect),
                    isFullShade = isFull,
                    showsExamCard = showsExam,
                    summaryHint = summary,
                )
                // Prefer full shade or our own exam card over any secondary SystemUI window
                if (bestOverlay == null || info.isFullShade || (info.showsExamCard && !bestOverlay.showsExamCard)) {
                    bestOverlay = info
                }
            } finally {
                safeRecycle(root)
            }
        }

        if (bestOverlay != null) return bestOverlay

        // Fallback check via active focused window if windows list did not include it.
        if (isActiveWindowSystemUi()) {
            val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
            if (activeRoot != null) {
                try {
                    activeRoot.getBoundsInScreen(rect)
                    val summary = collectBriefOverlayText(activeRoot)
                    return SystemUiOverlayInfo(
                        bounds = Rect(rect),
                        isFullShade = true,
                        showsExamCard = containsExamCardText(summary),
                        summaryHint = summary,
                    )
                } finally {
                    safeRecycle(activeRoot)
                }
            }
        }
        return null
    }

    private fun collectBriefOverlayText(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        var visited = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 14 || visited >= 90 || sb.length >= 220) return
            visited++
            val t = node.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append('|')
                sb.append(t.take(28))
            }
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (d.isNotEmpty() && d != t) {
                if (sb.isNotEmpty()) sb.append('|')
                sb.append(d.take(28))
            }
            val count = node.childCount
            for (i in 0 until count) {
                if (visited >= 90 || sb.length >= 220) break
                val child = node.getChild(i) ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    safeRecycle(child)
                }
            }
        }
        walk(root, 0)
        return sb.toString()
    }

    private fun containsExamCardText(summary: String): Boolean {
        if (summary.isBlank()) return false
        return "考试助手" in summary ||
            "单题识别" in summary ||
            "全自动" in summary ||
            "已识别" in summary ||
            "主观/计算题" in summary ||
            "正在填入" in summary ||
            "未能自动收起通知栏" in summary
    }

    /**
     * True when the full pulled-down notification shade / quick-settings panel owns focus or
     * covers >= 65% of screen height. Strictly distinct from a non-focusable floating Live Update card.
     */
    fun isFullNotificationShadeOpen(): Boolean = inspectSystemUiOverlay()?.isFullShade == true

    fun isFloatingLiveCardOpen(): Boolean {
        val overlay = inspectSystemUiOverlay() ?: return false
        return !overlay.isFullShade
    }

    private data class ClearWaitResult(
        val cleared: Boolean,
        val sawTransientClear: Boolean,
        val shrinkingDetected: Boolean,
    )

    private fun findStatusBarChipCandidates(): List<StatusBarChipCandidate> {
        val (screenW, _) = getScreenSize()
        val statusBarH = getSystemDimenPx("status_bar_height").coerceAtLeast(48)
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        if (windowList.isEmpty()) return emptyList()

        val rawCandidates = ArrayList<StatusBarChipCandidate>()

        fun scanWindow(win: AccessibilityWindowInfo) {
            val root = runCatching { win.root }.getOrNull() ?: return
            try {
                val pkg = root.packageName?.toString().orEmpty()
                if (!isSystemUiPackage(pkg)) return

                var visited = 0
                fun walk(node: AccessibilityNodeInfo, depth: Int) {
                    if (depth > 20 || visited >= 320) return
                    visited++

                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    val w = rect.width()
                    val h = rect.height()
                    val validBox = w in 24..(screenW / 2) && h in 18..(statusBarH + 20) &&
                        rect.top >= 0 && rect.bottom <= statusBarH + 24

                    if (validBox && node.isVisibleToUser) {
                        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                        val desc = node.contentDescription?.toString().orEmpty()
                        val text = node.text?.toString().orEmpty()
                        val combined = "$desc $text"

                        if (node.isClickable || "chip" in viewId || "考试助手" in combined || "xxt" in combined.lowercase()) {
                            ExamDiagLog.d(
                                this@ExamAccessibilityService,
                                TAG,
                                "StatusBar candidate id=[$viewId] desc=[$desc] text=[$text] clickable=${node.isClickable} rect=$rect",
                            )
                        }

                        // Strictly avoid matching the main app's XXT助手 chip (which does NOT contain "考试助手")!
                        val isExplicitMainAppChip =
                            ("xxt助手" in combined.lowercase() || "本地后端" in combined || "退出后台" in combined) &&
                                "考试助手" !in combined

                        val selfPkgLower = packageName.lowercase()
                        val isExplicitSelfPkgChip = selfPkgLower in viewId
                        val isExplicitOtherPkgChip = ("|com." in viewId || "|android|" in viewId) && !isExplicitSelfPkgChip
                        val priority = when {
                            isExplicitSelfPkgChip -> 120
                            "考试助手" in combined -> 100
                            isExplicitMainAppChip || isExplicitOtherPkgChip -> -1
                            ("ongoing_activity_chip" in viewId ||
                                "notif_chip" in viewId ||
                                ("chip" in viewId && "screen_record" !in viewId && "call" !in viewId)) &&
                                rect.left < (screenW * 0.72f).toInt() -> 50
                            node.isClickable &&
                                rect.left >= (screenW * 0.10f).toInt() &&
                                rect.right <= (screenW * 0.72f).toInt() &&
                                "clock" !in viewId &&
                                "time" !in viewId -> 20
                            else -> -1
                        }
                        if (priority > 0) {
                            rawCandidates.add(
                                StatusBarChipCandidate(
                                    rect = Rect(rect),
                                    priority = priority,
                                    label = "p=$priority id=$viewId text=${combined.trim().take(24)} rect=$rect",
                                ),
                            )
                        }
                    }

                    val count = node.childCount
                    for (i in 0 until count) {
                        if (visited >= 320) break
                        val child = node.getChild(i) ?: continue
                        try {
                            walk(child, depth + 1)
                        } finally {
                            safeRecycle(child)
                        }
                    }
                }
                walk(root, 0)
            } finally {
                safeRecycle(root)
            }
        }

        val winRect = Rect()
        val secondarySystemWindows = ArrayList<AccessibilityWindowInfo>()
        for (win in windowList) {
            if (win.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            win.getBoundsInScreen(winRect)
            val isStatusBar = winRect.top <= 6 && winRect.bottom in 1..(statusBarH + 32)
            if (isStatusBar) {
                scanWindow(win)
            } else if (winRect.top <= 6) {
                secondarySystemWindows.add(win)
            }
        }

        // Fallback scan for Android 16+ SystemUI states where status-bar chips are merged into
        // the NotificationShade/HUN window hierarchy instead of a standalone StatusBar window.
        if (rawCandidates.none { it.priority >= 100 } && secondarySystemWindows.isNotEmpty()) {
            for (win in secondarySystemWindows) {
                scanWindow(win)
            }
        }

        // Sort highest priority first, then left-to-right, and deduplicate overlapping chip boxes.
        val sorted = rawCandidates.sortedWith(
            compareByDescending<StatusBarChipCandidate> { it.priority }
                .thenBy { it.rect.left },
        )
        val deduped = ArrayList<StatusBarChipCandidate>()
        for (cand in sorted) {
            val dup = deduped.any { abs(it.rect.centerX() - cand.rect.centerX()) < 36 }
            if (!dup) deduped.add(cand)
        }
        return deduped
    }

    suspend fun dismissNotificationShadeAndWait(): Boolean {
        val initialOverlay = inspectSystemUiOverlay()
        if (initialOverlay == null) {
            updateSystemUiVisibilityState()
            delay(80L)
            return true
        }

        ExamDiagLog.d(
            this,
            TAG,
            "dismissNotificationShadeAndWait: fullShade=${initialOverlay.isFullShade} " +
                "showsExam=${initialOverlay.showsExamCard} bounds=${initialOverlay.bounds} " +
                "summary=[${initialOverlay.summaryHint.take(80)}]",
        )

        // Stage 1: Standard Android 12+ dedicated notification shade dismissal.
        var nativeDispatched = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            nativeDispatched = runCatching {
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            }.getOrDefault(false)
            ExamDiagLog.d(this, TAG, "Stage 1 GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE dispatched=$nativeDispatched")
        }

        // If native shade dismiss was not dispatched on a floating HUN card, keep Stage 1 wait
        // brisk (240ms) while still automatically extending up to +550ms if a HEADS_UP_DISAPPEAR
        // animation is actively shrinking the overlay, so we never race a self-closing card.
        val stage1TimeoutMs = if (!nativeDispatched && !initialOverlay.isFullShade) 240L else 420L
        val stage1Wait = waitUntilSystemUiClearedWithDetails(
            timeoutMs = stage1TimeoutMs,
            postSettleMs = 180L,
            extendOnShrinkMs = 550L,
        )
        if (stage1Wait.cleared) {
            ExamDiagLog.d(this, TAG, "Shade/card cleared after Stage 1 (shrinking=${stage1Wait.shrinkingDetected})")
            return true
        }

        // Stage 2A: Floating Live Update card (non-focusable HUN on Android 16+ capsule).
        // NEVER send GLOBAL_ACTION_BACK (would exit Chaoxing!) and NEVER swipe up on a floating
        // card (SystemUI treats upward swipe as a 60s HeadsUpManager snooze!).
        var liveOverlay = inspectSystemUiOverlay()
        if (liveOverlay != null && !liveOverlay.isFullShade) {
            val (screenW, _) = getScreenSize()
            val statusBarH = getSystemDimenPx("status_bar_height").coerceAtLeast(48)
            val candidates = findStatusBarChipCandidates().toMutableList()
            // Add conservative fallback chip slots (1st & 2nd chip positions) if status bar did not expose all chips.
            if (candidates.none { it.priority >= 100 }) {
                val fallbackFracs = listOf(0.23f, 0.36f, 0.49f)
                for (frac in fallbackFracs) {
                    val fx = (screenW * frac).toInt().coerceIn(140, (screenW * 0.68f).toInt())
                    if (candidates.none { abs(it.rect.centerX() - fx) < 48 }) {
                        val halfW = 36
                        val fy = (statusBarH * 0.52f).toInt().coerceIn(20, statusBarH)
                        candidates.add(
                            StatusBarChipCandidate(
                                rect = Rect(fx - halfW, (fy - 18).coerceAtLeast(2), fx + halfW, (fy + 18).coerceAtMost(statusBarH)),
                                priority = 5,
                                label = "fallback(x=$fx,y=$fy)",
                            ),
                        )
                    }
                }
            }

            val maxAttempts = minOf(candidates.size, 3)
            for (i in 0 until maxAttempts) {
                val cand = candidates[i]
                val beforeSummary = liveOverlay?.summaryHint.orEmpty()
                val beforeWasExam = liveOverlay?.showsExamCard == true
                ExamDiagLog.d(this, TAG, "Stage 2A attempt #${i + 1}: tapping chip ${cand.label}")
                clickRect(cand.rect.left, cand.rect.top, cand.rect.right, cand.rect.bottom)

                val waitRes = waitUntilSystemUiClearedWithDetails(
                    timeoutMs = 520L,
                    postSettleMs = 160L,
                    extendOnShrinkMs = 420L,
                )
                if (waitRes.cleared) {
                    ExamDiagLog.d(this, TAG, "Floating card cleared after Stage 2A attempt #${i + 1}")
                    return true
                }

                liveOverlay = inspectSystemUiOverlay()
                if (liveOverlay == null) return true
                if (liveOverlay.isFullShade) break

                // Self-correction 1 (accidental reopen on race):
                // If the card briefly disappeared and then reappeared right after tapping this chip
                // (e.g. a 5.7s auto-dismiss or snooze disappear finished just before our tap landed),
                // re-tap the SAME chip after the appear animation settles to toggle it closed cleanly!
                if (waitRes.sawTransientClear && liveOverlay.showsExamCard) {
                    ExamDiagLog.d(
                        this,
                        TAG,
                        "Stage 2A detected transient clear -> reopen on chip ${cand.label}; re-tapping same chip to close",
                    )
                    delay(220L)
                    clickRect(cand.rect.left, cand.rect.top, cand.rect.right, cand.rect.bottom)
                    val retryRes = waitUntilSystemUiClearedWithDetails(
                        timeoutMs = 520L,
                        postSettleMs = 160L,
                        extendOnShrinkMs = 420L,
                    )
                    if (retryRes.cleared) {
                        ExamDiagLog.d(this, TAG, "Re-opened floating card closed cleanly after same-chip retry")
                        return true
                    }
                    liveOverlay = inspectSystemUiOverlay()
                    if (liveOverlay == null) return true
                    if (liveOverlay.isFullShade) break
                }

                // Self-correction 2 for multi-capsule status bar (e.g. 主程序 XXT助手 + 考试助手 both active):
                // If tapping this chip switched the floating card from our exam card to another app's card,
                // tapping that SAME chip once more toggles that other app's card closed cleanly with 0 snooze!
                val switchedToOtherCard = (beforeWasExam && !liveOverlay.showsExamCard) ||
                    (liveOverlay.summaryHint.isNotBlank() && liveOverlay.summaryHint != beforeSummary && !liveOverlay.showsExamCard)
                if (switchedToOtherCard) {
                    ExamDiagLog.d(
                        this,
                        TAG,
                        "Stage 2A detected card switched to another app [${liveOverlay.summaryHint.take(50)}]; re-tapping same chip to toggle it closed",
                    )
                    clickRect(cand.rect.left, cand.rect.top, cand.rect.right, cand.rect.bottom)
                    if (waitUntilSystemUiCleared(timeoutMs = 480L, postSettleMs = 160L)) {
                        ExamDiagLog.d(this, TAG, "Switched floating card closed cleanly after toggle re-tap")
                        return true
                    }
                    liveOverlay = inspectSystemUiOverlay()
                    if (liveOverlay == null) return true
                    if (liveOverlay.isFullShade) break
                }
            }

            updateSystemUiVisibilityState()
            val cleared = !isNotificationShadeOrLiveCardOpen()
            ExamDiagLog.w(this, TAG, "Stage 2A finished cleared=$cleared remaining=[${inspectSystemUiOverlay()?.summaryHint?.take(60)}]")
            return cleared
        }

        // Stage 2B: Full pulled-down notification shade (focusable SystemUI panel on Honor/Xiaomi/vivo/etc.).
        // Sub-stage 1: Safely send up to 2 GLOBAL_ACTION_BACKs only while full shade is confirmed open
        // (handles 2-stage Quick Settings -> Shade -> Closed).
        for (backStep in 1..2) {
            if (!isFullNotificationShadeOpen()) break
            ExamDiagLog.d(this, TAG, "Stage 2B-1 (#$backStep): Full shade open; sending GLOBAL_ACTION_BACK")
            runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }

            if (waitUntilSystemUiCleared(timeoutMs = 420L, postSettleMs = 200L)) {
                ExamDiagLog.d(this, TAG, "Full notification shade cleared after Stage 2B-1 (#$backStep BACK)")
                return true
            }
        }

        // Sub-stage 2: Bottom-to-top upward swipe fallback for OEM ROMs that ignore BACK on full shade.
        // Start at 0.88f (safely above gesture navigation bar) with 260ms stroke.
        if (isFullNotificationShadeOpen()) {
            val (screenW, screenH) = getScreenSize()
            val startX = screenW * 0.50f
            val startY = screenH * 0.88f
            val endY = screenH * 0.18f
            ExamDiagLog.d(
                this,
                TAG,
                "Stage 2B-2: Full shade still open after BACK; swiping up (${startX.toInt()},${startY.toInt()})->(${startX.toInt()},${endY.toInt()})",
            )
            val path = Path().apply {
                moveTo(startX, startY)
                lineTo(startX, endY)
            }
            dispatchPathGesture(path, 260L)

            if (waitUntilSystemUiCleared(timeoutMs = 580L, postSettleMs = 220L)) {
                ExamDiagLog.d(this, TAG, "Full notification shade cleared after Stage 2B-2 (swipe up)")
                return true
            }
        }

        updateSystemUiVisibilityState()
        val cleared = !isNotificationShadeOrLiveCardOpen()
        ExamDiagLog.w(this, TAG, "dismissNotificationShadeAndWait finished cleared=$cleared remaining=[${inspectSystemUiOverlay()?.summaryHint?.take(60)}]")
        return cleared
    }

    private suspend fun waitUntilSystemUiCleared(timeoutMs: Long, postSettleMs: Long): Boolean =
        waitUntilSystemUiClearedWithDetails(timeoutMs, postSettleMs, extendOnShrinkMs = 0L).cleared

    private suspend fun waitUntilSystemUiClearedWithDetails(
        timeoutMs: Long,
        postSettleMs: Long,
        extendOnShrinkMs: Long,
    ): ClearWaitResult {
        val startMs = System.currentTimeMillis()
        var deadline = startMs + timeoutMs
        val hardDeadline = startMs + timeoutMs + extendOnShrinkMs.coerceAtLeast(0L)
        var maxBottomSeen = inspectSystemUiOverlay()?.bounds?.bottom ?: 0
        var sawTransientClear = false
        var shrinkingDetected = false

        while (System.currentTimeMillis() < deadline) {
            delay(55L)
            val overlay = inspectSystemUiOverlay()
            if (overlay == null) {
                sawTransientClear = true
                updateSystemUiVisibilityState()
                delay(postSettleMs)
                // Re-verify once after settle animation so we never race a closing or re-opening shade.
                if (inspectSystemUiOverlay() == null) {
                    return ClearWaitResult(
                        cleared = true,
                        sawTransientClear = true,
                        shrinkingDetected = shrinkingDetected,
                    )
                }
                // Card disappeared briefly then came right back (likely re-opened by an overlapping tap).
                return ClearWaitResult(
                    cleared = false,
                    sawTransientClear = true,
                    shrinkingDetected = shrinkingDetected,
                )
            }
            val curBottom = overlay.bounds.bottom
            if (curBottom > maxBottomSeen) {
                maxBottomSeen = curBottom
            } else if (extendOnShrinkMs > 0L && maxBottomSeen > 0 && curBottom < maxBottomSeen - 20) {
                shrinkingDetected = true
                deadline = hardDeadline
            }
        }
        return ClearWaitResult(
            cleared = false,
            sawTransientClear = sawTransientClear,
            shrinkingDetected = shrinkingDetected,
        )
    }

    private fun getSystemDimenPx(name: String): Int {
        val resId = resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else 0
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

    /**
     * Full WebView-friendly tree snapshot that preserves viewIdResourceName, selection state,
     * and offscreen WebView children (e.g. collapsed sub-questions in 完型填空 / 阅读理解).
     */
    fun snapshotFullWebViewNodes(): List<RawTreeNode> {
        val root = obtainTargetRootNode() ?: return emptyList()
        val result = ArrayList<RawTreeNode>(128)
        var visitedCount = 0

        fun traverse(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_TRAVERSE_DEPTH || visitedCount >= MAX_VISITED_NODES || result.size >= 600) {
                return
            }
            visitedCount++

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val viewId = node.viewIdResourceName?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val cls = node.className?.toString().orEmpty()
            val clickable = node.isClickable
            val editable = isNodeEditable(node, cls)
            val isImg = cls.endsWith(".Image") || cls.endsWith(".ImageView")
            val isDialog = cls.endsWith(".AlertDialog") || cls.endsWith(".Dialog")

            val interesting = text.isNotEmpty() ||
                desc.isNotEmpty() ||
                viewId.isNotEmpty() ||
                editable ||
                clickable ||
                isImg ||
                isDialog

            if (interesting) {
                result.add(
                    RawTreeNode(
                        index = result.size,
                        viewId = viewId,
                        text = text,
                        contentDesc = desc,
                        className = cls,
                        clickable = clickable,
                        editable = editable,
                        selected = node.isSelected,
                        checked = node.isChecked,
                        visibleToUser = node.isVisibleToUser,
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                        depth = depth,
                    ),
                )
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (visitedCount >= MAX_VISITED_NODES || result.size >= 600) break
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
        return result
    }

    suspend fun swipeGesture(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 220L,
    ): Boolean {
        val (screenW, screenH) = getScreenSize()
        if (screenW <= 0 || screenH <= 0) return false
        val maxX = (screenW - 2).coerceAtLeast(1).toFloat()
        val maxY = (screenH - 2).coerceAtLeast(1).toFloat()
        val path = Path().apply {
            moveTo(startX.coerceIn(1f, maxX), startY.coerceIn(1f, maxY))
            lineTo(endX.coerceIn(1f, maxX), endY.coerceIn(1f, maxY))
        }
        return dispatchPathGesture(path, durationMs.coerceIn(80L, 800L))
    }

    /**
     * Reliably fill text into an editable node at the given screen bounds.
     * Verifies whether ACTION_SET_TEXT actually updated the WebView input; if not (common in
     * Chaoxing WebView textareas, contenteditable boxes, and code editors), falls back to
     * tapping to focus + clipboard ACTION_PASTE.
     */
    suspend fun fillEditableAtBounds(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        text: String,
        preferPaste: Boolean = false,
    ): Boolean {
        val targetInfo = UiNodeInfo(
            id = -1,
            text = "",
            contentDesc = "",
            className = "android.widget.EditText",
            clickable = true,
            editable = true,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
        )

        if (preferPaste) {
            // CodeMirror / Ace editors ignore ACTION_SET_TEXT in JS even when textarea.value changes;
            // focus with normal IME mode and dispatch real clipboard ACTION_PASTE so JS paste handler fires.
            setSoftKeyboardHidden(false)
            val tapX = (left + ((right - left) * 0.35f).coerceIn(40f, 240f))
                .coerceIn((left + 4).toFloat(), (right - 4).coerceAtLeast(left + 4).toFloat())
            val tapY = ((top + bottom) / 2f + 16f).coerceIn((top + 4).toFloat(), (bottom + 40).toFloat())
            clickPoint(tapX, tapY)
            delay(360L)
            val pasted = performFocusedPasteOnly(targetInfo, text)
            delay(200L)
            dismissSoftKeyboardIfVisible()
            return pasted
        }

        val directOk = tryDirectSetText(targetInfo, text)
        if (directOk) {
            delay(90L)
            if (verifyEditableTextApplied(targetInfo, text)) {
                if (isSoftKeyboardVisible()) {
                    dismissSoftKeyboardIfVisible()
                }
                return true
            }
            Log.d(TAG, "ACTION_SET_TEXT returned true but WebView text did not update; falling back to tap+paste")
        }

        setSoftKeyboardHidden(true)
        clickRect(left, top, right, bottom)
        delay(200L)

        // Try focused ACTION_SET_TEXT first (avoids triggering Android 13+ clipboard overlay popup!).
        val focusedSetOk = tryDirectSetText(targetInfo, text)
        if (focusedSetOk) {
            delay(100L)
            if (verifyEditableTextApplied(targetInfo, text)) {
                dismissSoftKeyboardIfVisible()
                return true
            }
        }

        // Only fall back to clipboard paste if focused ACTION_SET_TEXT did not update WebView DOM.
        var ok = performFocusedPasteOnly(targetInfo, text)
        delay(120L)
        var verified = verifyEditableTextApplied(targetInfo, text)

        // Step 4: CodeMirror / Ace / stubborn WebView editors (e.g. 程序题 with "\u200b") require
        // normal IME focus (SHOW_MODE_AUTO) before accepting WebView paste events.
        if (!verified) {
            Log.d(TAG, "Editable text still unverified after hidden-IME paste; retrying with normal focus")
            setSoftKeyboardHidden(false)
            val tapX = (left + ((right - left) * 0.35f).coerceIn(40f, 240f))
                .coerceIn((left + 4).toFloat(), (right - 4).coerceAtLeast(left + 4).toFloat())
            val tapY = ((top + bottom) / 2f + 16f).coerceIn((top + 4).toFloat(), (bottom + 40).toFloat())
            clickPoint(tapX, tapY)
            delay(320L)
            val pasteWithImeOk = performFocusedPasteOnly(targetInfo, text)
            delay(150L)
            verified = verifyEditableTextApplied(targetInfo, text)
            if (!verified) {
                tryDirectSetText(targetInfo, text)
                delay(120L)
                verified = verifyEditableTextApplied(targetInfo, text)
            }
            ok = ok || pasteWithImeOk || verified
        }
        dismissSoftKeyboardIfVisible()
        return ok || verified
    }

    fun clickNodeByViewId(viewId: String): Boolean {
        val root = obtainTargetRootNode() ?: return false
        try {
            var clicked = false
            var visited = 0
            fun walk(node: AccessibilityNodeInfo, depth: Int) {
                if (clicked || depth > MAX_TRAVERSE_DEPTH || visited >= MAX_VISITED_NODES) return
                visited++
                if (node.viewIdResourceName == viewId && node.isClickable) {
                    clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (clicked) return
                }
                val count = node.childCount
                for (i in 0 until count) {
                    if (clicked || visited >= MAX_VISITED_NODES) break
                    val child = node.getChild(i) ?: continue
                    try {
                        walk(child, depth + 1)
                    } finally {
                        safeRecycle(child)
                    }
                }
            }
            walk(root, 0)
            return clicked
        } finally {
            safeRecycle(root)
        }
    }

    private fun verifyEditableTextApplied(targetInfo: UiNodeInfo, expected: String): Boolean {
        val cleanExpected = expected.trim()
        if (cleanExpected.isEmpty()) return true
        val root = obtainTargetRootNode() ?: return false
        var node: AccessibilityNodeInfo? = null
        return try {
            node = findLiveNodeMatchingBounds(root, targetInfo) ?: return false
            val actual = node.text?.toString()?.replace("\u200b", "")?.trim().orEmpty()
            if (actual.isEmpty() || actual == "请输入答案" || actual == "请输入程序代码！") {
                false
            } else {
                val probe = cleanExpected.take(12)
                actual.contains(probe, ignoreCase = true) || actual.length >= (cleanExpected.length / 2).coerceAtLeast(1)
            }
        } finally {
            if (node != null) safeRecycle(node)
            safeRecycle(root)
        }
    }

    private suspend fun performFocusedPasteOnly(targetInfo: UiNodeInfo, text: String): Boolean {
        val root = obtainTargetRootNode() ?: return false
        var targetNode: AccessibilityNodeInfo? = null
        var focusedNode: AccessibilityNodeInfo? = null
        try {
            targetNode = findLiveNodeMatchingBounds(root, targetInfo)
            focusedNode = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            val candidate = focusedNode ?: targetNode ?: return false
            runCatching { candidate.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }

            val clipboardOk = withContext(Dispatchers.Main) {
                runCatching {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        ?: return@runCatching false
                    val clip = ClipData.newPlainText("exam_answer", text).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            description.extras = android.os.PersistableBundle().apply {
                                putBoolean("android.content.extra.IS_SENSITIVE", true)
                            }
                        }
                    }
                    cm.setPrimaryClip(clip)
                    true
                }.getOrDefault(false)
            }
            if (!clipboardOk) return false

            delay(70L)
            val currentText = candidate.text?.toString()?.replace("\u200b", "")?.trim().orEmpty()
            val isPlaceholder = candidate.isShowingHintText ||
                currentText == "请输入答案" ||
                currentText == "请输入程序代码！"
            if (!isPlaceholder && currentText.isNotEmpty()) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, candidate.text?.length ?: currentText.length)
                }
                runCatching {
                    candidate.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                }
                delay(40L)
            }
            if (candidate.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                return true
            }
            if (targetNode != null && targetNode !== candidate && targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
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
                    val isDialog = className.endsWith(".AlertDialog") || className.endsWith(".Dialog")

                    val width = right - left
                    val height = bottom - top
                    val isGiantEmptyContainer =
                        !isDialog &&
                            width >= (screenW * 0.95f).toInt() &&
                            height >= (screenH * 0.85f).toInt() &&
                            text.isEmpty() &&
                            contentDesc.isEmpty() &&
                            !editable

                    if (!isGiantEmptyContainer && (text.isNotEmpty() || contentDesc.isNotEmpty() || clickable || editable || isDialog)) {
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
                    val clip = ClipData.newPlainText("exam_answer", text).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            description.extras = android.os.PersistableBundle().apply {
                                putBoolean("android.content.extra.IS_SENSITIVE", true)
                            }
                        }
                    }
                    cm.setPrimaryClip(clip)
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
            if (pkg != SELF_PLUGIN_PKG && !isSystemUiPackage(pkg)) {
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
            if (pkg != SELF_PLUGIN_PKG && !isSystemUiPackage(pkg) && fallbackRoot == null) {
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
