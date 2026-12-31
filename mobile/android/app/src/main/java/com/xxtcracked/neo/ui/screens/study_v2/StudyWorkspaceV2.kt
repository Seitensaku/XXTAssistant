package com.xxtcracked.neo.ui.screens.study_v2

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.xxtcracked.neo.runtime.PythonBackendManager
import com.xxtcracked.neo.ui.components.AppTab
import com.xxtcracked.neo.ui.components.ChaoxingWebViewSlot
import com.xxtcracked.neo.ui.components.ControlPanelWebViewSlot
import com.xxtcracked.neo.ui.components.FusedLiveConsoleHeader
import com.xxtcracked.neo.ui.components.GeminiAuraBorderOverlay
import com.xxtcracked.neo.ui.components.answeringTouchLockPhase
import com.xxtcracked.neo.ui.components.compactPillLabel
import com.xxtcracked.neo.ui.components.shouldShowGeminiGlow
import com.xxtcracked.neo.ui.theme.NeoMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Study Workspace host.
 *
 * Strictly preserves the single-WebView invariants:
 * 1. ONE persistent ChaoxingWebView stays mounted at all times (View.INVISIBLE while browsing native
 *    V2 Courses/Homeworks/Inbox/CourseDetail or Sign/Settings so playing videos NEVER pause).
 * 2. ONE persistent ControlPanelWebView stays mounted for Sign, Settings, full-screen Onboarding,
 *    and the collapsible bottom AI/Auto-Study console when on a V2 WebPage (章节/作业/考试).
 * 3. Top GeminiAuraBorderOverlay status pill works identically across all views.
 */
@Composable
fun StudyWorkspaceV2Content(
    uiUrl: String,
    m3SkinJs: String,
    activeTab: AppTab,
    studyState: StudyV2StateHolder,
    studyConsoleExpanded: Boolean,
    onStudyConsoleExpandedChange: (Boolean) -> Unit,
    showLiveUpdatePromoPrompt: Boolean,
    onboardingFullscreen: Boolean,
    dialogOverlayOpen: Boolean,
    onRequestLiveUpdatePermission: () -> Unit,
    onExportLogs: () -> Unit,
    onGoToAccountSettings: () -> Unit = {},
    onJumpToSignAndDetect: () -> Unit = {},
    signDetectRequestSeq: Int = 0,
    onReturnToTask: (() -> Unit)?,
    onGhostPillBoundsChanged: (Rect?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isStudy = activeTab == AppTab.STUDY
    // Derive WebPage vs Native boolean so Home <-> CourseDetail route changes NEVER recompose
    // StudyWorkspaceV2Content or either persistent WebView slot!
    val isRouteWebPage by remember(studyState) {
        derivedStateOf { studyState.route is StudyV2Route.WebPage }
    }
    val isV2NativeOverlay = isStudy && !onboardingFullscreen && !isRouteWebPage
    val isV2WebViewMode = isStudy && !onboardingFullscreen && isRouteWebPage
    val density = LocalDensity.current

    // Trigger initial course load once the backend is ready (uses local cache if refreshed < 30min ago)
    LaunchedEffect(uiUrl) {
        if (uiUrl.isNotBlank() && !studyState.coursesLoading) {
            studyState.ensureCoursesLoadedOnStartup()
        }
    }

    val consoleProgress = remember {
        Animatable(if (isV2WebViewMode && studyConsoleExpanded) 1f else 0f)
    }
    var isDraggingConsole by remember { mutableStateOf(false) }
    val motionScope = rememberCoroutineScope()
    val scrimInteractionSource = remember { MutableInteractionSource() }

    LaunchedEffect(isV2WebViewMode, studyConsoleExpanded) {
        if (!isDraggingConsole) {
            consoleProgress.animateTo(
                targetValue = if (isV2WebViewMode && studyConsoleExpanded) 1f else 0f,
                animationSpec = NeoMotion.defaultSpatialSpring(),
            )
        }
    }

    // Track whether this recomposition is a top-level tab switch (STUDY <-> SIGN <-> SETTINGS)
    // vs an in-study WebPage reveal (Home/CourseDetail <-> WebPage) so we choose the exact M3 pattern.
    var previousTab by remember { mutableStateOf(activeTab) }
    val switchingMainTab = previousTab != activeTab
    SideEffect { previousTab = activeTab }

    // Staggered deferred WebView mounting: keep cold start completely free of Chromium
    // WebViewFactory initialization (~330ms main-thread stall), while mounting instantly on
    // demand if the user opens WebPage / Sign / Settings / Onboarding / AccountSwitch, and
    // preserving single-WebView invariants once mounted (never unmounted after mount).
    var chaoxingWebViewMounted by remember { mutableStateOf(false) }
    var controlPanelWebViewMounted by remember { mutableStateOf(false) }
    val needChaoxingNow = isV2WebViewMode ||
        studyState.pendingNavigationTitle != null ||
        studyState.accountSwitching ||
        !studyState.loggedIn
    val needControlPanelNow = !isStudy || onboardingFullscreen || isV2WebViewMode
    if (needChaoxingNow && !chaoxingWebViewMounted) {
        chaoxingWebViewMounted = true
    }
    if (needControlPanelNow && !controlPanelWebViewMounted) {
        controlPanelWebViewMounted = true
    }
    LaunchedEffect(Unit) {
        if (!chaoxingWebViewMounted) {
            delay(5000L)
            chaoxingWebViewMounted = true
        }
    }
    LaunchedEffect(uiUrl) {
        if (uiUrl.isNotBlank() && !controlPanelWebViewMounted) {
            delay(6500L)
            controlPanelWebViewMounted = true
        }
    }

    // Flicker-free single-WebView tab coordination:
    // - ControlPanelWebView stays at fillMaxSize(), alpha = 1f, scale = 1f for STUDY(Native) / SIGN / SETTINGS
    //   so Android WebView NEVER resizes or flickers its GPU surface on top-level tab switches.
    // - Native Study V2 sits ABOVE ControlPanelWebView:
    //   * STUDY(Native) -> SIGN/SETTINGS: holds opaque until WebView finishes DOM switch (~36ms, capped 120ms),
    //     then cleanly fades out over the already-painted destination.
    //   * SIGN/SETTINGS -> STUDY(Native): keeps ControlPanelWebView visible underneath while Native V2 fades in
    //     on top, then parks ControlPanelWebView offscreen after fade completes.
    val isFullPanel = !isStudy || onboardingFullscreen
    var lastPanelWebTab by remember { mutableStateOf(activeTab.webTab) }
    val targetWebTab = when {
        isV2WebViewMode -> "console"
        !isStudy -> activeTab.webTab
        else -> lastPanelWebTab
    }
    lastPanelWebTab = targetWebTab
    var renderedWebTab by remember { mutableStateOf(targetWebTab) }
    var lastVisibleNativeState by remember { mutableStateOf(isV2NativeOverlay) }
    if (isV2NativeOverlay) {
        lastVisibleNativeState = true
    } else if (isV2WebViewMode || onboardingFullscreen) {
        lastVisibleNativeState = false
    }
    val waitingForWebTab = !isStudy && !onboardingFullscreen && lastVisibleNativeState && renderedWebTab != targetWebTab
    if (!isStudy && !onboardingFullscreen && renderedWebTab == targetWebTab && lastVisibleNativeState) {
        SideEffect { lastVisibleNativeState = false }
    }
    val showNativeOverlay = isV2NativeOverlay || waitingForWebTab

    // Safety cap so switching STUDY -> SIGN/SETTINGS never stalls if WebView JS callback is delayed
    LaunchedEffect(targetWebTab, isFullPanel) {
        if (isFullPanel && renderedWebTab != targetWebTab) {
            delay(120L)
            renderedWebTab = targetWebTab
        }
    }

    // Park ControlPanelWebView offscreen ONLY after Native V2 finishes fading in over SIGN/SETTINGS
    var parkControlPanelOffscreen by remember { mutableStateOf(!isFullPanel) }
    LaunchedEffect(isFullPanel, onboardingFullscreen, showNativeOverlay, parkControlPanelOffscreen, uiUrl) {
        com.xxtcracked.neo.runtime.DebugLogExporter.recordAppEvent(
            "WorkspaceV2",
            "state isStudy=$isStudy onboarding=$onboardingFullscreen isFullPanel=$isFullPanel parkOff=$parkControlPanelOffscreen showNative=$showNativeOverlay uiUrl=$uiUrl",
        )
    }
    LaunchedEffect(isFullPanel, isV2WebViewMode) {
        if (isFullPanel) {
            parkControlPanelOffscreen = false
        } else if (isV2WebViewMode) {
            parkControlPanelOffscreen = true
        } else {
            delay(210L)
            parkControlPanelOffscreen = true
        }
    }

    val panelSurfaceColor = MaterialTheme.colorScheme.surfaceContainerLow

    // Touch lock on ChaoxingWebView while AI is actively collecting questions or filling answers
    // (homework / exam / chapter quiz). Leaves top bar, bottom bar, and console Stop button fully clickable.
    //
    // High-frequency live telemetry is kept as a State object and is never read directly in this
    // scope. Only the derived values below (and the isolated console header / sign banner) observe
    // it, so the per-second countdown / progress ticks cannot recompose this host and interrupt
    // the Home <-> CourseDetail shared-axis transition or the persistent WebView layers.
    val liveState = PythonBackendManager.liveState.collectAsState()
    val hasActiveTaskConsoleReserve by remember {
        derivedStateOf { liveState.value.running || liveState.value.needsAttention }
    }
    // Only the (rarely changing) lock phase is observed, not every telemetry update.
    val answeringLockPhase by remember(isV2WebViewMode) {
        derivedStateOf { if (isV2WebViewMode) liveState.value.answeringTouchLockPhase() else null }
    }
    val latestAnsweringLockPhase by rememberUpdatedState(answeringLockPhase)
    var lockToastMessage by remember { mutableStateOf<String?>(null) }
    var lockToastSeq by remember { mutableStateOf(0) }
    var lastLockToastAtMs by remember { mutableLongStateOf(0L) }
    var consoleHeaderHeightPx by remember { mutableIntStateOf(0) }

    val triggerAnsweringLockToast: () -> Unit = {
        val phase = latestAnsweringLockPhase
        if (phase != null) {
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastLockToastAtMs >= 260L || lockToastMessage == null) {
                lastLockToastAtMs = nowMs
                lockToastMessage = phase.promptText
                lockToastSeq++
            }
        }
    }

    LaunchedEffect(lockToastSeq) {
        if (lockToastSeq > 0) {
            delay(2600L)
            lockToastMessage = null
        }
    }

    LaunchedEffect(answeringLockPhase) {
        val lockPhase = answeringLockPhase
        if (lockPhase == null) {
            lockToastMessage = null
        } else if (lockToastMessage != null) {
            lockToastMessage = lockPhase.promptText
        }
    }

    // WebPage (考试/作业/章节) Predictive Back + Nonlinear Upward Card Collapse state:
    // - Pre-commit drag (console collapsed): shrinks WebPage to ~87% with 24dp rounded corners peeking Native underneath.
    // - Post-commit (BOTH drag release & TopAppBar ←):
    //   * When opened from a chapter/homework/exam/task card: nonlinear upward collapse folding back onto that card with smooth fade.
    //   * When no source card exists: Android native Material 3 scale-down + rounded-corner fade fallback.
    val webBackProgress = remember { Animatable(0f) }
    val webBackEdge = remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val webExitProgress = remember { Animatable(1f) }
    var webExiting by remember { mutableStateOf(false) }
    var webExitAnimSeq by remember { mutableIntStateOf(0) }
    var webCollapseRectPair by remember { mutableStateOf<Pair<Rect, Rect>?>(null) }
    val webCollapseFromCornerPx = remember { mutableFloatStateOf(0f) }
    val webCollapseFromScale = remember { mutableFloatStateOf(1f) }
    val webCollapseFromShiftX = remember { mutableFloatStateOf(0f) }
    val webCollapseFromScrimAlpha = remember { mutableFloatStateOf(0f) }
    var workspaceWindowRect by remember { mutableStateOf<Rect?>(null) }
    val collapsedCardReserve = if (hasActiveTaskConsoleReserve) 104.dp else 76.dp
    val collapsedCardReservePx = with(density) { collapsedCardReserve.toPx() }
    val maxWebPredictiveShiftPx = with(density) { 28.dp.toPx() }
    val webBackCornerRadiusPx = with(density) { 24.dp.toPx() }
    val webCardCornerRadiusPx = with(density) { 20.dp.toPx() }
    val webConsoleSlideDownPx = with(density) { 120.dp.toPx() }
    // Nearly-linear velocity through the main travel (start slope = 1.0) with a gentle,
    // cushioned deceleration tail so the landing never feels abrupt or robotic.
    val webExitCurveSpec = remember {
        tween<Float>(
            durationMillis = 300,
            easing = CubicBezierEasing(0.20f, 0.20f, 0.45f, 1.0f),
        )
    }

    val canPredictiveBackWeb = isV2WebViewMode &&
        !studyConsoleExpanded &&
        !dialogOverlayOpen &&
        !onboardingFullscreen &&
        !webExiting
    PredictiveBackHandler(enabled = canPredictiveBackWeb) { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                webBackEdge.intValue = backEvent.swipeEdge
                webBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
            }
            studyState.navigateBack()
        } catch (_: CancellationException) {
            motionScope.launch {
                webBackProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 480f),
                )
            }
        }
    }

    // Synchronous exit arming on the exact frame isV2WebViewMode flips true -> false:
    // prevents the 1-frame gap where ChaoxingWebView previously flipped INVISIBLE and Native popped
    // to zIndex=3f before LaunchedEffect had a chance to set webExiting = true!
    var wasInWebViewMode by remember { mutableStateOf(isV2WebViewMode) }
    val leavingWebNow = wasInWebViewMode &&
        !isV2WebViewMode &&
        activeTab == AppTab.STUDY &&
        !onboardingFullscreen
    if (leavingWebNow) {
        wasInWebViewMode = false
        val rootWin = workspaceWindowRect
        val rootW = rootWin?.width ?: 0f
        val rootH = rootWin?.height ?: 0f
        val effectiveWebH = (rootH - collapsedCardReservePx).coerceAtLeast(1f)
        val pAtRelease = webBackProgress.value
        val fromRect: Rect
        if (pAtRelease > 0.001f && rootW > 1f && rootH > 1f) {
            val easedP = 1f - (1f - pAtRelease) * (1f - pAtRelease)
            val s = lerp(1f, 0.87f, easedP)
            val dir = if (webBackEdge.intValue == BackEventCompat.EDGE_LEFT) 1f else -1f
            val shiftX = dir * maxWebPredictiveShiftPx * easedP
            val sw = rootW * s
            val left = (rootW - sw) * 0.5f + shiftX
            val top = (rootH - rootH * s) * 0.5f
            val visibleWebH = effectiveWebH * s
            fromRect = Rect(left, top, left + sw, top + visibleWebH)
            webCollapseFromCornerPx.floatValue = webBackCornerRadiusPx
            webCollapseFromScale.floatValue = s
            webCollapseFromShiftX.floatValue = shiftX
            webCollapseFromScrimAlpha.floatValue = 0.28f * (1f - 0.50f * easedP)
        } else {
            fromRect = Rect(0f, 0f, rootW.coerceAtLeast(1f), effectiveWebH)
            webCollapseFromCornerPx.floatValue = 0f
            webCollapseFromScale.floatValue = 1f
            webCollapseFromShiftX.floatValue = 0f
            webCollapseFromScrimAlpha.floatValue = 0.26f
        }
        val srcWin = studyState.lastWebSourceRectInWindow
        val toLocalRect = if (rootWin != null && srcWin != null && rootW > 1f && rootH > 1f) {
            val local = Rect(
                left = (srcWin.left - rootWin.left).coerceIn(0f, rootW),
                top = (srcWin.top - rootWin.top).coerceIn(0f, rootH),
                right = (srcWin.right - rootWin.left).coerceIn(0f, rootW),
                bottom = (srcWin.bottom - rootWin.top).coerceIn(0f, rootH),
            )
            local.takeIf { it.width > 40f && it.height > 20f }
        } else {
            null
        }
        webCollapseRectPair = toLocalRect?.let { it to fromRect }
        webExiting = true
        webExitAnimSeq++
    } else if (isV2WebViewMode != wasInWebViewMode) {
        wasInWebViewMode = isV2WebViewMode
        webExiting = false
        webCollapseRectPair = null
    }

    LaunchedEffect(isV2WebViewMode) {
        if (isV2WebViewMode) {
            webBackProgress.snapTo(0f)
            webExitProgress.snapTo(1f)
        } else if (!webExiting) {
            webBackProgress.snapTo(0f)
        }
    }

    LaunchedEffect(webExitAnimSeq) {
        if (webExitAnimSeq <= 0 || !webExiting) return@LaunchedEffect
        webExitProgress.snapTo(1f)
        webExitProgress.animateTo(
            targetValue = 0f,
            animationSpec = webExitCurveSpec,
        )
        webExiting = false
        webCollapseRectPair = null
        webBackProgress.snapTo(0f)
        webExitProgress.snapTo(1f)
        studyState.lastWebSourceRectInWindow = null
    }

    val showNativeForWebPeek by remember(isV2WebViewMode) {
        derivedStateOf { webExiting || (isV2WebViewMode && webBackProgress.value > 0.001f) }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .clipToBounds()
            .onGloballyPositioned { workspaceWindowRect = it.boundsInWindow() },
    ) {
        val totalHeight = maxHeight
        val expandedStudyWebHeight = (totalHeight * 0.62f).coerceIn(220.dp, 560.dp)
        val collapsedOffsetPx = with(density) { (expandedStudyWebHeight + 1.dp).toPx() }
        val hideCompletelyOffsetPx = with(density) { (totalHeight + 240.dp).toPx() }

        val showWebScrim by remember {
            derivedStateOf { consoleProgress.value > 0.001f }
        }
        val expandFractionProvider = remember(consoleProgress) {
            { consoleProgress.value }
        }

        val settleConsoleDrag: (Float) -> Unit = { velocityY ->
            isDraggingConsole = false
            val shouldExpand = when {
                velocityY > 650f -> false
                velocityY < -650f -> true
                else -> consoleProgress.value >= 0.45f
            }
            onStudyConsoleExpandedChange(shouldExpand)
            motionScope.launch(start = CoroutineStart.UNDISPATCHED) {
                consoleProgress.animateTo(
                    targetValue = if (shouldExpand) 1f else 0f,
                    animationSpec = NeoMotion.defaultSpatialSpring(),
                )
            }
        }

        // Layer 1: Persistent ChaoxingWebView (INVISIBLE on Native V2 / Sign / Settings / Onboarding so video keeps playing!)
        // Always keeps a single graphicsLayer so console drag/expand AND WebPage predictive back / collapse
        // run purely in the GPU draw phase (0 recompositions).
        val webTopCornerMaxPx = with(density) { 24.dp.toPx() }
        val webTopCornerRadiusProvider = remember(isV2WebViewMode, consoleProgress, webTopCornerMaxPx) {
            {
                if (isV2WebViewMode && !webExiting && webBackProgress.value <= 0.001f) {
                    val p = consoleProgress.value.coerceIn(0f, 1f)
                    webTopCornerMaxPx * p
                } else {
                    0f
                }
            }
        }
        val webAllCornersRadiusProvider = remember(
            isV2WebViewMode,
            webBackProgress,
            webExitProgress,
            webBackCornerRadiusPx,
            webCardCornerRadiusPx,
        ) {
            {
                if (webExiting) {
                    val t = webExitProgress.value.coerceIn(0f, 1f)
                    val u = 1f - t
                    val cornerU = (u * 1.55f).coerceIn(0f, 1f)
                    val pair = webCollapseRectPair
                    if (pair != null) {
                        val (toRect, fromRect) = pair
                        val rootW = workspaceWindowRect?.width?.takeIf { it > 1f } ?: 1f
                        val curW = lerp(fromRect.width, toRect.width, u).coerceAtLeast(1f)
                        val s = (curW / rootW).coerceAtLeast(0.15f)
                        lerp(webCollapseFromCornerPx.floatValue, webCardCornerRadiusPx, cornerU) / s
                    } else {
                        // Android native M3 fallback: rounded corners smoothly appear as page scales down
                        lerp(webCollapseFromCornerPx.floatValue, webBackCornerRadiusPx, cornerU)
                    }
                } else if (isV2WebViewMode && webBackProgress.value > 0.001f) {
                    val p = webBackProgress.value.coerceIn(0f, 1f)
                    val easedP = 1f - (1f - p) * (1f - p)
                    webBackCornerRadiusPx * (easedP * 1.4f).coerceIn(0f, 1f)
                } else {
                    0f
                }
            }
        }
        val webCustomBottomPxProvider = remember(webExitProgress) {
            {
                if (webExiting) {
                    val pair = webCollapseRectPair
                    if (pair != null) {
                        val (toRect, fromRect) = pair
                        val t = webExitProgress.value.coerceIn(0f, 1f)
                        val u = 1f - t
                        val rootW = workspaceWindowRect?.width?.takeIf { it > 1f } ?: 1f
                        val curTop = lerp(fromRect.top, toRect.top, u)
                        val curBottom = lerp(fromRect.bottom, toRect.bottom, u)
                        val curW = lerp(fromRect.width, toRect.width, u).coerceAtLeast(1f)
                        val s = (curW / rootW).coerceAtLeast(0.15f)
                        ((curBottom - curTop) / s).roundToInt().coerceAtLeast(1)
                    } else {
                        -1
                    }
                } else {
                    -1
                }
            }
        }

        // Depth dim scrim over peeking Native layer (zIndex=0.5f) during WebPage predictive back / collapse
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(0.5f)
                .drawBehind {
                    if (webExiting) {
                        val t = webExitProgress.value.coerceIn(0f, 1f)
                        val scrimAlpha = (webCollapseFromScrimAlpha.floatValue * t).coerceIn(0f, 1f)
                        if (scrimAlpha > 0.001f) {
                            drawRect(color = Color.Black, alpha = scrimAlpha)
                        }
                    } else if (isV2WebViewMode) {
                        val p = webBackProgress.value
                        if (p > 0.001f) {
                            val easedP = 1f - (1f - p) * (1f - p)
                            val scrimAlpha = (0.28f * (1f - 0.50f * easedP)).coerceIn(0f, 1f)
                            if (scrimAlpha > 0.001f) {
                                drawRect(color = Color.Black, alpha = scrimAlpha)
                            }
                        }
                    }
                },
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(1f)
                .background(if (isV2WebViewMode && !showNativeForWebPeek) Color.Black else Color.Transparent),
        ) {
            val webContainerModifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (webExiting) {
                        val t = webExitProgress.value.coerceIn(0f, 1f)
                        val u = 1f - t
                        val pair = webCollapseRectPair
                        if (pair != null && size.width > 1f) {
                            // Hide ChaoxingWebView strictly at u >= 0.52f WHILE the uniform target-card
                            // color mask is at 100% opaque plateau (u in 0.50..0.58) -> zero white bleed-through!
                            val (toRect, fromRect) = pair
                            val curLeft = lerp(fromRect.left, toRect.left, u)
                            val curTop = lerp(fromRect.top, toRect.top, u)
                            val curW = lerp(fromRect.width, toRect.width, u).coerceAtLeast(1f)
                            val s = (curW / size.width).coerceAtLeast(0.15f)
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = s
                            scaleY = s
                            translationX = curLeft
                            translationY = curTop
                            alpha = if (u < 0.52f) 1f else 0f
                        } else {
                            // Android native M3 fallback: uniform mask washes to 100% before hiding WebView
                            val s = lerp(webCollapseFromScale.floatValue, 0.86f, u)
                            transformOrigin = TransformOrigin.Center
                            scaleX = s
                            scaleY = s
                            translationX = lerp(webCollapseFromShiftX.floatValue, 0f, u)
                            translationY = 0f
                            alpha = if (u < 0.52f) 1f else 0f
                        }
                    } else if (isV2WebViewMode && webBackProgress.value > 0.001f && size.width > 1f && size.height > 1f) {
                        val p = webBackProgress.value.coerceIn(0f, 1f)
                        val easedP = 1f - (1f - p) * (1f - p)
                        val s = lerp(1f, 0.87f, easedP)
                        val dir = if (webBackEdge.intValue == BackEventCompat.EDGE_LEFT) 1f else -1f
                        val shiftX = dir * maxWebPredictiveShiftPx * easedP
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = s
                        scaleY = s
                        translationX = (size.width * (1f - s)) * 0.5f + shiftX
                        translationY = (size.height * (1f - s)) * 0.5f
                        alpha = 1f
                    } else {
                        val p = if (isV2WebViewMode) consoleProgress.value else 0f
                        val s = lerp(1f, 0.92f, p)
                        transformOrigin = TransformOrigin.Center
                        scaleX = s
                        scaleY = s
                        translationX = 0f
                        translationY = 0f
                        alpha = 1f
                    }
                }
            Box(modifier = webContainerModifier) {
                if (chaoxingWebViewMounted) {
                    ChaoxingWebViewSlot(
                        visible = isV2WebViewMode || webExiting,
                        touchLocked = answeringLockPhase != null,
                        onLockedTouch = triggerAnsweringLockToast,
                        topCornerRadiusPxProvider = webTopCornerRadiusProvider,
                        allCornersRadiusPxProvider = webAllCornersRadiusProvider,
                        customBottomPxProvider = webCustomBottomPxProvider,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = if (isV2WebViewMode || webExiting) collapsedCardReserve else 0.dp),
                    )
                }

                // Layer 1.5: Transparent touch shield over the answering WebView during AI collecting / filling
                // so taps, drags, and pinch-zooms never reach the exam/homework/chapter-quiz DOM.
                if (isV2WebViewMode && answeringLockPhase != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = collapsedCardReserve)
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val hasNewPress = event.changes.any { it.pressed && !it.previousPressed }
                                        if (hasNewPress) {
                                            triggerAnsweringLockToast()
                                        }
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            },
                    )
                }
            }
        }

        // Uniform target-card color mask over collapsing ChaoxingWebView (zIndex=1.2f):
        // Smoothly tints the collapsing white webpage into the exact target card/button color
        // (surfaceContainerLow) over u in 0..0.58, then dissolves seamlessly into the target card
        // over u in 0.58..1.0 — zero white flash!
        val webTargetCardColor = MaterialTheme.colorScheme.surfaceContainerLow
        val webTargetBorderColor = MaterialTheme.colorScheme.outlineVariant
        val webCardBorderWidthPx = with(density) { 0.5.dp.toPx() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(1.2f)
                .drawBehind {
                    if (!webExiting || size.width <= 1f || size.height <= 1f) return@drawBehind
                    val t = webExitProgress.value.coerceIn(0f, 1f)
                    val u = 1f - t
                    val cornerU = (u * 1.55f).coerceIn(0f, 1f)
                    val maskAlpha = when {
                        u < 0.50f -> (u / 0.50f).coerceIn(0f, 1f)
                        u <= 0.58f -> 1f
                        else -> ((1f - u) / 0.42f).coerceIn(0f, 1f)
                    }
                    if (maskAlpha <= 0.001f) return@drawBehind
                    val pair = webCollapseRectPair
                    if (pair != null) {
                        val (toRect, fromRect) = pair
                        val curLeft = lerp(fromRect.left, toRect.left, u)
                        val curTop = lerp(fromRect.top, toRect.top, u)
                        val curRight = lerp(fromRect.right, toRect.right, u)
                        val curBottom = lerp(fromRect.bottom, toRect.bottom, u)
                        val curW = (curRight - curLeft).coerceAtLeast(1f)
                        val curH = (curBottom - curTop).coerceAtLeast(1f)
                        val curCorner = lerp(webCollapseFromCornerPx.floatValue, webCardCornerRadiusPx, cornerU)
                        drawRoundRect(
                            color = webTargetCardColor.copy(alpha = maskAlpha),
                            topLeft = Offset(curLeft, curTop),
                            size = Size(curW, curH),
                            cornerRadius = CornerRadius(curCorner, curCorner),
                        )
                        val halfStroke = webCardBorderWidthPx * 0.5f
                        drawRoundRect(
                            color = webTargetBorderColor.copy(alpha = 0.45f * maskAlpha),
                            topLeft = Offset(curLeft + halfStroke, curTop + halfStroke),
                            size = Size((curW - webCardBorderWidthPx).coerceAtLeast(1f), (curH - webCardBorderWidthPx).coerceAtLeast(1f)),
                            cornerRadius = CornerRadius((curCorner - halfStroke).coerceAtLeast(0f), (curCorner - halfStroke).coerceAtLeast(0f)),
                            style = Stroke(width = webCardBorderWidthPx),
                        )
                    } else {
                        val s = lerp(webCollapseFromScale.floatValue, 0.86f, u)
                        val shiftX = lerp(webCollapseFromShiftX.floatValue, 0f, u)
                        val curW = size.width * s
                        val curH = (size.height - collapsedCardReservePx).coerceAtLeast(1f) * s
                        val curLeft = (size.width - curW) * 0.5f + shiftX
                        val curTop = (size.height - size.height * s) * 0.5f
                        val curCorner = lerp(webCollapseFromCornerPx.floatValue, webBackCornerRadiusPx, cornerU)
                        drawRoundRect(
                            color = webTargetCardColor.copy(alpha = maskAlpha),
                            topLeft = Offset(curLeft, curTop),
                            size = Size(curW, curH),
                            cornerRadius = CornerRadius(curCorner, curCorner),
                        )
                    }
                },
        )

        // Web dim scrim between the WebView layer and the console sheet (draw-phase alpha -> 0 recompositions per frame).
        if (isV2WebViewMode && showWebScrim) {
            val dismissOnTap = studyConsoleExpanded &&
                answeringLockPhase == null &&
                !dialogOverlayOpen
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1.5f)
                    .drawBehind {
                        val p = consoleProgress.value
                        if (p > 0.001f) {
                            drawRect(color = Color.Black, alpha = 0.34f * p)
                        }
                    }
                    .then(
                        if (dismissOnTap) {
                            Modifier.clickable(
                                interactionSource = scrimInteractionSource,
                                indication = null,
                            ) {
                                onStudyConsoleExpandedChange(false)
                            }
                        } else {
                            Modifier
                        },
                    ),
            )
        }

        // Layer 2: Single persistent ControlPanelWebView (NEVER applies alpha/scale to hardware WebView -> zero flicker!)
        // - Sign / Settings / Onboarding: full-screen at alpha=1f (WebView CSS handles clean M3 opacity fade for Sign <-> Settings)
        // - Native Study V2: kept pre-sized at fillMaxSize() (stays underneath during fade-in, parked offscreen once covered)
        // - V2 WebPage mode (章节/作业/考试): collapsible 120fps bottom AI/刷课 console above ChaoxingWebView
        val showControlPanelAtOrigin = isFullPanel || !parkControlPanelOffscreen
        val panelModifier = when {
            isV2WebViewMode -> Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .zIndex(2f)
                .graphicsLayer {
                    val bp = webBackProgress.value
                    val backSlideDown = if (bp > 0.001f) {
                        val easedP = 1f - (1f - bp) * (1f - bp)
                        webConsoleSlideDownPx * easedP
                    } else {
                        0f
                    }
                    translationY = (1f - consoleProgress.value) * collapsedOffsetPx + backSlideDown
                }
            else -> Modifier
                .fillMaxSize()
                .zIndex(2f)
                .graphicsLayer {
                    translationY = if (showControlPanelAtOrigin) 0f else hideCompletelyOffsetPx
                }
        }

        Surface(
            color = panelSurfaceColor,
            shape = if (isV2WebViewMode) RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp) else RoundedCornerShape(0.dp),
            tonalElevation = if (isV2WebViewMode) 3.dp else 0.dp,
            shadowElevation = if (isV2WebViewMode) 10.dp else 0.dp,
            modifier = panelModifier,
        ) {
            Box(modifier = if (isV2WebViewMode) Modifier.fillMaxWidth() else Modifier.fillMaxSize()) {
                Column(
                    modifier = if (isV2WebViewMode) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
                ) {
                    if (isV2WebViewMode) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onSizeChanged { consoleHeaderHeightPx = it.height },
                        ) {
                            LiveConsoleHeaderHost(
                                expanded = studyConsoleExpanded,
                                showLiveUpdatePromoPrompt = showLiveUpdatePromoPrompt,
                                onToggleExpand = { onStudyConsoleExpandedChange(!studyConsoleExpanded) },
                                onExpand = { onStudyConsoleExpandedChange(true) },
                                onCollapse = { onStudyConsoleExpandedChange(false) },
                                onTogglePauseTask = { PythonBackendManager.togglePauseCurrentTask() },
                                onStopTask = { PythonBackendManager.stopCurrentTask() },
                                onRequestLiveUpdatePermission = onRequestLiveUpdatePermission,
                                onDragStart = {
                                    isDraggingConsole = true
                                    motionScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        consoleProgress.stop()
                                    }
                                },
                                onDragDelta = { dragAmount ->
                                    val deltaFraction = -dragAmount / collapsedOffsetPx.coerceAtLeast(1f)
                                    motionScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        consoleProgress.snapTo(
                                            (consoleProgress.value + deltaFraction).coerceIn(0f, 1f),
                                        )
                                    }
                                },
                                onDragEnd = { velocityY ->
                                    settleConsoleDrag(velocityY)
                                },
                                onDragCancel = {
                                    settleConsoleDrag(0f)
                                },
                                expandFractionProvider = expandFractionProvider,
                            )
                        }
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }

                    val webSlotInteractive = isFullPanel || (isV2WebViewMode && studyConsoleExpanded)
                    val webSlotModifier = if (isV2WebViewMode) {
                        Modifier
                            .fillMaxWidth()
                            .height(expandedStudyWebHeight)
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    }

                    if (controlPanelWebViewMounted) {
                        ControlPanelWebViewSlot(
                            uiUrl = uiUrl,
                            m3SkinJs = m3SkinJs,
                            targetWebTab = targetWebTab,
                            interactive = webSlotInteractive,
                            dialogOverlayOpen = dialogOverlayOpen,
                            backgroundColorArgb = panelSurfaceColor.toArgb(),
                            signDetectRequestSeq = signDetectRequestSeq,
                            onExportLogs = onExportLogs,
                            onTabReady = { readyTab -> renderedWebTab = readyTab },
                            modifier = webSlotModifier,
                        )
                    } else {
                        Spacer(modifier = webSlotModifier)
                    }
                }
            }
        }

        // Layer 3: Native Compose Study V2 screens:
        // - Normally sits ABOVE ControlPanelWebView (zIndex=3f) for clean Sign/Settings tab switches.
        // - Stays mounted (hidden at alpha=0f behind ChaoxingWebView at zIndex=0.2f) while browsing a
        //   WebPage so CourseDetail's tab & scroll position are 100% preserved! The instant the user
        //   starts a WebPage Predictive Back drag or taps ← (showNativeForWebPeek), alpha flips to 1f
        //   on Frame 1 so the exact source card peeks underneath and catches the collapsing WebView!
        val keepNativeMounted = showNativeOverlay || isV2WebViewMode || showNativeForWebPeek
        AnimatedVisibility(
            visible = keepNativeMounted,
            enter = if (showNativeForWebPeek || isV2WebViewMode) {
                EnterTransition.None
            } else if (switchingMainTab) {
                fadeIn(tween(180, easing = NeoMotion.EmphasizedDecelerate))
            } else {
                NeoMotion.overlayRevealEnter
            },
            exit = fadeOut(tween(170, easing = NeoMotion.StandardEasing)),
            label = "studyV2NativeLayerVisibility",
            modifier = Modifier
                .fillMaxSize()
                .zIndex(if (showNativeForWebPeek || isV2WebViewMode) 0.2f else 3f),
        ) {
            val nativeHiddenBehindWeb = isV2WebViewMode && !showNativeForWebPeek
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (nativeHiddenBehindWeb) 0f else 1f
                    }
                    // Consume any stray touches only when Native is actually foregrounded
                    .then(if (!nativeHiddenBehindWeb && !showNativeForWebPeek) Modifier.pointerInput(Unit) {} else Modifier),
            ) {
                NativeStudyRouteHost(
                    studyState = studyState,
                    predictiveBackEnabled = showNativeOverlay && !isV2WebViewMode && !showNativeForWebPeek && !dialogOverlayOpen && !onboardingFullscreen,
                    onGoToAccountSettings = onGoToAccountSettings,
                    onJumpToSignAndDetect = onJumpToSignAndDetect,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Layer 4: Floating sign-success banner only (task status pill now stays at TopAppBar height
        // in XxtCrackedScreen: right-aligned on task page, horizontally centered when away from task page).
        SignSuccessBannerOverlay(
            onboardingFullscreen = onboardingFullscreen,
            modifier = Modifier
                .fillMaxSize()
                .zIndex(4f),
        )

        // The touch-lock prompt belongs to the WebView and must leave with it.
        if (!isV2WebViewMode) return@BoxWithConstraints
        val effectiveConsoleHeaderDp = if (consoleHeaderHeightPx > 0) {
            with(density) { consoleHeaderHeightPx.toDp() }
        } else {
            collapsedCardReserve
        }
        val promptBottomOffset = if (studyConsoleExpanded) {
            12.dp
        } else {
            maxOf(collapsedCardReserve, effectiveConsoleHeaderDp) + 10.dp
        }
        AnimatedVisibility(
            visible = lockToastMessage != null,
            enter = slideInVertically(
                initialOffsetY = { it / 2 },
                animationSpec = NeoMotion.expressiveSpatialSpring(),
            ) + fadeIn(NeoMotion.emphasizedEnterTween(180)),
            exit = slideOutVertically(
                targetOffsetY = { it / 2 },
                animationSpec = NeoMotion.emphasizedExitTween(160),
            ) + fadeOut(NeoMotion.emphasizedExitTween(130)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .zIndex(5f)
                .padding(bottom = promptBottomOffset),
        ) {
            val msg = lockToastMessage.orEmpty()
            // Keep outer spacing INSIDE AnimatedVisibility so rounded corners and drop shadow are never clipped
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(
                        0.5.dp,
                        MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.14f),
                    ),
                    shadowElevation = 4.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.inversePrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                lockToastMessage = null
                                PythonBackendManager.pauseCurrentTask()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "暂停任务",
                                color = MaterialTheme.colorScheme.inversePrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Isolated native route host for Home <-> CourseDetail so shared-element transition state
 * (`displayedDetailCourse`, `overlayPair`, `overlayActiveCourseKey`, `detailProgress`) never
 * recomposes [StudyWorkspaceV2Content] or either persistent WebView slot.
 */
@Composable
private fun NativeStudyRouteHost(
    studyState: StudyV2StateHolder,
    predictiveBackEnabled: Boolean = true,
    onGoToAccountSettings: () -> Unit,
    onJumpToSignAndDetect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Track the most recent native route (Home / CourseDetail) inside this isolated host so
    // Home <-> CourseDetail transitions never recompose StudyWorkspaceV2Content or WebView slots.
    var lastNativeRoute by remember { mutableStateOf<StudyV2Route>(StudyV2Route.Home) }
    val currentRoute = studyState.route
    if (currentRoute !is StudyV2Route.WebPage) {
        lastNativeRoute = currentRoute
    }
    val coursesListState = rememberLazyListState()
    val boundsRegistry = remember { CourseBoundsRegistry() }
    val detailProgress = remember {
        Animatable(if (lastNativeRoute is StudyV2Route.CourseDetail) 1f else 0f)
    }
    // Keep the last opened course's lightweight Hero+TabRow shell warm behind Home (zIndex=-1, alpha=0)
    // after the first open so subsequent Opens & Backs skip 30ms+ of Material3 recreation/disposal.
    var cachedDetailCourse by remember {
        mutableStateOf<StudyCourse?>((lastNativeRoute as? StudyV2Route.CourseDetail)?.course)
    }
    var detailLayerInteractive by remember {
        mutableStateOf(lastNativeRoute is StudyV2Route.CourseDetail)
    }
    var detailBodyActive by remember {
        mutableStateOf(lastNativeRoute is StudyV2Route.CourseDetail)
    }
    val overlayPairState = remember {
        mutableStateOf<Pair<CourseElementBoundsSnapshot, CourseElementBoundsSnapshot>?>(null)
    }
    val overlayVisibleState = remember { mutableStateOf(false) }
    val overlayActiveCourseKeyState = remember { mutableStateOf<String?>(null) }
    // Drives the 3-part split curtain on Home during active transition; null when idle (0 scroll overhead
    // and guarantees LazyColumn is at translationY=0 during background pre-measurement).
    val splitCourseKeyState = remember { mutableStateOf<String?>(null) }
    val splitTransitionSpring = remember {
        spring<Float>(dampingRatio = 0.89f, stiffness = 360f)
    }
    // Nearly-linear velocity through the main travel (start slope = 1.0) with a subtle
    // soft-landing tail so the card settles gently without an abrupt linear stop.
    val collapseReturnSpec = remember {
        tween<Float>(
            durationMillis = 300,
            easing = CubicBezierEasing(0.20f, 0.20f, 0.45f, 1.0f),
        )
    }
    // On-demand 1-card coordinate measurement: null during all 120Hz scrolling (0 callbacks),
    // briefly set to the single transitioning course key for 1 frame so bounds are sub-pixel exact.
    val measureCardKeyState = remember { mutableStateOf<String?>(null) }
    var preMeasuredReturnCard by remember {
        mutableStateOf<Pair<String, CourseElementBoundsSnapshot>?>(null)
    }
    var pendingReturnScrollTarget by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var needsFrameForBoundsAfterScroll by remember { mutableStateOf(false) }

    // Material 3 Scheme A Predictive Back + Upward Container Collapse state (100% GPU draw-phase, 0 recompositions):
    // - Pre-commit drag: shrinks CourseDetail to ~87% with 24dp rounded corners + directional shift, peeking Home behind a dim scrim.
    // - Cancel: springs smoothly back to 100% fullscreen.
    // - Post-commit (BOTH Predictive Back release AND TopAppBar ← return): folds the entire lower Detail section
    //   visibly UPWARD into the Hero card as the rounded container morphs straight onto the exact target Home card!
    val predictiveBackProgress = remember { Animatable(0f) }
    val predictiveBackEdge = remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val predictiveBackScope = rememberCoroutineScope()
    val isCollapsingReturnState = remember { mutableStateOf(false) }
    val collapseTargetKeyState = remember { mutableStateOf<String?>(null) }
    val collapseRectPairState = remember { mutableStateOf<Pair<Rect, Rect>?>(null) }
    val collapseFromCornerPxState = remember { mutableFloatStateOf(0f) }
    val collapseFromBorderAlphaState = remember { mutableFloatStateOf(0f) }
    val collapseFromScrimAlphaState = remember { mutableFloatStateOf(0f) }
    val collapseClipPath = remember { Path() }
    val density = LocalDensity.current
    val maxPredictiveShiftPx = with(density) { 28.dp.toPx() }
    val predictiveCornerRadiusPx = with(density) { 24.dp.toPx() }
    val cardCornerRadiusPx = with(density) { 20.dp.toPx() }
    // Exact 0.5dp stroke matching CourseProgressCard's Modifier.border(0.5.dp, ...) -> zero edge flash on landing!
    val cardBorderWidthPx = with(density) { 0.5.dp.toPx() }
    val detailSurfaceColor = MaterialTheme.colorScheme.surface
    val cardSurfaceColor = MaterialTheme.colorScheme.surfaceContainerLow
    val detailBorderColor = MaterialTheme.colorScheme.outlineVariant

    val applyPendingReturnScroll: () -> Unit = {
        val committed = studyState.commitPendingOpenHistory()
        val target = pendingReturnScrollTarget
        if (target != null) {
            coursesListState.requestScrollToItem(target.first, target.second)
            pendingReturnScrollTarget = null
            needsFrameForBoundsAfterScroll = true
        } else if (committed) {
            needsFrameForBoundsAfterScroll = true
        }
    }
    // Suspend version that ALWAYS lets Compose recompose the reordered RECENT_OPEN list FIRST
    // before snapping to (0, 0) — prevents Compose's key-anchor from shifting index 0 behind the SearchBox!
    val settlePendingReturnScroll: suspend () -> Unit = {
        val committed = studyState.commitPendingOpenHistory()
        val target = pendingReturnScrollTarget
        val needRecentTopSnap = studyState.sortMode == CourseSortMode.RECENT_OPEN &&
            (committed || target != null || coursesListState.firstVisibleItemIndex != 0 || coursesListState.firstVisibleItemScrollOffset != 0)
        if (committed) {
            // Let LazyColumn recompose the newly reordered items first
            withFrameNanos { }
            needsFrameForBoundsAfterScroll = true
        }
        val effectiveTarget = when {
            needRecentTopSnap -> 0 to 0
            target != null -> target
            else -> null
        }
        if (effectiveTarget != null) {
            coursesListState.scrollToItem(effectiveTarget.first, effectiveTarget.second)
            pendingReturnScrollTarget = null
            needsFrameForBoundsAfterScroll = true
            // Wait 1 layout frame after scrollToItem so index 0 sits strictly below SearchBox + SortChips
            withFrameNanos { }
            // Safety re-verify in case a concurrent sort update shifted index 0 during that frame
            if (studyState.sortMode == CourseSortMode.RECENT_OPEN &&
                (coursesListState.firstVisibleItemIndex != 0 || coursesListState.firstVisibleItemScrollOffset != 0)
            ) {
                coursesListState.scrollToItem(0, 0)
                withFrameNanos { }
            }
        }
    }
    DisposableEffect(studyState) {
        studyState.onBeforeReturnToHome = applyPendingReturnScroll
        onDispose {
            studyState.onBeforeReturnToHome = null
        }
    }

    val canPredictiveBack = predictiveBackEnabled &&
        studyState.route is StudyV2Route.CourseDetail &&
        studyState.pendingNavigationTitle == null
    PredictiveBackHandler(enabled = canPredictiveBack) { progressFlow ->
        try {
            // Ensure Home is already reordered AND snapped to (0, 0) AFTER reorder before peeking underneath
            settlePendingReturnScroll()
            progressFlow.collect { backEvent ->
                predictiveBackEdge.intValue = backEvent.swipeEdge
                predictiveBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
            }
            // Post-commit: user released finger to confirm Back
            studyState.navigateBack()
        } catch (_: CancellationException) {
            // PredictiveBackHandler's coroutine is already cancelled here; rebound on outer scope!
            predictiveBackScope.launch {
                predictiveBackProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 480f),
                )
            }
        }
    }

    LaunchedEffect(lastNativeRoute) {
        when (val route = lastNativeRoute) {
            is StudyV2Route.CourseDetail -> {
                val course = route.course
                isCollapsingReturnState.value = false
                collapseTargetKeyState.value = null
                collapseRectPairState.value = null
                predictiveBackProgress.snapTo(0f)
                preMeasuredReturnCard = null
                boundsRegistry.activeCardBounds.clear()
                measureCardKeyState.value = course.key
                val courseChanged = cachedDetailCourse?.key != course.key
                if (courseChanged) {
                    boundsRegistry.detailHeroBounds.clear()
                    cachedDetailCourse = course
                }
                detailLayerInteractive = true
                detailBodyActive = true
                detailProgress.snapTo(0f)
                // Wait 1 frame so BOTH the tapped card AND the detail Hero record real LayoutCoordinates
                withFrameNanos { }
                val fromCard = boundsRegistry.snapshotActiveCard()
                val toHero = boundsRegistry.snapshotDetailHero()
                measureCardKeyState.value = null
                if (fromCard != null && toHero != null) {
                    overlayPairState.value = fromCard to toHero
                    overlayVisibleState.value = true
                    overlayActiveCourseKeyState.value = course.key
                } else {
                    overlayVisibleState.value = false
                    overlayActiveCourseKeyState.value = null
                }
                splitCourseKeyState.value = course.key
                detailProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = splitTransitionSpring,
                )
                overlayVisibleState.value = false
                overlayActiveCourseKeyState.value = null
                splitCourseKeyState.value = null
                // Stagger background Home scroll/reorder slightly after detail tab body mounts
                // (~260ms) so the two recompositions never collide on the same frame (protects 1% Low FPS).
                delay(140L)
                settlePendingReturnScroll()
                // Pre-measure the exact final resting card coordinates while Home is hidden (alpha=0)
                // so pressing Back starts immediately with 0-pixel landing error (even for 2-line titles).
                boundsRegistry.activeCardBounds.clear()
                measureCardKeyState.value = course.key
                withFrameNanos { }
                needsFrameForBoundsAfterScroll = false
                boundsRegistry.snapshotActiveCard()?.let { snap ->
                    preMeasuredReturnCard = course.key to snap
                }
                measureCardKeyState.value = null
            }
            StudyV2Route.Home -> {
                val closingCourse = cachedDetailCourse
                if (closingCourse != null && detailLayerInteractive) {
                    val fromHero = boundsRegistry.snapshotDetailHero()
                    settlePendingReturnScroll()
                    val cachedReturn = preMeasuredReturnCard
                        ?.takeIf { it.first == closingCourse.key && !needsFrameForBoundsAfterScroll }
                        ?.second
                    val toCard = if (cachedReturn != null) {
                        cachedReturn
                    } else {
                        boundsRegistry.activeCardBounds.clear()
                        measureCardKeyState.value = closingCourse.key
                        withFrameNanos { }
                        needsFrameForBoundsAfterScroll = false
                        val measured = boundsRegistry.snapshotActiveCard()
                        measureCardKeyState.value = null
                        measured
                    }
                    preMeasuredReturnCard = null
                    if (fromHero != null && toCard != null) {
                        overlayPairState.value = toCard to fromHero
                        overlayVisibleState.value = true
                        overlayActiveCourseKeyState.value = closingCourse.key
                    } else {
                        overlayVisibleState.value = false
                        overlayActiveCourseKeyState.value = null
                    }
                    // Upward Container Collapse for BOTH Predictive Back release AND TopAppBar ← return:
                    // The bottom edge of the Detail card visibly sweeps UPWARD, folding the white lower
                    // section into the red Hero card while the rounded frame lands squarely on toCard.card!
                    val rootSize = boundsRegistry.rootCoords?.size
                    val rootW = rootSize?.width?.toFloat() ?: 0f
                    val rootH = rootSize?.height?.toFloat() ?: 0f
                    val toCardRect = toCard?.card
                    val pAtRelease = predictiveBackProgress.value
                    if (rootW > 1f && rootH > 1f && toCardRect != null) {
                        val fromRect: Rect
                        val fromCornerPx: Float
                        val fromBorderAlpha: Float
                        val fromScrimAlpha: Float
                        if (pAtRelease > 0.001f) {
                            val easedP = 1f - (1f - pAtRelease) * (1f - pAtRelease)
                            val s = lerp(1f, 0.87f, easedP)
                            val dir = if (predictiveBackEdge.intValue == BackEventCompat.EDGE_LEFT) 1f else -1f
                            val shiftX = dir * maxPredictiveShiftPx * easedP
                            val scaledW = rootW * s
                            val scaledH = rootH * s
                            val left = (rootW - scaledW) * 0.5f + shiftX
                            val top = (rootH - scaledH) * 0.5f
                            fromRect = Rect(left, top, left + scaledW, top + scaledH)
                            fromCornerPx = predictiveCornerRadiusPx
                            fromBorderAlpha = 0.45f * easedP
                            fromScrimAlpha = 0.28f * (1f - 0.50f * easedP)
                        } else {
                            fromRect = Rect(0f, 0f, rootW, rootH)
                            fromCornerPx = 0f
                            fromBorderAlpha = 0f
                            fromScrimAlpha = 0.26f
                        }
                        collapseRectPairState.value = toCardRect to fromRect
                        collapseFromCornerPxState.floatValue = fromCornerPx
                        collapseFromBorderAlphaState.floatValue = fromBorderAlpha
                        collapseFromScrimAlphaState.floatValue = fromScrimAlpha
                        collapseTargetKeyState.value = closingCourse.key
                        isCollapsingReturnState.value = true
                        splitCourseKeyState.value = null
                    } else {
                        isCollapsingReturnState.value = false
                        collapseTargetKeyState.value = null
                        collapseRectPairState.value = null
                        splitCourseKeyState.value = if (pAtRelease > 0.001f) null else closingCourse.key
                    }
                    detailProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = if (isCollapsingReturnState.value) collapseReturnSpec else splitTransitionSpring,
                    )
                    isCollapsingReturnState.value = false
                    collapseTargetKeyState.value = null
                    collapseRectPairState.value = null
                    predictiveBackProgress.snapTo(0f)
                    overlayVisibleState.value = false
                    overlayActiveCourseKeyState.value = null
                    splitCourseKeyState.value = null
                    detailLayerInteractive = false
                    // Stagger detail tab-body teardown 2 frames after hiding the detail shell
                    // so closing cleanup never spikes the final frame's 1% Low FPS.
                    withFrameNanos { }
                    withFrameNanos { }
                    detailBodyActive = false
                } else {
                    measureCardKeyState.value = null
                    preMeasuredReturnCard = null
                    isCollapsingReturnState.value = false
                    collapseTargetKeyState.value = null
                    collapseRectPairState.value = null
                    splitCourseKeyState.value = null
                    predictiveBackProgress.snapTo(0f)
                    detailBodyActive = false
                    detailLayerInteractive = false
                    detailProgress.snapTo(0f)
                }
            }
            is StudyV2Route.WebPage -> Unit
        }
    }

    val hideHeroForOverlayProvider = remember(overlayActiveCourseKeyState) {
        { overlayActiveCourseKeyState.value != null }
    }
    val detailProgressProvider = remember(detailProgress) {
        { detailProgress.value }
    }
    val isCollapsingReturnProvider = remember(isCollapsingReturnState) {
        { isCollapsingReturnState.value }
    }
    val onPendingScrollTargetChange: (String, Pair<Int, Int>?) -> Unit = remember {
        { _, scrollTarget -> pendingReturnScrollTarget = scrollTarget }
    }

    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface)
            .onGloballyPositioned { boundsRegistry.rootCoords = it },
    ) {
        // Kept-alive Home layer (zIndex=0): stays visible during Open split curtain, Predictive Back
        // peek, and Upward Container Collapse return; hidden at alpha=0 only when settled on Detail.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(0f)
                .graphicsLayer {
                    val settledOnDetail = detailProgress.value >= 0.999f &&
                        predictiveBackProgress.value <= 0.001f &&
                        !isCollapsingReturnState.value
                    alpha = if (settledOnDetail) 0f else 1f
                },
        ) {
            StudyHomeDashboard(
                state = studyState,
                onGoToAccountSettings = onGoToAccountSettings,
                boundsRegistry = boundsRegistry,
                measureCardKeyState = measureCardKeyState,
                hiddenCourseKeyState = overlayActiveCourseKeyState,
                collapseTargetKeyState = collapseTargetKeyState,
                splitCourseKeyState = splitCourseKeyState,
                detailProgressProvider = detailProgressProvider,
                coursesListState = coursesListState,
                onPendingReturnScrollTargetChange = onPendingScrollTargetChange,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Depth dim scrim over Home during Predictive Back drag AND Container Collapse return (draw-phase only):
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(0.5f)
                .drawBehind {
                    val t = detailProgress.value.coerceIn(0f, 1f)
                    if (isCollapsingReturnState.value) {
                        val scrimAlpha = (collapseFromScrimAlphaState.floatValue * t).coerceIn(0f, 1f)
                        if (scrimAlpha > 0.001f) {
                            drawRect(color = Color.Black, alpha = scrimAlpha)
                        }
                    } else {
                        val p = predictiveBackProgress.value
                        if (p > 0.001f) {
                            val easedP = 1f - (1f - p) * (1f - p)
                            val scrimAlpha = (0.28f * (1f - 0.50f * easedP) * t).coerceIn(0f, 1f)
                            if (scrimAlpha > 0.001f) {
                                drawRect(color = Color.Black, alpha = scrimAlpha)
                            }
                        }
                    }
                },
        )

        // CourseDetail warm shell with unified GPU rounded-rect container clipping:
        // - Pre-commit Predictive Back (p > 0): shrinks cleanly to ~87% with 24dp rounded corners + border.
        // - Post-commit Return (BOTH drag & TopAppBar ←): bottom edge visibly sweeps UPWARD, folding the
        //   white lower section into the red Hero card as the rounded frame morphs squarely onto toCard.card!
        // - Open Enter: transparent outer container so Home's 3-part curtain shows cleanly behind Hero & rising lower section.
        val activeDetail = cachedDetailCourse
        if (activeDetail != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (detailLayerInteractive) 1f else -1f)
                    .graphicsLayer {
                        val t = detailProgress.value
                        // Keep collapsing container visible throughout isCollapsingReturnState so the
                        // card frame & border NEVER vanish early before swapping atomically with Home!
                        alpha = if (!isCollapsingReturnState.value && t <= 0.001f) 0f else 1f
                    }
                    .drawWithContent {
                        val t = detailProgress.value.coerceIn(0f, 1f)
                        if (isCollapsingReturnState.value) {
                            val pair = collapseRectPairState.value
                            if (pair != null) {
                                val (toRect, fromRect) = pair
                                val u = 1f - t
                                val cornerU = (u * 1.4f).coerceIn(0f, 1f)
                                val curLeft = lerp(fromRect.left, toRect.left, u)
                                val curTop = lerp(fromRect.top, toRect.top, u)
                                val curRight = lerp(fromRect.right, toRect.right, u)
                                val curBottom = lerp(fromRect.bottom, toRect.bottom, u)
                                val curW = (curRight - curLeft).coerceAtLeast(1f)
                                val curH = (curBottom - curTop).coerceAtLeast(1f)
                                val curCorner = lerp(collapseFromCornerPxState.floatValue, cardCornerRadiusPx, cornerU)
                                collapseClipPath.reset()
                                collapseClipPath.addRoundRect(
                                    RoundRect(curLeft, curTop, curRight, curBottom, curCorner, curCorner),
                                )
                                clipPath(collapseClipPath) {
                                    drawRect(
                                        color = lerpColor(detailSurfaceColor, cardSurfaceColor, (u * 1.45f).coerceIn(0f, 1f)),
                                        topLeft = Offset(curLeft, curTop),
                                        size = Size(curW, curH),
                                    )
                                    this@drawWithContent.drawContent()
                                    // Gentle uniform veil toward exact target card color so the retracting
                                    // detail body blends evenly into cardSurfaceColor with zero brightness flicker!
                                    val uniformVeilAlpha = ((u - 0.10f) / 0.55f).coerceIn(0f, 1f)
                                    if (uniformVeilAlpha > 0.001f) {
                                        drawRect(
                                            color = cardSurfaceColor.copy(alpha = uniformVeilAlpha),
                                            topLeft = Offset(curLeft, curTop),
                                            size = Size(curW, curH),
                                        )
                                    }
                                }
                                // Inset 0.5dp border matching CourseProgressCard pixel-for-pixel (0 edge flash!)
                                val borderAlpha = lerp(collapseFromBorderAlphaState.floatValue, 0.45f, cornerU).coerceIn(0f, 1f)
                                if (borderAlpha > 0.001f) {
                                    val halfStroke = cardBorderWidthPx * 0.5f
                                    drawRoundRect(
                                        color = detailBorderColor.copy(alpha = borderAlpha),
                                        topLeft = Offset(curLeft + halfStroke, curTop + halfStroke),
                                        size = Size(
                                            (curW - cardBorderWidthPx).coerceAtLeast(1f),
                                            (curH - cardBorderWidthPx).coerceAtLeast(1f),
                                        ),
                                        cornerRadius = CornerRadius(
                                            (curCorner - halfStroke).coerceAtLeast(0f),
                                            (curCorner - halfStroke).coerceAtLeast(0f),
                                        ),
                                        style = Stroke(width = cardBorderWidthPx),
                                    )
                                }
                            } else {
                                drawContent()
                            }
                        } else {
                            val p = predictiveBackProgress.value
                            if (p > 0.001f && size.width > 1f && size.height > 1f) {
                                val easedP = 1f - (1f - p) * (1f - p)
                                val s = lerp(1f, 0.87f, easedP)
                                val dir = if (predictiveBackEdge.intValue == BackEventCompat.EDGE_LEFT) 1f else -1f
                                val shiftX = dir * maxPredictiveShiftPx * easedP
                                val curW = size.width * s
                                val curH = size.height * s
                                val curLeft = (size.width - curW) * 0.5f + shiftX
                                val curTop = (size.height - curH) * 0.5f
                                val curRight = curLeft + curW
                                val curBottom = curTop + curH
                                collapseClipPath.reset()
                                collapseClipPath.addRoundRect(
                                    RoundRect(
                                        curLeft,
                                        curTop,
                                        curRight,
                                        curBottom,
                                        predictiveCornerRadiusPx,
                                        predictiveCornerRadiusPx,
                                    ),
                                )
                                clipPath(collapseClipPath) {
                                    drawRect(
                                        color = detailSurfaceColor,
                                        topLeft = Offset(curLeft, curTop),
                                        size = Size(curW, curH),
                                    )
                                    this@drawWithContent.drawContent()
                                }
                                val borderAlpha = (0.45f * easedP).coerceIn(0f, 1f)
                                if (borderAlpha > 0.001f) {
                                    val halfStroke = cardBorderWidthPx * 0.5f
                                    drawRoundRect(
                                        color = detailBorderColor.copy(alpha = borderAlpha),
                                        topLeft = Offset(curLeft + halfStroke, curTop + halfStroke),
                                        size = Size(
                                            (curW - cardBorderWidthPx).coerceAtLeast(1f),
                                            (curH - cardBorderWidthPx).coerceAtLeast(1f),
                                        ),
                                        cornerRadius = CornerRadius(
                                            (predictiveCornerRadiusPx - halfStroke).coerceAtLeast(0f),
                                            (predictiveCornerRadiusPx - halfStroke).coerceAtLeast(0f),
                                        ),
                                        style = Stroke(width = cardBorderWidthPx),
                                    )
                                }
                            } else {
                                drawContent()
                            }
                        }
                    }
                    .then(if (detailLayerInteractive) Modifier.pointerInput(Unit) {} else Modifier),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val t = detailProgress.value.coerceIn(0f, 1f)
                            if (isCollapsingReturnState.value) {
                                val pair = collapseRectPairState.value
                                if (pair != null && size.width > 1f) {
                                    val (toRect, fromRect) = pair
                                    val curLeft = lerp(toRect.left, fromRect.left, t)
                                    val curTop = lerp(toRect.top, fromRect.top, t)
                                    val curW = lerp(toRect.width, fromRect.width, t)
                                    val s = (curW / size.width).coerceAtLeast(0.1f)
                                    transformOrigin = TransformOrigin(0f, 0f)
                                    scaleX = s
                                    scaleY = s
                                    translationX = curLeft
                                    translationY = curTop
                                }
                            } else {
                                val p = predictiveBackProgress.value
                                if (p > 0.001f && size.width > 1f && size.height > 1f) {
                                    val easedP = 1f - (1f - p) * (1f - p)
                                    val s = lerp(1f, 0.87f, easedP)
                                    val dir = if (predictiveBackEdge.intValue == BackEventCompat.EDGE_LEFT) 1f else -1f
                                    val shiftX = dir * maxPredictiveShiftPx * easedP
                                    transformOrigin = TransformOrigin(0f, 0f)
                                    scaleX = s
                                    scaleY = s
                                    translationX = (size.width * (1f - s)) * 0.5f + shiftX
                                    translationY = (size.height * (1f - s)) * 0.5f
                                } else {
                                    transformOrigin = TransformOrigin(0f, 0f)
                                    scaleX = 1f
                                    scaleY = 1f
                                    translationX = 0f
                                    translationY = 0f
                                }
                            }
                        },
                ) {
                    StudyCourseDetailScreen(
                        course = activeDetail,
                        state = studyState,
                        onJumpToSignAndDetect = onJumpToSignAndDetect,
                        boundsRegistry = boundsRegistry,
                        hideHeroForOverlayProvider = hideHeroForOverlayProvider,
                        detailProgressProvider = detailProgressProvider,
                        isCollapsingReturnProvider = isCollapsingReturnProvider,
                        active = detailBodyActive,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            CourseHeroTransitionOverlayHost(
                course = activeDetail,
                studyState = studyState,
                overlayPairProvider = { overlayPairState.value },
                visibleProvider = { overlayVisibleState.value },
                progressProvider = detailProgressProvider,
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(2f),
            )
        }

        // Loading scrim while target page is pre-loading in ChaoxingWebView before revealing browser.
        // MUST sit at zIndex=10f above CourseDetail (1f) and CourseHeroTransitionOverlay (2f) so it
        // never drops underneath chapter/homework/exam buttons!
        AnimatedVisibility(
            visible = studyState.pendingNavigationTitle != null,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(10f),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.28f))
                    .pointerInput(Unit) {},
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    modifier = Modifier.padding(horizontal = 32.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 14.dp),
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = "正在加载「${studyState.pendingNavigationTitle.orEmpty()}」...",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        TextButton(
                            onClick = { studyState.cancelPendingNavigation() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("取消")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CourseHeroTransitionOverlayHost(
    course: StudyCourse,
    studyState: StudyV2StateHolder,
    overlayPairProvider: () -> Pair<CourseElementBoundsSnapshot, CourseElementBoundsSnapshot>?,
    visibleProvider: () -> Boolean,
    progressProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val activeOverlay = overlayPairProvider() ?: return
    val detailData = studyState.currentCourseDetail(course.key)
    CourseHeroTransitionOverlay(
        course = course,
        completed = detailData?.completedTasks ?: course.completedTasks,
        unfinished = detailData?.unfinishedTasks ?: course.unfinishedTasks,
        total = detailData?.totalTasks ?: course.totalTasks,
        cardBounds = activeOverlay.first,
        heroBounds = activeOverlay.second,
        progressProvider = progressProvider,
        visibleProvider = visibleProvider,
        modifier = modifier,
    )
}

/**
 * Collects the per-second [PythonBackendManager.liveState] in its own scope and feeds the console
 * header, so telemetry ticks recompose only this small header instead of [StudyWorkspaceV2Content]
 * (which would re-run the page-switch AnimatedContent and WebView slot layout every second).
 */
@Composable
private fun LiveConsoleHeaderHost(
    expanded: Boolean,
    showLiveUpdatePromoPrompt: Boolean,
    onToggleExpand: () -> Unit,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onTogglePauseTask: () -> Unit,
    onStopTask: () -> Unit,
    onRequestLiveUpdatePermission: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onDragCancel: () -> Unit,
    expandFractionProvider: (() -> Float)?,
) {
    val liveState by PythonBackendManager.liveState.collectAsState()
    FusedLiveConsoleHeader(
        expanded = expanded,
        liveState = liveState,
        showLiveUpdatePromoPrompt = showLiveUpdatePromoPrompt,
        onToggleExpand = onToggleExpand,
        onExpand = onExpand,
        onCollapse = onCollapse,
        onTogglePauseTask = onTogglePauseTask,
        onStopTask = onStopTask,
        onRequestLiveUpdatePermission = onRequestLiveUpdatePermission,
        onDragStart = onDragStart,
        onDragDelta = onDragDelta,
        onDragEnd = onDragEnd,
        onDragCancel = onDragCancel,
        expandFractionProvider = expandFractionProvider,
    )
}

/**
 * Sign-success banner. Reads live telemetry in its own scope and only exposes the two values the
 * banner actually needs (whether this is a sign-success moment, and its label); both change rarely.
 */
@Composable
private fun SignSuccessBannerOverlay(
    onboardingFullscreen: Boolean,
    modifier: Modifier = Modifier,
) {
    val liveState = PythonBackendManager.liveState.collectAsState()
    val isSignSuccessBanner by remember {
        derivedStateOf { liveState.value.stage == "sign_success" }
    }
    val statusLabel by remember {
        derivedStateOf { liveState.value.compactPillLabel() }
    }
    GeminiAuraBorderOverlay(
        active = !onboardingFullscreen && isSignSuccessBanner,
        showGlow = false,
        ghosted = false,
        statusLabel = statusLabel,
        onReturnToTask = null,
        onGhostPillBoundsChanged = {},
        modifier = modifier,
    )
}
