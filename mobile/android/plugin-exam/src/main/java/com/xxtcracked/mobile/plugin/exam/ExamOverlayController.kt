package com.xxtcracked.mobile.plugin.exam

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.min

object ExamOverlayController {

    private class BubbleIndicatorView(context: Context) : View(context) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = BUBBLE_RING_BLUE
        }
        private val errorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = BUBBLE_ERROR_RED
        }
        private val errorBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = DOT_BORDER
        }
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = BUBBLE_CHECK_BLUE
        }
        private val checkPath = Path()

        private var isError = false
        private var showCheckmark = false
        private var isRunning = false
        private var ringColor = ExamOverlayColorPrefs.DEFAULT_CHAOXING_BLUE
        private var checkColor = ExamOverlayColorPrefs.DEFAULT_CHAOXING_BLUE

        fun updateColors(ring: Int, check: Int) {
            val r = ring or 0xFF000000.toInt()
            val c = check or 0xFF000000.toInt()
            if (ringColor == r && checkColor == c) return
            ringColor = r
            checkColor = c
            invalidate()
        }

        fun updateVisual(error: Boolean, check: Boolean, running: Boolean) {
            if (isError == error && showCheckmark == check && isRunning == running) return
            isError = error
            showCheckmark = check
            isRunning = running
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            val strokeW = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                2.5f,
                context.resources.displayMetrics,
            )
            val borderW = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                1f,
                context.resources.displayMetrics,
            )
            val radius = min(cx, cy) - strokeW / 2f - borderW
            if (radius <= 0f) return

            if (isError) {
                canvas.drawCircle(cx, cy, radius, errorFillPaint)
                errorBorderPaint.strokeWidth = borderW
                canvas.drawCircle(cx, cy, radius, errorBorderPaint)
            } else {
                ringPaint.strokeWidth = strokeW
                ringPaint.color = ringColor
                canvas.drawCircle(cx, cy, radius, ringPaint)
                if (showCheckmark) {
                    checkPaint.color = checkColor
                    checkPaint.strokeWidth = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        2.2f,
                        context.resources.displayMetrics,
                    )
                    checkPath.reset()
                    checkPath.moveTo(cx - radius * 0.42f, cy + radius * 0.02f)
                    checkPath.lineTo(cx - radius * 0.10f, cy + radius * 0.34f)
                    checkPath.lineTo(cx + radius * 0.44f, cy - radius * 0.28f)
                    canvas.drawPath(checkPath, checkPaint)
                }
            }
        }
    }

    private enum class CloseState {
        IDLE,
        COUNTDOWN_2,
        COUNTDOWN_1,
        ARMED,
    }

    private const val PANEL_DEFAULT_WIDTH_DP = 252
    private const val SURFACE_BG_DEFAULT = 0xC816181C.toInt()
    private const val SURFACE_BG_OLED = 0xD20C0D10.toInt()
    private const val SURFACE_BORDER = 0x26FFFFFF
    private const val PILL_BG = 0x24FFFFFF
    private const val PILL_TEXT = 0xE0FFFFFF.toInt()
    private const val BUBBLE_RING_BLUE = ExamOverlayColorPrefs.DEFAULT_CHAOXING_BLUE
    private const val BUBBLE_CHECK_BLUE = ExamOverlayColorPrefs.DEFAULT_CHAOXING_BLUE
    private const val BUBBLE_ERROR_RED = 0xDCF87171.toInt()
    private const val DOT_BORDER = 0x44FFFFFF
    private const val CLOSE_RED_COLOR = 0xC8D93025.toInt()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var appContext: Context? = null
    private var windowManager: WindowManager? = null
    private var rootContainer: FrameLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var bubbleView: FrameLayout? = null
    private var bubbleDotView: View? = null
    private var bubbleIndicatorView: BubbleIndicatorView? = null
    private var expandedPanel: LinearLayout? = null
    private var solvedBadgeView: TextView? = null
    private var statusTextView: TextView? = null
    private var detailTextView: TextView? = null
    private var headerRowRef: LinearLayout? = null
    private var actionBtnRowRef: LinearLayout? = null
    private var explanationSection: LinearLayout? = null
    private var explanationZoomBtn: TextView? = null
    private var explanationToggleBtn: TextView? = null
    private var explanationWebView: WebView? = null
    private var btnApplyPending: TextView? = null
    private var btnSingle: TextView? = null
    private var btnAuto: TextView? = null
    private var btnStop: TextView? = null
    private var btnClose: TextView? = null

    private var isExpanded = false
    private var isTemporarilyHidden = false
    private var explanationExpanded = true
    private var explanationZoomed = false
    private var readerPageLoaded = false
    private var pendingMarkdownToRender: String? = null
    private var lastSeenExplanation = ""
    private var closeState = CloseState.IDLE
    private var closeCountdownRunnable: Runnable? = null
    private var animGeneration = 0
    private var pulseAnimator: ObjectAnimator? = null
    private var sizeAnimator: ValueAnimator? = null
    private var expHeightAnimator: ValueAnimator? = null
    private var isHidingAnimated = false
    private var hasUnreadSingleResult = false
    private var hasUnreadError = false
    private var lastErrorSignature = ""
    private var currentState = SolverUiState()
    private var currentThemeSpec: ExamBackendClient.HostThemeSpec? = null
    private var stateCollectJob: Job? = null
    private var themeSyncJob: Job? = null

    fun show(context: Context) {
        val appCtx = context.applicationContext
        runOnMain {
            if (!Settings.canDrawOverlays(appCtx)) {
                return@runOnMain
            }
            appContext = appCtx
            if (rootContainer != null) {
                isTemporarilyHidden = false
                val wasHiding = isHidingAnimated
                isHidingAnimated = false
                rootContainer?.visibility = View.VISIBLE
                syncHostThemeAsync(appCtx)
                refreshAppearanceColors(appCtx)
                renderState(currentState)
                if (wasHiding) {
                    animateOverlayOpen()
                }
                return@runOnMain
            }

            currentThemeSpec = ExamBackendClient.resolveCachedOrSystemThemeSpec(appCtx)

            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@runOnMain
            windowManager = wm

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            val initialFlags = if (isExpanded && !isTemporarilyHidden) {
                baseFlags or WindowManager.LayoutParams.FLAG_SECURE
            } else {
                baseFlags
            }

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                initialFlags,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(appCtx, 14)
                y = dp(appCtx, 140)
            }
            layoutParams = lp

            val root = buildOverlayViews(appCtx)
            rootContainer = root
            root.visibility = if (isTemporarilyHidden) View.INVISIBLE else View.VISIBLE

            runCatching {
                wm.addView(root, lp)
            }.onFailure {
                rootContainer = null
                layoutParams = null
                return@runOnMain
            }

            stateCollectJob?.cancel()
            stateCollectJob = uiScope.launch {
                ExamAutoSolverCoordinator.state.collectLatest { latest ->
                    currentState = latest
                    renderState(latest)
                }
            }
            syncHostThemeAsync(appCtx)
            renderState(ExamAutoSolverCoordinator.state.value)
            if (!isTemporarilyHidden) {
                animateOverlayOpen()
            }
        }
    }

    private fun animateOverlayOpen() {
        val activeView: View = (if (isExpanded) expandedPanel else bubbleView) ?: return
        cancelOverlayAnimations()
        val gen = animGeneration
        activeView.visibility = View.VISIBLE
        activeView.alpha = 0f
        activeView.scaleX = 0.72f
        activeView.scaleY = 0.72f
        activeView.post {
            if (gen != animGeneration || rootContainer == null || isHidingAnimated || isTemporarilyHidden) {
                return@post
            }
            if (isExpanded) {
                activeView.pivotX = 0f
                activeView.pivotY = 0f
            } else {
                activeView.pivotX = activeView.width / 2f
                activeView.pivotY = activeView.height / 2f
            }
            clampWindowPositionImmediate()
            activeView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .withEndAction {
                    if (gen == animGeneration) {
                        clampWindowPositionImmediate()
                        updateBubblePulse()
                    }
                }
                .start()
        }
    }

    private fun syncHostThemeAsync(appCtx: Context) {
        themeSyncJob?.cancel()
        themeSyncJob = uiScope.launch {
            val spec = runCatching { ExamBackendClient.fetchHostThemeSpec(appCtx) }.getOrNull()
                ?: return@launch
            currentThemeSpec = spec
            applyOverlayTheme(appCtx, spec)
        }
    }

    private fun applyOverlayTheme(ctx: Context, spec: ExamBackendClient.HostThemeSpec) {
        val surfaceBg = if (spec.mode == "oled") SURFACE_BG_OLED else SURFACE_BG_DEFAULT
        (expandedPanel?.background as? GradientDrawable)?.apply {
            setColor(surfaceBg)
            setStroke(dp(ctx, 1), SURFACE_BORDER)
        }
    }

    fun hide(animate: Boolean = true) {
        runOnMain {
            if (!animate || rootContainer == null || isTemporarilyHidden) {
                detachAndCleanupOverlay()
                return@runOnMain
            }
            if (isHidingAnimated) {
                return@runOnMain
            }
            isHidingAnimated = true
            resetCloseCountdown()
            stopBubblePulse()
            sizeAnimator?.cancel()
            sizeAnimator = null
            expHeightAnimator?.cancel()
            expHeightAnimator = null
            animGeneration++
            val gen = animGeneration
            val activeView: View? = if (isExpanded) expandedPanel else bubbleView
            if (activeView == null) {
                detachAndCleanupOverlay()
                return@runOnMain
            }
            if (isExpanded) {
                activeView.pivotX = 0f
                activeView.pivotY = 0f
            } else {
                activeView.pivotX = activeView.width / 2f
                activeView.pivotY = activeView.height / 2f
            }
            activeView.animate()
                .alpha(0f)
                .scaleX(0.76f)
                .scaleY(0.76f)
                .setDuration(180L)
                .setInterpolator(AccelerateInterpolator(1.3f))
                .withEndAction {
                    if (gen == animGeneration && isHidingAnimated) {
                        detachAndCleanupOverlay()
                    }
                }
                .start()
        }
    }

    private fun detachAndCleanupOverlay() {
        isHidingAnimated = false
        resetCloseCountdown()
        cancelOverlayAnimations()
        stopBubblePulse()
        stateCollectJob?.cancel()
        stateCollectJob = null
        themeSyncJob?.cancel()
        themeSyncJob = null
        val root = rootContainer
        val wm = windowManager
        if (root != null && wm != null) {
            runCatching { wm.removeViewImmediate(root) }
        }
        rootContainer = null
        layoutParams = null
        bubbleView = null
        bubbleDotView = null
        bubbleIndicatorView = null
        expandedPanel = null
        solvedBadgeView = null
        statusTextView = null
        detailTextView = null
        headerRowRef = null
        actionBtnRowRef = null
        explanationSection = null
        explanationZoomBtn = null
        explanationToggleBtn = null
        explanationWebView?.let { wv ->
            runCatching {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.removeAllViews()
                wv.destroy()
            }
        }
        explanationWebView = null
        btnApplyPending = null
        btnSingle = null
        btnAuto = null
        btnStop = null
        btnClose = null
        isExpanded = false
        isTemporarilyHidden = false
        lastSeenExplanation = ""
        pendingMarkdownToRender = null
        readerPageLoaded = false
        explanationExpanded = true
        explanationZoomed = false
        hasUnreadSingleResult = false
        hasUnreadError = false
        lastErrorSignature = ""
    }

    fun notifySingleResultReady() {
        runOnMain {
            if (rootContainer == null) return@runOnMain
            isTemporarilyHidden = false
            rootContainer?.visibility = View.VISIBLE
            explanationExpanded = true
            updateExplanationExpandedUi(animate = false)
            if (!isExpanded) {
                hasUnreadSingleResult = true
                updateBubbleIndicator()
                clampWindowPosition()
            } else {
                setOverlaySecureFlag(true)
                clampWindowPosition()
            }
        }
    }

    fun refreshAppearanceColors(context: Context) {
        val appCtx = context.applicationContext
        runOnMain {
            val ring = ExamOverlayColorPrefs.getRingColor(appCtx)
            val check = ExamOverlayColorPrefs.getCheckColor(appCtx)
            bubbleIndicatorView?.updateColors(ring, check)
        }
    }

    private fun updateBubbleIndicator() {
        bubbleIndicatorView?.updateVisual(
            error = hasUnreadError,
            check = hasUnreadSingleResult && !hasUnreadError,
            running = currentState.running,
        )
    }

    fun expandForExplanation() {
        runOnMain {
            if (rootContainer == null) {
                appContext?.let { show(it) }
            }
            if (rootContainer == null) return@runOnMain
            isTemporarilyHidden = false
            rootContainer?.visibility = View.VISIBLE
            explanationExpanded = true
            updateExplanationExpandedUi(animate = false)
            if (!isExpanded) {
                setExpanded(true, animate = true)
            } else {
                setOverlaySecureFlag(true)
                clampWindowPosition()
            }
        }
    }

    fun setTemporarilyHidden(hidden: Boolean) {
        runOnMain {
            isTemporarilyHidden = hidden
            val root = rootContainer
            val lp = layoutParams
            val wm = windowManager
            if (hidden) {
                cancelOverlayAnimations()
                stopBubblePulse()
                if (lp != null) {
                    lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
                }
                root?.visibility = View.GONE
                if (root != null && lp != null && wm != null) {
                    runCatching { wm.updateViewLayout(root, lp) }
                }
            } else {
                if (lp != null) {
                    lp.flags = if (isExpanded) {
                        lp.flags or WindowManager.LayoutParams.FLAG_SECURE
                    } else {
                        lp.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
                    }
                }
                root?.visibility = View.VISIBLE
                if (root != null && lp != null && wm != null) {
                    runCatching { wm.updateViewLayout(root, lp) }
                }
                updateBubblePulse()
            }
        }
    }

    fun updateState(state: SolverUiState) {
        runOnMain {
            currentState = state
            renderState(state)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildOverlayViews(ctx: Context): FrameLayout {
        val root = FrameLayout(ctx)

        // 1) Collapsed floating bubble: hollow #4DB7FF circle centered in a 44dp touch target
        val bubble = FrameLayout(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44))
            elevation = 0f
        }

        val bDot = BubbleIndicatorView(ctx).apply {
            elevation = dpF(ctx, 2)
            updateColors(
                ring = ExamOverlayColorPrefs.getRingColor(ctx),
                check = ExamOverlayColorPrefs.getCheckColor(ctx),
            )
        }
        bubble.addView(
            bDot,
            FrameLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22), Gravity.CENTER),
        )
        attachDragBehavior(
            ctx = ctx,
            target = bubble,
            onClick = { setExpanded(true, animate = true) },
        )
        bubbleDotView = bDot
        bubbleIndicatorView = bDot
        bubbleView = bubble
        updateBubbleIndicator()

        // 2) Expanded muted translucent dark-glass control bar
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 8), dp(ctx, 7), dp(ctx, 8), dp(ctx, 7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(ctx, 13)
                setColor(SURFACE_BG_DEFAULT)
                setStroke(dp(ctx, 1), SURFACE_BORDER)
            }
            elevation = dpF(ctx, 6)
            visibility = View.GONE
        }

        // Header row (draggable)
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val collapseBtn = TextView(ctx).apply {
            text = "收起"
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            setTextColor(PILL_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            minWidth = dp(ctx, 92)
            minHeight = dp(ctx, 22)
            setPadding(dp(ctx, 22), dp(ctx, 2), dp(ctx, 22), dp(ctx, 2))
            background = GradientDrawable().apply {
                cornerRadius = dpF(ctx, 8)
                setColor(PILL_BG)
            }
            setOnClickListener {
                setExpanded(false, animate = true)
            }
        }
        header.addView(collapseBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginEnd = dp(ctx, 6)
        })

        val titleView = TextView(ctx).apply {
            text = "考试助手"
            setTextColor(PILL_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
        }
        header.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val solvedBadge = TextView(ctx).apply {
            text = "已答 0"
            setTextColor(0xB8FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            setPadding(dp(ctx, 5), dp(ctx, 1), dp(ctx, 5), dp(ctx, 1))
            background = GradientDrawable().apply {
                cornerRadius = dpF(ctx, 8)
                setColor(0x18FFFFFF)
            }
        }
        header.addView(solvedBadge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginEnd = dp(ctx, 4)
        })
        solvedBadgeView = solvedBadge

        val closeBtn = makeMiniIconButton(ctx, "关闭") {
            onCloseButtonTapped()
        }
        btnClose = closeBtn
        header.addView(closeBtn)

        val expandPad = dp(ctx, 14)
        val expandRightPad = dp(ctx, 10)
        val updateCollapseDelegates = {
            if (collapseBtn.width > 0 && collapseBtn.height > 0) {
                val hRect = Rect()
                collapseBtn.getHitRect(hRect)
                hRect.left -= expandPad
                hRect.top -= expandPad
                hRect.right += expandRightPad
                hRect.bottom += expandPad
                header.touchDelegate = TouchDelegate(hRect, collapseBtn)

                val pRect = Rect(hRect)
                pRect.offset(header.left, header.top)
                panel.touchDelegate = TouchDelegate(pRect, collapseBtn)
            }
        }
        header.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateCollapseDelegates() }
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateCollapseDelegates() }

        attachDragBehavior(
            ctx,
            header,
            onClick = null,
            shouldIgnoreTouch = { ev ->
                if (collapseBtn.width <= 0 || collapseBtn.height <= 0) {
                    false
                } else {
                    val hRect = Rect()
                    collapseBtn.getHitRect(hRect)
                    hRect.left -= expandPad
                    hRect.top -= expandPad
                    hRect.right += expandRightPad
                    hRect.bottom += expandPad
                    hRect.contains(ev.x.toInt(), ev.y.toInt())
                }
            },
        )
        headerRowRef = header
        panel.addView(header, LinearLayout.LayoutParams(
            dp(ctx, PANEL_DEFAULT_WIDTH_DP),
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))

        // Status text
        val statusTv = TextView(ctx).apply {
            text = "就绪"
            setTextColor(0xDCE5E7EB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        panel.addView(statusTv, LinearLayout.LayoutParams(
            dp(ctx, PANEL_DEFAULT_WIDTH_DP),
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(ctx, 4)
        })
        statusTextView = statusTv

        // Detail / error text
        val detailTv = TextView(ctx).apply {
            visibility = View.GONE
            setTextColor(0xFFD6A0A0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        panel.addView(detailTv, LinearLayout.LayoutParams(
            dp(ctx, PANEL_DEFAULT_WIDTH_DP),
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(ctx, 2)
        })
        detailTextView = detailTv

        // Scrollable AI explanation section (shown when lastExplanation is non-blank)
        val expSection = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(ctx, 6), dp(ctx, 5), dp(ctx, 6), dp(ctx, 5))
            background = GradientDrawable().apply {
                cornerRadius = dpF(ctx, 8)
                setColor(0x28000000)
                setStroke(dp(ctx, 1), 0x1FFFFFFF)
            }
        }

        val expHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val expLabelTv = TextView(ctx).apply {
            text = "解题思路"
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        expHeader.addView(expLabelTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val expZoom = makeMiniIconButton(ctx, "放大") {
            explanationZoomed = !explanationZoomed
            if (explanationZoomed && !explanationExpanded) {
                explanationExpanded = true
                updateExplanationExpandedUi(animate = true)
            }
            updateExplanationSizeUi(animate = true)
        }
        expHeader.addView(expZoom, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginEnd = dp(ctx, 4)
        })

        val expToggle = makeMiniIconButton(ctx, "收起解析") {
            explanationExpanded = !explanationExpanded
            updateExplanationExpandedUi(animate = true)
            clampWindowPosition()
        }
        expHeader.addView(expToggle)
        expSection.addView(expHeader)

        readerPageLoaded = false
        val expWebView = WebView(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isFocusable = false
            isFocusableInTouchMode = false
            isVerticalScrollBarEnabled = true
            isNestedScrollingEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            settings.apply {
                javaScriptEnabled = true
                allowFileAccess = true
                domStorageEnabled = false
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    readerPageLoaded = true
                    val md = pendingMarkdownToRender
                    if (md != null && view != null) {
                        evaluateRenderMarkdown(view, md)
                    }
                }
            }
            loadUrl("file:///android_asset/reader/reader.html")
        }

        expSection.addView(expWebView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(ctx, 170),
        ).apply {
            topMargin = dp(ctx, 4)
        })

        val applyBtn = TextView(ctx).apply {
            text = "一键填入本题"
            gravity = Gravity.CENTER
            visibility = View.GONE
            setTextColor(0xFFEFF6FF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(ctx, 8), dp(ctx, 5), dp(ctx, 8), dp(ctx, 5))
            background = GradientDrawable().apply {
                cornerRadius = dpF(ctx, 8)
                setColor(0x473B82F6)
                setStroke(dp(ctx, 1), 0x7393C5FD)
            }
            setOnClickListener {
                appContext?.let { ExamAutoSolverCoordinator.applyPendingActions(it) }
            }
        }
        expSection.addView(applyBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(ctx, 5)
        })

        panel.addView(expSection, LinearLayout.LayoutParams(
            dp(ctx, PANEL_DEFAULT_WIDTH_DP),
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(ctx, 6)
        })

        explanationSection = expSection
        explanationZoomBtn = expZoom
        explanationToggleBtn = expToggle
        explanationWebView = expWebView
        btnApplyPending = applyBtn

        // Action buttons row: uniform low-key translucent neutral pills
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val singleBtn = makeActionButton(ctx, "单题识别") {
            appContext?.let { ExamAutoSolverCoordinator.startSingle(it) }
        }
        val autoBtn = makeActionButton(ctx, "全自动") {
            appContext?.let { ExamAutoSolverCoordinator.startAuto(it) }
        }
        val stopBtn = makeActionButton(ctx, "停止") {
            ExamAutoSolverCoordinator.stop()
        }

        btnSingle = singleBtn
        btnAuto = autoBtn
        btnStop = stopBtn

        btnRow.addView(singleBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(ctx, 4)
        })
        btnRow.addView(autoBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(ctx, 4)
        })
        btnRow.addView(stopBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f))

        actionBtnRowRef = btnRow
        panel.addView(btnRow, LinearLayout.LayoutParams(
            dp(ctx, PANEL_DEFAULT_WIDTH_DP),
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(ctx, 6)
        })

        expandedPanel = panel

        root.addView(bubble)
        root.addView(panel)
        setExpanded(isExpanded, animate = false)
        renderCloseButton()
        currentThemeSpec?.let { applyOverlayTheme(ctx, it) }
        return root
    }

    private fun setExpanded(expanded: Boolean, animate: Boolean) {
        isExpanded = expanded
        if (expanded) {
            hasUnreadSingleResult = false
            hasUnreadError = false
            updateBubbleIndicator()
        } else {
            resetCloseCountdown()
        }

        val bubble = bubbleView
        val panel = expandedPanel
        if (bubble == null || panel == null) return

        cancelOverlayAnimations(syncVisibility = !animate || isTemporarilyHidden)
        val gen = animGeneration

        if (!animate || isTemporarilyHidden) {
            if (expanded && !isTemporarilyHidden) {
                setOverlaySecureFlag(true)
            }
            bubble.visibility = if (expanded) View.GONE else View.VISIBLE
            panel.visibility = if (expanded) View.VISIBLE else View.GONE
            if (!expanded) {
                setOverlaySecureFlag(false)
            }
            updateBubblePulse()
            clampWindowPosition()
            return
        }

        if (expanded) {
            stopBubblePulse()
            setOverlaySecureFlag(true)
            bubble.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.alpha = 0f
            panel.scaleX = 0.72f
            panel.scaleY = 0.72f
            panel.post {
                if (gen != animGeneration || !isExpanded || isTemporarilyHidden || rootContainer == null) {
                    return@post
                }
                clampWindowPositionImmediate()
                panel.pivotX = 0f
                panel.pivotY = 0f
                panel.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(240L)
                    .setInterpolator(DecelerateInterpolator(1.6f))
                    .withEndAction {
                        if (gen == animGeneration) {
                            clampWindowPositionImmediate()
                        }
                    }
                    .start()
            }
        } else {
            sizeAnimator?.cancel()
            sizeAnimator = null
            expHeightAnimator?.cancel()
            expHeightAnimator = null
            bubble.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.pivotX = 0f
            panel.pivotY = 0f
            panel.animate()
                .alpha(0f)
                .scaleX(0.65f)
                .scaleY(0.65f)
                .setDuration(220L)
                .setInterpolator(AccelerateInterpolator(1.35f))
                .withEndAction {
                    if (gen != animGeneration || isExpanded || rootContainer == null) {
                        return@withEndAction
                    }
                    panel.visibility = View.GONE
                    panel.alpha = 1f
                    panel.scaleX = 1f
                    panel.scaleY = 1f
                    setOverlaySecureFlag(false)

                    val ctx = appContext ?: bubble.context
                    bubble.visibility = View.VISIBLE
                    bubble.alpha = 0f
                    bubble.scaleX = 0.55f
                    bubble.scaleY = 0.55f
                    bubble.pivotX = if (bubble.width > 0) bubble.width / 2f else dpF(ctx, 22)
                    bubble.pivotY = if (bubble.height > 0) bubble.height / 2f else dpF(ctx, 22)
                    clampWindowPositionImmediate()
                    bubble.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(OvershootInterpolator(1.1f))
                        .withEndAction {
                            if (gen == animGeneration) {
                                updateBubblePulse()
                                clampWindowPositionImmediate()
                            }
                        }
                        .start()
                }
                .start()
        }
    }

    private fun setOverlaySecureFlag(secure: Boolean) {
        val lp = layoutParams ?: return
        val wm = windowManager ?: return
        val root = rootContainer ?: return
        val nextFlags = if (secure) {
            lp.flags or WindowManager.LayoutParams.FLAG_SECURE
        } else {
            lp.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
        }
        if (nextFlags != lp.flags) {
            lp.flags = nextFlags
            runCatching { wm.updateViewLayout(root, lp) }
        }
    }

    private fun cancelOverlayAnimations(syncVisibility: Boolean = true) {
        animGeneration++
        sizeAnimator?.cancel()
        sizeAnimator = null
        expHeightAnimator?.cancel()
        expHeightAnimator = null
        bubbleView?.let { b ->
            b.animate().setListener(null).cancel()
            b.scaleX = 1f
            b.scaleY = 1f
            b.alpha = 1f
            if (syncVisibility) {
                b.visibility = if (isExpanded) View.GONE else View.VISIBLE
            }
        }
        expandedPanel?.let { p ->
            p.animate().setListener(null).cancel()
            p.scaleX = 1f
            p.scaleY = 1f
            p.alpha = 1f
            if (syncVisibility) {
                p.visibility = if (isExpanded) View.VISIBLE else View.GONE
            }
        }
        explanationWebView?.let { w ->
            w.animate().setListener(null).cancel()
            w.alpha = 1f
            w.translationY = 0f
            if (syncVisibility) {
                w.visibility = if (explanationExpanded) View.VISIBLE else View.GONE
            }
        }
    }

    private fun updateBubblePulse() {
        // Keep the collapsed bubble steady without blinking/pulsing during thinking or solving.
        stopBubblePulse()
    }

    private fun stopBubblePulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        bubbleDotView?.alpha = 1f
    }

    private fun onCloseButtonTapped() {
        when (closeState) {
            CloseState.IDLE -> {
                closeState = CloseState.COUNTDOWN_2
                renderCloseButton()
                scheduleCloseStep(1_000L) {
                    if (closeState == CloseState.COUNTDOWN_2) {
                        closeState = CloseState.COUNTDOWN_1
                        renderCloseButton()
                        scheduleCloseStep(1_000L) {
                            if (closeState == CloseState.COUNTDOWN_1) {
                                closeState = CloseState.ARMED
                                renderCloseButton()
                                scheduleCloseStep(5_000L) {
                                    resetCloseCountdown()
                                }
                            }
                        }
                    }
                }
            }

            CloseState.COUNTDOWN_2, CloseState.COUNTDOWN_1 -> {
                // Intentionally ignored until the 2s countdown completes.
            }

            CloseState.ARMED -> {
                resetCloseCountdown()
                ExamAutoSolverCoordinator.stop()
                hide()
            }
        }
    }

    private fun scheduleCloseStep(delayMs: Long, action: () -> Unit) {
        closeCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable { action() }
        closeCountdownRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun resetCloseCountdown() {
        closeCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        closeCountdownRunnable = null
        closeState = CloseState.IDLE
        renderCloseButton()
    }

    private fun renderCloseButton() {
        val btn = btnClose ?: return
        val ctx = appContext ?: btn.context
        val bg = btn.background as? GradientDrawable
        when (closeState) {
            CloseState.IDLE -> {
                btn.text = "关闭"
                btn.setTextColor(PILL_TEXT)
                btn.typeface = Typeface.DEFAULT
                bg?.setColor(PILL_BG)
            }

            CloseState.COUNTDOWN_2 -> {
                btn.text = "2s"
                btn.setTextColor(Color.WHITE)
                btn.typeface = Typeface.DEFAULT_BOLD
                bg?.setColor(CLOSE_RED_COLOR)
            }

            CloseState.COUNTDOWN_1 -> {
                btn.text = "1s"
                btn.setTextColor(Color.WHITE)
                btn.typeface = Typeface.DEFAULT_BOLD
                bg?.setColor(CLOSE_RED_COLOR)
            }

            CloseState.ARMED -> {
                btn.text = "确认关闭"
                btn.setTextColor(Color.WHITE)
                btn.typeface = Typeface.DEFAULT_BOLD
                bg?.setColor(CLOSE_RED_COLOR)
            }
        }
        bg?.cornerRadius = dpF(ctx, 8)
    }

    private fun renderState(state: SolverUiState) {
        if (state.running) {
            hasUnreadSingleResult = false
        }
        if (state.errorText.isNotBlank()) {
            if (state.errorText != lastErrorSignature) {
                lastErrorSignature = state.errorText
                hasUnreadError = true
            }
        } else {
            lastErrorSignature = ""
            hasUnreadError = false
        }
        updateBubbleIndicator()
        updateBubblePulse()

        solvedBadgeView?.text = "已答 ${state.solvedCount}"
        statusTextView?.text = state.statusText.ifBlank { "就绪" }

        val detailTv = detailTextView
        if (detailTv != null) {
            when {
                state.errorText.isNotBlank() -> {
                    detailTv.text = state.errorText
                    detailTv.setTextColor(0xFFE5A3A3.toInt())
                    detailTv.visibility = View.VISIBLE
                }
                state.lastSummary.isNotBlank() && state.lastSummary != state.statusText -> {
                    detailTv.text = state.lastSummary
                    detailTv.setTextColor(0xFFA1A7B3.toInt())
                    detailTv.visibility = View.VISIBLE
                }
                else -> {
                    detailTv.visibility = View.GONE
                }
            }
        }

        val exp = state.lastExplanation.trim()
        val showApplyBtn = state.canApplyPendingActions && !state.running
        btnApplyPending?.visibility = if (showApplyBtn) View.VISIBLE else View.GONE

        if (exp.isBlank() && !showApplyBtn) {
            lastSeenExplanation = ""
            pendingMarkdownToRender = ""
            explanationSection?.visibility = View.GONE
        } else {
            val effectiveExp = if (exp.isNotBlank()) exp else state.lastSummary.trim()
            if (effectiveExp != lastSeenExplanation) {
                lastSeenExplanation = effectiveExp
                explanationExpanded = !state.autoMode || state.manualRequired
                pendingMarkdownToRender = effectiveExp
                explanationWebView?.let { wv ->
                    if (readerPageLoaded) {
                        evaluateRenderMarkdown(wv, effectiveExp)
                    }
                }
            }
            explanationSection?.visibility = View.VISIBLE
            updateExplanationExpandedUi(animate = false)
            updateExplanationSizeUi()
        }

        val idle = !state.running
        btnSingle?.apply {
            isEnabled = idle
            alpha = if (idle) 1f else 0.42f
        }
        btnAuto?.apply {
            isEnabled = idle
            alpha = if (idle) 1f else 0.42f
        }
        btnStop?.apply {
            isEnabled = state.running
            alpha = if (state.running) 1f else 0.42f
        }
    }

    private fun evaluateRenderMarkdown(webView: WebView, markdown: String) {
        val jsArg = JSONObject.quote(markdown)
        webView.evaluateJavascript("window.renderMarkdown($jsArg)", null)
    }

    private fun computeTargetExplanationWidth(ctx: Context): Int {
        val dm = ctx.resources.displayMetrics
        return if (explanationZoomed) {
            (dm.widthPixels * 0.88f).toInt().coerceIn(dp(ctx, PANEL_DEFAULT_WIDTH_DP), dp(ctx, 340))
        } else {
            dp(ctx, PANEL_DEFAULT_WIDTH_DP)
        }
    }

    private fun computeTargetExplanationWebHeight(ctx: Context): Int {
        val dm = ctx.resources.displayMetrics
        return if (explanationZoomed) {
            (dm.heightPixels * 0.50f).toInt().coerceAtLeast(dp(ctx, 240))
        } else {
            dp(ctx, 170)
        }
    }

    private fun updateExplanationSizeUi(animate: Boolean = false) {
        val ctx = appContext ?: return
        explanationZoomBtn?.text = if (explanationZoomed) "还原" else "放大"

        val targetWidth = computeTargetExplanationWidth(ctx)
        val targetWebHeight = computeTargetExplanationWebHeight(ctx)

        val widthTargets = listOfNotNull(
            headerRowRef,
            statusTextView,
            detailTextView,
            explanationSection,
            actionBtnRowRef,
        )
        val webView = explanationWebView

        val startWidth = headerRowRef?.layoutParams?.width?.takeIf { it > 0 }
            ?: headerRowRef?.width?.takeIf { it > 0 }
            ?: targetWidth
        val startWebHeight = webView?.layoutParams?.height?.takeIf { it > 0 }
            ?: webView?.height?.takeIf { it > 0 }
            ?: targetWebHeight

        sizeAnimator?.cancel()
        sizeAnimator = null

        if (!animate || isTemporarilyHidden || !isExpanded || (startWidth == targetWidth && startWebHeight == targetWebHeight)) {
            for (v in widthTargets) {
                val lp = v.layoutParams
                if (lp != null && lp.width != targetWidth) {
                    lp.width = targetWidth
                    v.layoutParams = lp
                }
            }
            if (explanationExpanded && webView != null) {
                val lp = webView.layoutParams
                if (lp != null && lp.height != targetWebHeight) {
                    lp.height = targetWebHeight
                    webView.layoutParams = lp
                }
            }
            expandedPanel?.requestLayout()
            clampWindowPosition()
            return
        }

        val gen = animGeneration
        val animateWebHeight = explanationExpanded && webView != null && startWebHeight != targetWebHeight
        sizeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { va ->
                if (gen != animGeneration || rootContainer == null) {
                    va.cancel()
                    return@addUpdateListener
                }
                val f = va.animatedFraction
                val curW = startWidth + ((targetWidth - startWidth) * f).toInt()
                for (v in widthTargets) {
                    val lp = v.layoutParams
                    if (lp != null && lp.width != curW) {
                        lp.width = curW
                        v.layoutParams = lp
                    }
                }
                if (animateWebHeight && webView != null) {
                    val curH = startWebHeight + ((targetWebHeight - startWebHeight) * f).toInt()
                    val lp = webView.layoutParams
                    if (lp != null && lp.height != curH) {
                        lp.height = curH
                        webView.layoutParams = lp
                    }
                }
                expandedPanel?.requestLayout()
                clampWindowPositionImmediate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (gen != animGeneration || rootContainer == null) return
                    for (v in widthTargets) {
                        val lp = v.layoutParams
                        if (lp != null && lp.width != targetWidth) {
                            lp.width = targetWidth
                            v.layoutParams = lp
                        }
                    }
                    if (explanationExpanded && webView != null) {
                        val lp = webView.layoutParams
                        if (lp != null && lp.height != targetWebHeight) {
                            lp.height = targetWebHeight
                            webView.layoutParams = lp
                        }
                    }
                    expandedPanel?.requestLayout()
                    clampWindowPositionImmediate()
                    if (sizeAnimator === animation) sizeAnimator = null
                }
            })
            start()
        }
    }

    private fun updateExplanationExpandedUi(animate: Boolean) {
        explanationToggleBtn?.text = if (explanationExpanded) "收起解析" else "解析 ▾"
        val web = explanationWebView ?: return
        val ctx = appContext ?: web.context
        val targetWebHeight = computeTargetExplanationWebHeight(ctx)
        expHeightAnimator?.cancel()
        expHeightAnimator = null
        web.animate().setListener(null).cancel()

        if (!animate || isTemporarilyHidden || !isExpanded) {
            web.alpha = 1f
            web.translationY = 0f
            web.layoutParams?.let { lp ->
                lp.height = targetWebHeight
                web.layoutParams = lp
            }
            web.visibility = if (explanationExpanded) View.VISIBLE else View.GONE
            return
        }

        val gen = animGeneration
        if (explanationExpanded) {
            val startH = if (web.visibility == View.VISIBLE && web.height > 0) web.height else 0
            web.layoutParams?.let { lp ->
                lp.height = startH
                web.layoutParams = lp
            }
            web.visibility = View.VISIBLE
            web.alpha = 0f
            web.translationY = 0f
            expHeightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220L
                interpolator = DecelerateInterpolator()
                addUpdateListener { va ->
                    if (gen != animGeneration || rootContainer == null) {
                        va.cancel()
                        return@addUpdateListener
                    }
                    val f = va.animatedFraction
                    web.alpha = f
                    web.layoutParams?.let { lp ->
                        lp.height = startH + ((targetWebHeight - startH) * f).toInt()
                        web.layoutParams = lp
                    }
                    web.requestLayout()
                    expandedPanel?.requestLayout()
                    clampWindowPositionImmediate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (gen != animGeneration) return
                        web.alpha = 1f
                        web.layoutParams?.let { lp ->
                            lp.height = targetWebHeight
                            web.layoutParams = lp
                        }
                        expandedPanel?.requestLayout()
                        clampWindowPositionImmediate()
                        if (expHeightAnimator === animation) expHeightAnimator = null
                    }
                })
                start()
            }
        } else {
            val startH = web.height.takeIf { it > 0 } ?: targetWebHeight
            expHeightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 180L
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { va ->
                    if (gen != animGeneration || rootContainer == null) {
                        va.cancel()
                        return@addUpdateListener
                    }
                    val f = va.animatedFraction
                    web.alpha = 1f - f
                    web.layoutParams?.let { lp ->
                        lp.height = (startH * (1f - f)).toInt()
                        web.layoutParams = lp
                    }
                    web.requestLayout()
                    expandedPanel?.requestLayout()
                    clampWindowPositionImmediate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (gen != animGeneration) return
                        if (!explanationExpanded) {
                            web.visibility = View.GONE
                        }
                        web.alpha = 1f
                        web.translationY = 0f
                        web.layoutParams?.let { lp ->
                            lp.height = targetWebHeight
                            web.layoutParams = lp
                        }
                        expandedPanel?.requestLayout()
                        clampWindowPositionImmediate()
                        if (expHeightAnimator === animation) expHeightAnimator = null
                    }
                })
                start()
            }
        }
    }

    private fun makeMiniIconButton(ctx: Context, label: String, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            maxLines = 1
            isSingleLine = true
            setTextColor(PILL_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(dp(ctx, 6), dp(ctx, 2), dp(ctx, 6), dp(ctx, 2))
            background = GradientDrawable().apply {
                cornerRadius = dpF(ctx, 7)
                setColor(PILL_BG)
            }
            setOnClickListener { onClick() }
        }

    private fun makeActionButton(
        ctx: Context,
        label: String,
        onClick: () -> Unit,
    ): TextView = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(PILL_TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(ctx, 4), dp(ctx, 5), dp(ctx, 4), dp(ctx, 5))
        background = GradientDrawable().apply {
            cornerRadius = dpF(ctx, 8)
            setColor(PILL_BG)
        }
        setOnClickListener { onClick() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragBehavior(
        ctx: Context,
        target: View,
        onClick: (() -> Unit)?,
        shouldIgnoreTouch: ((MotionEvent) -> Boolean)? = null,
    ) {
        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
        var startRawX = 0f
        var startRawY = 0f
        var startWinX = 0
        var startWinY = 0
        var dragging = false

        target.setOnTouchListener { _, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            val wm = windowManager ?: return@setOnTouchListener false
            val root = rootContainer ?: return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (shouldIgnoreTouch?.invoke(event) == true) {
                        return@setOnTouchListener false
                    }
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startWinX = lp.x
                    startWinY = lp.y
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startRawX).toInt()
                    val dy = (event.rawY - startRawY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val dm = ctx.resources.displayMetrics
                        val maxX = (dm.widthPixels - root.width.coerceAtLeast(dp(ctx, 36))).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - root.height.coerceAtLeast(dp(ctx, 36))).coerceAtLeast(0)
                        lp.x = (startWinX + dx).coerceIn(0, maxX)
                        lp.y = (startWinY + dy).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(root, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        onClick?.invoke()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun clampWindowPosition() {
        val root = rootContainer ?: return
        root.post { clampWindowPositionImmediate() }
    }

    private fun clampWindowPositionImmediate() {
        val ctx = appContext ?: return
        val lp = layoutParams ?: return
        val wm = windowManager ?: return
        val root = rootContainer ?: return
        val dm = ctx.resources.displayMetrics
        val maxX = (dm.widthPixels - root.width.coerceAtLeast(dp(ctx, 36))).coerceAtLeast(0)
        val maxY = (dm.heightPixels - root.height.coerceAtLeast(dp(ctx, 36))).coerceAtLeast(0)
        val clampedX = lp.x.coerceIn(0, maxX)
        val clampedY = lp.y.coerceIn(0, maxY)
        if (clampedX != lp.x || clampedY != lp.y) {
            lp.x = clampedX
            lp.y = clampedY
            runCatching { wm.updateViewLayout(root, lp) }
        }
    }

    private fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            ctx.resources.displayMetrics,
        ).toInt()

    private fun dpF(ctx: Context, value: Int): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            ctx.resources.displayMetrics,
        )
}
