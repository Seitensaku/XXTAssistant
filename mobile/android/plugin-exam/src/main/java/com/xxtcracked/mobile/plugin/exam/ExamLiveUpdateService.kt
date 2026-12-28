package com.xxtcracked.mobile.plugin.exam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Pure Android 16/17 Official Live Updates (Promoted Ongoing Notification) foreground service
 * for the standalone Exam Assistant plugin.
 *
 * Key behaviors:
 * - Zero floating overlay (no SYSTEM_ALERT_WINDOW).
 * - All states use BigTextStyle so status-bar chips never leak progress bars or percentages.
 * - Status-bar chip shortCriticalText: "。" only when an unread answer/explanation is ready;
 *   invisible ideographic whitespace placeholder ("\u3000") in all other states.
 * - When the user opens the Live Update / notification shade while "。" is shown and then
 *   collapses it back to the app, the chip immediately returns to the whitespace placeholder.
 * - Built-in in-place pagination (上一页 / 下一页) without collapsing the Live Update card.
 * - Built-in 2-second anti-misclick exit countdown (退出 -> 2s -> 1s -> 确认退出).
 */
class ExamLiveUpdateService : Service() {

    private enum class CloseState {
        IDLE,
        COUNTDOWN_2,
        COUNTDOWN_1,
        ARMED,
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var stateCollectJob: Job? = null
    private var isInForeground = false

    private var currentSolverState = SolverUiState()
    private var pages: List<String> = emptyList()
    private var currentPageIndex: Int = 0
    private var lastContentSignature: String = ""
    private var isPreviewMode: Boolean = false

    // Chip "。" unread tracking
    private var hasUnreadAnswer: Boolean = false
    private var unreadViewedInSystemUi: Boolean = false

    // Anti-misclick close countdown (退出 -> 2s -> 1s -> 确认退出)
    private var closeState: CloseState = CloseState.IDLE
    private var closeCountdownRunnable: Runnable? = null

    // Prevent accidental rapid double-tap on pagination
    private var lastPageTapElapsedMs: Long = 0L

    // Keep-open heartbeat for Android 16 floating Live Update cards (prevents 5.7s auto-dismiss)
    private var keepOpenHeartbeatRunnable: Runnable? = null
    private var keepOpenHeartbeatCount: Int = 0
    private var lastHeartbeatPostElapsedMs: Long = 0L
    private var snoozeBackoffUntilElapsedMs: Long = 0L
    private var suppressHeartbeatForAction: Boolean = false
    private var isLiveCardCurrentlyOpen: Boolean = false

    private val systemUiVisibilityListener: (Boolean) -> Unit = { open ->
        mainHandler.post {
            onSystemUiOverlayVisibilityChanged(open)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        ensureNotificationChannel()
        ExamAccessibilityService.addSystemUiVisibilityListener(systemUiVisibilityListener)

        stateCollectJob = serviceScope.launch {
            ExamAutoSolverCoordinator.state.collectLatest { latest ->
                onSolverStateChanged(latest)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()

        when (intent?.action) {
            ACTION_START -> {
                isPreviewMode = false
                resetCloseCountdown(refresh = false)
                currentSolverState = ExamAutoSolverCoordinator.state.value
                rebuildPagesFromState(currentSolverState, resetPage = false)
                postCurrentNotification()
            }

            ACTION_PREVIEW -> {
                isPreviewMode = true
                resetCloseCountdown(refresh = false)
                pages = ExamReadableTextFormatter.buildPreviewPages(this)
                currentPageIndex = 0
                hasUnreadAnswer = true
                unreadViewedInSystemUi = false
                postCurrentNotification()
            }

            ACTION_REFRESH_LAYOUT -> {
                if (isPreviewMode) {
                    pages = ExamReadableTextFormatter.buildPreviewPages(this)
                    currentPageIndex = currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                } else {
                    rebuildPagesFromState(currentSolverState, resetPage = false)
                }
                postCurrentNotification()
            }

            ACTION_RECOGNIZE -> {
                isPreviewMode = false
                suppressHeartbeatForAction = true
                cancelKeepOpenHeartbeat()
                resetCloseCountdown(refresh = false)
                clearUnreadChip(refresh = false)
                ExamAutoSolverCoordinator.startSingle(applicationContext)
            }

            ACTION_AUTO -> {
                isPreviewMode = false
                suppressHeartbeatForAction = true
                cancelKeepOpenHeartbeat()
                resetCloseCountdown(refresh = false)
                clearUnreadChip(refresh = false)
                ExamAutoSolverCoordinator.startAuto(applicationContext)
            }

            ACTION_APPLY -> {
                isPreviewMode = false
                suppressHeartbeatForAction = true
                cancelKeepOpenHeartbeat()
                resetCloseCountdown(refresh = false)
                clearUnreadChip(refresh = false)
                ExamAutoSolverCoordinator.applyPendingActions(applicationContext)
            }

            ACTION_STOP -> {
                suppressHeartbeatForAction = false
                resetCloseCountdown(refresh = false)
                ExamAutoSolverCoordinator.stop(applicationContext)
                postCurrentNotification()
            }

            ACTION_PREV_PAGE -> {
                val now = SystemClock.uptimeMillis()
                if (now - lastPageTapElapsedMs < PAGE_TAP_DEBOUNCE_MS) {
                    return START_NOT_STICKY
                }
                lastPageTapElapsedMs = now
                resetCloseCountdown(refresh = false)
                if (hasUnreadAnswer) {
                    unreadViewedInSystemUi = true
                }
                if (pages.isNotEmpty() && currentPageIndex > 0) {
                    currentPageIndex--
                    postCurrentNotification(keepHeadsUpVisible = true)
                    rescheduleKeepOpenHeartbeatIfVisible()
                }
            }

            ACTION_NEXT_PAGE -> {
                val now = SystemClock.uptimeMillis()
                if (now - lastPageTapElapsedMs < PAGE_TAP_DEBOUNCE_MS) {
                    return START_NOT_STICKY
                }
                lastPageTapElapsedMs = now
                resetCloseCountdown(refresh = false)
                if (hasUnreadAnswer) {
                    unreadViewedInSystemUi = true
                }
                if (pages.isNotEmpty() && currentPageIndex < pages.lastIndex) {
                    currentPageIndex++
                    postCurrentNotification(keepHeadsUpVisible = true)
                    rescheduleKeepOpenHeartbeatIfVisible()
                }
            }

            ACTION_EXIT_TAP -> {
                onExitButtonTapped()
            }

            ACTION_SHUTDOWN_NOW -> {
                shutdownCleanly()
            }

            else -> {
                postCurrentNotification()
            }
        }

        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // When the user swipes/clears the exam plugin from Recents, exit the Live Update floating card cleanly.
        shutdownCleanly()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isServiceRunning = false
        cancelKeepOpenHeartbeat()
        cancelCloseCountdownTimer()
        ExamAccessibilityService.removeSystemUiVisibilityListener(systemUiVisibilityListener)
        stateCollectJob?.cancel()
        serviceScope.cancel()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        isInForeground = false
        super.onDestroy()
    }

    private fun onSolverStateChanged(newState: SolverUiState) {
        val prevState = currentSolverState
        currentSolverState = newState

        if (newState.running) {
            isPreviewMode = false
            suppressHeartbeatForAction = true
            cancelKeepOpenHeartbeat()
            resetCloseCountdown(refresh = false)
            // Show `。` on capsule when paused for manual security/face/CAPTCHA verification
            hasUnreadAnswer = newState.manualRequired
            unreadViewedInSystemUi = false
        } else {
            suppressHeartbeatForAction = false
        }

        val signature = buildString {
            append(newState.statusText)
            append('\u0001')
            append(newState.lastSummary)
            append('\u0001')
            append(newState.lastExplanation)
            append('\u0001')
            append(newState.errorText)
        }
        val contentChanged = signature != lastContentSignature

        // Detect transition from running -> finished with a valid answer/explanation.
        val justFinishedSolving = prevState.running &&
            !newState.running &&
            newState.errorText.isBlank() &&
            (newState.lastExplanation.isNotBlank() || newState.lastSummary.isNotBlank()) &&
            !newState.statusText.contains("已填入") &&
            !newState.statusText.contains("已停止")

        if (justFinishedSolving) {
            isPreviewMode = false
            hasUnreadAnswer = true
            unreadViewedInSystemUi = false
        } else if (newState.errorText.isNotBlank() || newState.statusText.contains("已填入")) {
            hasUnreadAnswer = false
            unreadViewedInSystemUi = false
        }

        if (!isPreviewMode) {
            rebuildPagesFromState(newState, resetPage = contentChanged && justFinishedSolving)
            lastContentSignature = signature
        }

        postCurrentNotification()
    }

    private fun rebuildPagesFromState(state: SolverUiState, resetPage: Boolean) {
        if (state.running) {
            pages = emptyList()
            currentPageIndex = 0
            return
        }
        val built = ExamReadableTextFormatter.buildPagesForState(
            context = this,
            summary = state.lastSummary,
            explanation = state.lastExplanation,
            errorText = state.errorText,
        )
        pages = built
        currentPageIndex = if (resetPage || built.isEmpty()) {
            0
        } else {
            currentPageIndex.coerceIn(0, built.lastIndex)
        }
    }

    private fun onSystemUiOverlayVisibilityChanged(open: Boolean) {
        isLiveCardCurrentlyOpen = open
        val now = SystemClock.uptimeMillis()
        if (open) {
            if (hasUnreadAnswer) {
                unreadViewedInSystemUi = true
                Log.d(TAG, "SystemUI opened while unread answer active; armed to clear on collapse")
            }
            if (!suppressHeartbeatForAction && !currentSolverState.running) {
                keepOpenHeartbeatCount = 0
                scheduleNextKeepOpenHeartbeat()
            }
        } else {
            // If the card collapsed immediately after a heartbeat post, the package is currently
            // snoozed by a manual upward swipe; back off heartbeats so we don't cut short the 5.7s view.
            if (lastHeartbeatPostElapsedMs > 0L && (now - lastHeartbeatPostElapsedMs) <= 450L) {
                snoozeBackoffUntilElapsedMs = now + SNOOZE_BACKOFF_MS
                Log.d(TAG, "Detected immediate collapse after heartbeat; pausing heartbeat for ${SNOOZE_BACKOFF_MS}ms")
            }
            cancelKeepOpenHeartbeat()
            var needsRefresh = false
            if (hasUnreadAnswer && unreadViewedInSystemUi) {
                hasUnreadAnswer = false
                unreadViewedInSystemUi = false
                needsRefresh = true
                Log.d(TAG, "SystemUI collapsed after viewing; clearing chip back to placeholder")
            }
            if (closeState != CloseState.IDLE) {
                resetCloseCountdown(refresh = false)
                needsRefresh = true
            }
            if (needsRefresh) {
                postCurrentNotification()
            }
        }
    }

    private fun rescheduleKeepOpenHeartbeatIfVisible() {
        if (isLiveCardCurrentlyOpen && !suppressHeartbeatForAction && !currentSolverState.running) {
            keepOpenHeartbeatCount = 0
            scheduleNextKeepOpenHeartbeat()
        }
    }

    private fun scheduleNextKeepOpenHeartbeat() {
        cancelKeepOpenHeartbeat()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return
        if (suppressHeartbeatForAction || currentSolverState.running) return
        if (SystemClock.uptimeMillis() < snoozeBackoffUntilElapsedMs) return
        if (keepOpenHeartbeatCount >= MAX_KEEP_OPEN_HEARTBEATS) return

        val r = Runnable {
            keepOpenHeartbeatRunnable = null
            val a11y = ExamAccessibilityService.instance
            val stillFloating = isLiveCardCurrentlyOpen && (a11y == null || a11y.isFloatingLiveCardOpen())
            if (!stillFloating || suppressHeartbeatForAction || currentSolverState.running) {
                return@Runnable
            }
            if (SystemClock.uptimeMillis() < snoozeBackoffUntilElapsedMs) {
                return@Runnable
            }
            keepOpenHeartbeatCount++
            lastHeartbeatPostElapsedMs = SystemClock.uptimeMillis()
            Log.d(TAG, "Keep-open heartbeat #$keepOpenHeartbeatCount refreshing floating Live Update card")
            postCurrentNotification(keepHeadsUpVisible = true)
            if (keepOpenHeartbeatCount < MAX_KEEP_OPEN_HEARTBEATS) {
                scheduleNextKeepOpenHeartbeat()
            }
        }
        keepOpenHeartbeatRunnable = r
        mainHandler.postDelayed(r, KEEP_OPEN_HEARTBEAT_MS)
    }

    private fun cancelKeepOpenHeartbeat() {
        keepOpenHeartbeatRunnable?.let { mainHandler.removeCallbacks(it) }
        keepOpenHeartbeatRunnable = null
    }

    private fun clearUnreadChip(refresh: Boolean) {
        hasUnreadAnswer = false
        unreadViewedInSystemUi = false
        if (refresh) {
            postCurrentNotification()
        }
    }

    private fun onExitButtonTapped() {
        when (closeState) {
            CloseState.IDLE -> {
                closeState = CloseState.COUNTDOWN_2
                postCurrentNotification(keepHeadsUpVisible = true)
                rescheduleKeepOpenHeartbeatIfVisible()
                scheduleCloseStep(1_000L) {
                    if (closeState == CloseState.COUNTDOWN_2) {
                        closeState = CloseState.COUNTDOWN_1
                        postCurrentNotification(keepHeadsUpVisible = true)
                        rescheduleKeepOpenHeartbeatIfVisible()
                        scheduleCloseStep(1_000L) {
                            if (closeState == CloseState.COUNTDOWN_1) {
                                closeState = CloseState.ARMED
                                postCurrentNotification(keepHeadsUpVisible = true)
                                rescheduleKeepOpenHeartbeatIfVisible()
                                scheduleCloseStep(5_000L) {
                                    resetCloseCountdown(refresh = true)
                                }
                            }
                        }
                    }
                }
            }

            CloseState.COUNTDOWN_2, CloseState.COUNTDOWN_1 -> {
                // Intentionally ignored until the 2-second countdown finishes.
            }

            CloseState.ARMED -> {
                shutdownCleanly()
            }
        }
    }

    private fun scheduleCloseStep(delayMs: Long, action: () -> Unit) {
        cancelCloseCountdownTimer()
        val r = Runnable { action() }
        closeCountdownRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelCloseCountdownTimer() {
        closeCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        closeCountdownRunnable = null
    }

    private fun resetCloseCountdown(refresh: Boolean) {
        cancelCloseCountdownTimer()
        if (closeState != CloseState.IDLE) {
            closeState = CloseState.IDLE
            if (refresh) {
                postCurrentNotification()
            }
        }
    }

    private fun shutdownCleanly() {
        suppressHeartbeatForAction = true
        cancelKeepOpenHeartbeat()
        cancelCloseCountdownTimer()
        closeState = CloseState.IDLE
        hasUnreadAnswer = false
        unreadViewedInSystemUi = false
        isPreviewMode = false
        ExamAutoSolverCoordinator.stop()
        ExamAutoSolverCoordinator.resetSessionState()
        ExamScreenCaptureService.stop(applicationContext)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        isInForeground = false
        stopSelf()
    }

    private fun resolveExitButtonLabel(): String = when (closeState) {
        CloseState.IDLE -> "退出"
        CloseState.COUNTDOWN_2 -> "2s"
        CloseState.COUNTDOWN_1 -> "1s"
        CloseState.ARMED -> "确认退出"
    }

    private data class RenderedContent(
        val title: String,
        val collapsedSummary: String,
        val bigText: String,
        val chipText: String,
        val actions: List<Pair<String, PendingIntent>>,
    )

    private fun buildRenderedContent(): RenderedContent {
        val state = currentSolverState
        val chipText = if (hasUnreadAnswer) CHIP_UNREAD_DOT else CHIP_BLANK_PLACEHOLDER

        // 1. Running state (recognizing or filling)
        if (!isPreviewMode && state.running) {
            val status = state.statusText.ifBlank { "处理中..." }
            return RenderedContent(
                title = status,
                collapsedSummary = status,
                bigText = "$status\n请保持学习通题目页面在前台。",
                chipText = CHIP_BLANK_PLACEHOLDER,
                actions = listOf("停止" to servicePendingIntent(ACTION_STOP, REQ_STOP)),
            )
        }

        val totalPages = pages.size
        val hasResult = isPreviewMode ||
            totalPages > 0 ||
            state.errorText.isNotBlank() ||
            state.lastSummary.isNotBlank() ||
            state.lastExplanation.isNotBlank()

        // 2. Idle state (before first recognition)
        if (!hasResult) {
            val idleTitle = "考试助手 · 就绪"
            val idleBody = "点击「识别」查看单题解析，或点「全自动」全卷扫描分批作答（绝不自动交卷）。"
            return RenderedContent(
                title = idleTitle,
                collapsedSummary = idleBody,
                bigText = idleBody,
                chipText = CHIP_BLANK_PLACEHOLDER,
                actions = listOf(
                    "识别" to servicePendingIntent(ACTION_RECOGNIZE, REQ_RECOGNIZE),
                    "全自动" to servicePendingIntent(ACTION_AUTO, REQ_AUTO),
                    resolveExitButtonLabel() to servicePendingIntent(ACTION_EXIT_TAP, REQ_EXIT),
                ),
            )
        }

        // 3. Result / Preview display state (1 page or multi-page)
        val safePageIndex = if (totalPages > 0) currentPageIndex.coerceIn(0, totalPages - 1) else 0
        val pageBody = if (totalPages > 0) {
            pages[safePageIndex]
        } else {
            state.errorText.ifBlank { state.statusText.ifBlank { "识别完成" } }
        }

        val canApply = !isPreviewMode && state.canApplyPendingActions && !state.running
        val pageSuffix = if (totalPages > 1) " (${safePageIndex + 1}/$totalPages)" else ""
        val titlePrefix = when {
            isPreviewMode -> "预览 · ${ExamLiveUpdatePrefs.getDensityPreset(this).label}"
            state.errorText.isNotBlank() -> state.statusText.ifBlank { "识别失败" }
            state.statusText.contains("已填入") -> "已填入"
            state.manualRequired -> "主观/计算题"
            canApply -> "已识别"
            else -> state.statusText.ifBlank { "识别完成" }.take(24)
        }
        val title = "$titlePrefix$pageSuffix"
        val firstLine = pageBody.lineSequence().firstOrNull { it.isNotBlank() }?.take(36) ?: title

        val actions = buildResultActions(
            totalPages = totalPages,
            pageIndex = safePageIndex,
            canApply = canApply,
        )

        return RenderedContent(
            title = title,
            collapsedSummary = firstLine,
            bigText = pageBody,
            chipText = chipText,
            actions = actions,
        )
    }

    private fun buildResultActions(
        totalPages: Int,
        pageIndex: Int,
        canApply: Boolean,
    ): List<Pair<String, PendingIntent>> {
        val recognize = "识别" to servicePendingIntent(ACTION_RECOGNIZE, REQ_RECOGNIZE)
        val auto = "全自动" to servicePendingIntent(ACTION_AUTO, REQ_AUTO)
        val apply = "填入" to servicePendingIntent(ACTION_APPLY, REQ_APPLY)
        val prev = "上一页" to servicePendingIntent(ACTION_PREV_PAGE, REQ_PREV)
        val next = "下一页" to servicePendingIntent(ACTION_NEXT_PAGE, REQ_NEXT)
        val exit = resolveExitButtonLabel() to servicePendingIntent(ACTION_EXIT_TAP, REQ_EXIT)

        // Single page (N <= 1)
        if (totalPages <= 1) {
            return if (canApply) {
                listOf(recognize, apply, exit)
            } else {
                listOf(recognize, auto, exit)
            }
        }

        // First page of N (N >= 2)
        if (pageIndex <= 0) {
            return if (canApply) {
                listOf(recognize, apply, next)
            } else {
                listOf(recognize, next, exit)
            }
        }

        // Last page of N (N >= 2): 识别 / 上一页 / 全自动
        if (pageIndex >= totalPages - 1) {
            return listOf(recognize, prev, auto)
        }

        // Middle page (1 .. N-2): 识别 / 下一页 / 上一页
        return listOf(recognize, next, prev)
    }

    private fun postCurrentNotification(keepHeadsUpVisible: Boolean = false) {
        val rendered = buildRenderedContent()
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            runCatching { buildAndroid16PlusNotification(rendered, keepHeadsUpVisible) }
                .getOrElse { err ->
                    Log.w(TAG, "Android 16+ LiveUpdate build failed, falling back to legacy", err)
                    buildLegacyNotification(rendered)
                }
        } else {
            buildLegacyNotification(rendered)
        }

        if (!isInForeground) {
            val started = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                true
            }.getOrElse { err ->
                Log.w(TAG, "startForeground failed, falling back to notify()", err)
                false
            }
            if (started) {
                isInForeground = true
            } else {
                runCatching {
                    getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
                }
            }
        } else {
            runCatching {
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun buildAndroid16PlusNotification(
        rendered: RenderedContent,
        keepHeadsUpVisible: Boolean,
    ): Notification {
        // IMPORTANT:
        // - Always use BigTextStyle (never ProgressStyle or custom RemoteViews) so status-bar
        //   chips never leak progress percentages or custom widgets.
        // - Set setShowWhen(false) so the chip never falls back to displaying a timestamp.
        // - When keepHeadsUpVisible is true (user tapped Prev/Next/Exit on the floating Live
        //   Update chip card), post on the silent HIGH-importance channel with onlyAlertOnce=false
        //   so the floating card updates and stays visible instead of dismissing immediately.
        // - All passive/background updates use onlyAlertOnce=true so no unsolicited heads-up pops up.
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_exam_notif)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentTitle(rendered.title)
            .setContentText(rendered.collapsedSummary)
            .setStyle(
                Notification.BigTextStyle()
                    .setBigContentTitle(rendered.title)
                    .bigText(rendered.bigText),
            )
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(!keepHeadsUpVisible)
            .setCategory(Notification.CATEGORY_STATUS)

        applyRequestPromotedOngoing(builder, true)
        applyShortCriticalText(builder, rendered.chipText)

        for ((label, pi) in rendered.actions.take(3)) {
            builder.addAction(
                Notification.Action.Builder(null as android.graphics.drawable.Icon?, label, pi).build(),
            )
        }

        val built = builder.build()
        val promotable = runCatching { built.hasPromotableCharacteristics() }.getOrDefault(false)
        lastPromotableCharacteristics = promotable
        Log.d(
            TAG,
            "Posted LiveUpdate promotable=$promotable keepHun=$keepHeadsUpVisible chip=[${rendered.chipText}] " +
                "title=[${rendered.title}] pages=${pages.size} idx=$currentPageIndex " +
                "actions=${rendered.actions.map { it.first }}",
        )
        return built
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun applyRequestPromotedOngoing(builder: Notification.Builder, request: Boolean) {
        try {
            builder.setRequestPromotedOngoing(request)
        } catch (_: NoSuchMethodError) {
            // Android 16.0 (API 36.0 / BP2A) does not expose Notification.Builder.setRequestPromotedOngoing;
            // writing the underlying extra via addExtras preserves style & shortCriticalText metadata.
            builder.addExtras(
                Bundle().apply {
                    putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, request)
                },
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun applyShortCriticalText(builder: Notification.Builder, chipText: String) {
        try {
            builder.setShortCriticalText(chipText)
        } catch (_: NoSuchMethodError) {
            // Guard against OEM ROMs missing the symbol.
        }
    }

    private fun buildLegacyNotification(rendered: RenderedContent): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_exam_notif)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentTitle(rendered.title)
            .setContentText(rendered.collapsedSummary)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .setBigContentTitle(rendered.title)
                    .bigText(rendered.bigText),
            )
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        for ((label, pi) in rendered.actions.take(3)) {
            builder.addAction(0, label, pi)
        }
        return builder.build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, ExamLiveUpdateService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.live_update_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = getString(R.string.live_update_channel_desc)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "ExamLiveUpdateSvc"
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        const val CHANNEL_ID = "exam_live_updates_v2"
        const val NOTIFICATION_ID = 20271

        // Ideographic full-width space matches "。" width and is not stripped by Java String.trim().
        const val CHIP_BLANK_PLACEHOLDER = "\u3000"
        const val CHIP_UNREAD_DOT = "。"

        private const val PAGE_TAP_DEBOUNCE_MS = 120L
        private const val KEEP_OPEN_HEARTBEAT_MS = 3_400L
        private const val MAX_KEEP_OPEN_HEARTBEATS = 25
        private const val SNOOZE_BACKOFF_MS = 60_000L

        const val ACTION_START = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_START"
        const val ACTION_PREVIEW = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_PREVIEW"
        const val ACTION_REFRESH_LAYOUT = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_REFRESH_LAYOUT"
        const val ACTION_RECOGNIZE = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_RECOGNIZE"
        const val ACTION_AUTO = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_AUTO"
        const val ACTION_APPLY = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_APPLY"
        const val ACTION_STOP = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_STOP"
        const val ACTION_PREV_PAGE = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_PREV_PAGE"
        const val ACTION_NEXT_PAGE = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_NEXT_PAGE"
        const val ACTION_EXIT_TAP = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_EXIT_TAP"
        const val ACTION_SHUTDOWN_NOW = "com.XxtAssistant.mobile.plugin.exam.action.LIVE_SHUTDOWN_NOW"

        private const val REQ_RECOGNIZE = 4101
        private const val REQ_APPLY = 4102
        private const val REQ_STOP = 4103
        private const val REQ_PREV = 4104
        private const val REQ_NEXT = 4105
        private const val REQ_EXIT = 4106
        private const val REQ_AUTO = 4107

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        var lastPromotableCharacteristics: Boolean? = null
            private set

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, ExamLiveUpdateService::class.java).apply {
                action = ACTION_START
            }
            runCatching { ContextCompat.startForegroundService(context.applicationContext, intent) }
        }

        fun postPreview(context: Context) {
            val intent = Intent(context.applicationContext, ExamLiveUpdateService::class.java).apply {
                action = ACTION_PREVIEW
            }
            runCatching { ContextCompat.startForegroundService(context.applicationContext, intent) }
        }

        fun refreshLayoutIfRunning(context: Context) {
            if (!isServiceRunning) return
            val intent = Intent(context.applicationContext, ExamLiveUpdateService::class.java).apply {
                action = ACTION_REFRESH_LAYOUT
            }
            runCatching { context.applicationContext.startService(intent) }
        }

        fun stop(context: Context) {
            if (!isServiceRunning) return
            val intent = Intent(context.applicationContext, ExamLiveUpdateService::class.java).apply {
                action = ACTION_SHUTDOWN_NOW
            }
            runCatching { context.applicationContext.startService(intent) }
        }
    }
}
