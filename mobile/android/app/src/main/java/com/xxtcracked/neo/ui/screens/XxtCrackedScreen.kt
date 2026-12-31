package com.xxtcracked.neo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Quiz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xxtcracked.neo.R
import com.xxtcracked.neo.runtime.AndroidCameraQrManager
import com.xxtcracked.neo.runtime.AppUpdateChecker
import com.xxtcracked.neo.runtime.CliPluginManager
import com.xxtcracked.neo.runtime.DebugLogExporter
import com.xxtcracked.neo.runtime.ExamPluginLauncher
import com.xxtcracked.neo.runtime.PythonBackendManager
import com.xxtcracked.neo.ui.components.AppTab
import com.xxtcracked.neo.ui.components.AppUpdateSummaryDialog
import com.xxtcracked.neo.ui.components.BingMapPickerSheet
import com.xxtcracked.neo.ui.components.CliPluginInstallDialog
import com.xxtcracked.neo.ui.components.GeminiStatusPill
import com.xxtcracked.neo.ui.components.NativeCameraQrOverlay
import com.xxtcracked.neo.ui.components.OAuthWebViewDialog
import com.xxtcracked.neo.ui.components.compactPillLabel
import com.xxtcracked.neo.ui.components.shouldShowGeminiGlow
import com.xxtcracked.neo.ui.screens.study_v2.StudyV2Route
import com.xxtcracked.neo.ui.screens.study_v2.StudyWorkspaceV2Content
import com.xxtcracked.neo.ui.screens.study_v2.rememberStudyV2StateHolder
import com.xxtcracked.neo.ui.theme.AndroidUiStyle
import com.xxtcracked.neo.ui.theme.LocalAndroidUiStyle
import com.xxtcracked.neo.ui.theme.Material3WebInjector
import com.xxtcracked.neo.ui.theme.NeoMotion
import com.xxtcracked.neo.webview.ChaoxingBrowserMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Adaptive Material 3 shell:
 * - Hosts STUDY workspace (native Courses/Homework/Inbox/CourseDetail + WebView host).
 * - Keeps Sign, Settings, full-screen Onboarding, Live Updates, and OAuth/Map dialogs 100% intact.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun XxtCrackedScreen(
    windowSizeClass: WindowSizeClass,
    showLiveUpdatePromoPrompt: Boolean,
    onRequestLiveUpdatePermission: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onMoveToBackground: () -> Unit,
    onRegisterGhostPillHandler: (bounds: Rect?, onDoubleTap: () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val uiUrl by PythonBackendManager.uiUrl.collectAsState()
    val showBingMap by PythonBackendManager.showBingMapPicker.collectAsState()
    val oauthUrl by PythonBackendManager.oauthUrl.collectAsState()
    val initError by PythonBackendManager.initError.collectAsState()
    val onboardingFullscreen by PythonBackendManager.onboardingFullscreen.collectAsState()
    val webModalOpen by PythonBackendManager.webModalOpen.collectAsState()
    val webSubViewOpen by PythonBackendManager.webSubViewOpen.collectAsState()
    val pluginDialogTarget by CliPluginManager.installDialogTarget.collectAsState()
    val updateDialogState by AppUpdateChecker.updateDialogState.collectAsState()
    val cameraQrState by AndroidCameraQrManager.uiState.collectAsState()
    val browserModeFlow = remember { PythonBackendManager.chaoxingController?.browserMode }
    val browserMode by (browserModeFlow?.collectAsState() ?: remember { mutableStateOf(ChaoxingBrowserMode.DESKTOP) })
    val chapterMobileUiFlow = remember { PythonBackendManager.chaoxingController?.chapterMobileUiEnabled }
    val chapterMobileUiEnabled by (chapterMobileUiFlow?.collectAsState() ?: remember { mutableStateOf(true) })

    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            CliPluginManager.refreshAll(context)
            ExamPluginLauncher.refresh(context)
        }
        CliPluginManager.toastEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(Unit) {
        PythonBackendManager.windowFocusEvents.collect {
            withContext(Dispatchers.IO) {
                ExamPluginLauncher.refresh(context)
            }
        }
    }

    val studyV2State = rememberStudyV2StateHolder()
    // IME visibility only flips once per show/hide, so the whole screen recomposes on the flip
    // instead of on every frame of the IME animation.
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeVisible by remember(density, imeInsets) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }

    var activeTabKey by rememberSaveable { mutableStateOf(AppTab.STUDY.key) }
    val activeTab = AppTab.fromKey(activeTabKey)
    var studyConsoleExpanded by rememberSaveable { mutableStateOf(false) }
    var wasOnboardingFullscreen by remember { mutableStateOf(false) }
    var signDetectRequestSeq by remember { mutableStateOf(0) }

    // After onboarding finishes: land on the native Study home,
    // whether the user entered an account (auto-login runs seamlessly in background) or skipped account setup.
    LaunchedEffect(onboardingFullscreen) {
        if (wasOnboardingFullscreen && !onboardingFullscreen) {
            studyV2State.returnHome()
            activeTabKey = AppTab.STUDY.key
            studyConsoleExpanded = false
        }
        wasOnboardingFullscreen = onboardingFullscreen
    }

    val selectTab: (AppTab) -> Unit = { tab ->
        if (webModalOpen) {
            // 弹窗打开时禁止切换底部/侧边标签
        } else if (tab == AppTab.STUDY) {
            studyConsoleExpanded = false
            // If user has not logged in yet, always display the native Home UI
            if (!studyV2State.loggedIn) {
                studyV2State.returnHome()
            } else if (activeTabKey == tab.key && !PythonBackendManager.liveState.value.running) {
                studyV2State.returnHome()
            }
            activeTabKey = tab.key
        } else if (activeTabKey != tab.key) {
            if (activeTab == AppTab.SETTINGS) {
                PythonBackendManager.setWebSubViewOpen(false)
            }
            activeTabKey = tab.key
            studyConsoleExpanded = false
        }
    }

    val returnToTask: () -> Unit = {
        studyConsoleExpanded = false
        selectTab(AppTab.STUDY)
        if (studyV2State.route !is StudyV2Route.WebPage) {
            studyV2State.resumeLastWebPage()
        }
    }
    val onReturnToTask = returnToTask.takeIf { !webModalOpen }
    val latestReturnToTaskState = rememberUpdatedState(onReturnToTask)
    // Stable-identity double-tap handler for the top-bar ghost pill (always invokes the latest action).
    val ghostPillDoubleTap: () -> Unit = remember {
        { latestReturnToTaskState.value?.invoke() }
    }

    // Account switch flow:
    // - While switching: run logout/login silently in the hidden WebView (NEVER show browser UI!)
    // - On completion: return to the native Study home and refresh courses.
    LaunchedEffect(Unit) {
        PythonBackendManager.accountSwitchEvents.collect { payload ->
            when {
                payload.startsWith("done:") -> {
                    val rawDone = payload.removePrefix("done:")
                    val parts = rawDone.split("|", limit = 2)
                    val user = parts.getOrNull(0)?.trim().orEmpty()
                    val uid = parts.getOrNull(1)?.trim().orEmpty()
                    studyConsoleExpanded = false
                    studyV2State.onAccountSwitchCompleted(switchedUid = uid)
                    activeTabKey = AppTab.STUDY.key
                    snackbarHostState.showSnackbar(
                        if (user.isNotBlank()) "已切换至账号 $user，正在加载数据" else "账号切换完成，正在加载数据",
                    )
                }
                payload.startsWith("auth_error:") -> {
                    val err = payload.removePrefix("auth_error:").trim().ifBlank { "账号或密码错误，请核对后重试" }
                    studyV2State.onAccountSwitchFailed()
                    studyConsoleExpanded = false
                    PythonBackendManager.setWebSubViewOpen(false)
                    activeTabKey = AppTab.SETTINGS.key
                    snackbarHostState.showSnackbar(err)
                }
                payload.startsWith("fail:") -> {
                    val err = payload.removePrefix("fail:").trim().ifBlank { "账号切换失败" }
                    studyV2State.onAccountSwitchFailed()
                    snackbarHostState.showSnackbar(err)
                }
                else -> {
                    studyV2State.prepareForAccountSwitch()
                    activeTabKey = AppTab.STUDY.key
                    studyConsoleExpanded = false
                    snackbarHostState.showSnackbar("正在后台登录学习通账号...")
                }
            }
        }
    }

    val onShareLogs: () -> Unit = {
        coroutineScope.launch {
            val res = withContext(Dispatchers.IO) {
                DebugLogExporter.exportToDownloads(context)
            }
            res.onSuccess { exported ->
                val kb = (exported.sizeBytes / 1024L).coerceAtLeast(1L)
                snackbarHostState.showSnackbar("已导出完整日志到 ${exported.displayPath} (${kb} KB)")
            }.onFailure { err ->
                snackbarHostState.showSnackbar("导出失败：${err.message}")
            }
        }
    }

    // Predictive Back
    BackHandler {
        when {
            onboardingFullscreen || webModalOpen -> Unit
            activeTab == AppTab.STUDY && studyConsoleExpanded -> {
                studyConsoleExpanded = false
            }
            activeTab == AppTab.SETTINGS && webSubViewOpen -> {
                PythonBackendManager.requestCloseWebSubView()
            }
            activeTab != AppTab.STUDY -> {
                selectTab(AppTab.STUDY)
            }
            studyV2State.navigateBack() -> Unit
            else -> {
                onMoveToBackground()
            }
        }
    }

    // Predictive Back for AI Engine Settings subview inside ControlPanelWebView:
    // Pre-commit shrinks the subview with rounded corners peeking Settings underneath;
    // Post-commit triggers nonlinear upward collapse straight into the "AI 引擎设置" card.
    val settingsDialogOpen = showBingMap || oauthUrl != null || pluginDialogTarget != null || updateDialogState.visible
    val canPredictiveBackAiSettings = activeTab == AppTab.SETTINGS &&
        webSubViewOpen &&
        !onboardingFullscreen &&
        !webModalOpen &&
        !settingsDialogOpen
    PredictiveBackHandler(enabled = canPredictiveBackAiSettings) { progressFlow ->
        try {
            var lastSentMs = 0L
            progressFlow.collect { backEvent ->
                val now = android.os.SystemClock.uptimeMillis()
                // Throttle JS bridge calls slightly (~60Hz) to keep WebView compositor butter-smooth
                if (now - lastSentMs >= 14L || backEvent.progress <= 0.01f || backEvent.progress >= 0.99f) {
                    lastSentMs = now
                    PythonBackendManager.emitWebSubViewBackProgress(
                        progress = backEvent.progress.coerceIn(0f, 1f),
                        swipeEdge = backEvent.swipeEdge,
                    )
                }
            }
            PythonBackendManager.requestCloseWebSubView()
        } catch (_: CancellationException) {
            PythonBackendManager.emitWebSubViewBackCancelled()
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val isDark = isSystemInDarkTheme()
    val uiStyle = LocalAndroidUiStyle.current
    val effectiveDark = if (uiStyle == AndroidUiStyle.OLED) true else isDark
    val fontScale = LocalDensity.current.fontScale
    LaunchedEffect(colorScheme.primary) {
        PythonBackendManager.chaoxingController?.setChapterAccentColor(colorScheme.primary.toArgb())
    }
    val m3SkinJs = remember(colorScheme, effectiveDark, fontScale, uiStyle) {
        Material3WebInjector.buildExpressiveSkinJs(colorScheme, effectiveDark, fontScale, uiStyle)
    }

    val topBar: @Composable () -> Unit = {
        var overflowExpanded by remember { mutableStateOf(false) }
        val v2Route = studyV2State.route
        val actionMode = when {
            activeTab != AppTab.STUDY -> 0
            v2Route is StudyV2Route.Home -> 1
            v2Route is StudyV2Route.CourseDetail -> 2
            else -> 3
        }
        LaunchedEffect(actionMode) {
            overflowExpanded = false
        }

        val isOnTaskPage = activeTab == AppTab.STUDY && v2Route is StudyV2Route.WebPage
        val density = LocalDensity.current
        val rightActionsReserveDp = if (actionMode == 3) 96.dp else 48.dp
        // Width the title row must keep free for the right-aligned task pill. It is owned by
        // TopBarTaskPill and only changes when the pill width / visibility actually changes.
        val pillTitleReserveTarget = remember { mutableStateOf(0.dp) }

        val inlineSpacerWidthDp by animateDpAsState(
            targetValue = pillTitleReserveTarget.value,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
            label = "topBarTitleReserveWidth",
        )

        val showBack = activeTab == AppTab.STUDY && v2Route !is StudyV2Route.Home
        val titleText = when {
            activeTab == AppTab.SETTINGS && webSubViewOpen -> "AI 引擎设置"
            activeTab != AppTab.STUDY -> activeTab.label
            v2Route is StudyV2Route.CourseDetail -> v2Route.course.name
            v2Route is StudyV2Route.WebPage -> v2Route.title
            else -> activeTab.label
        }
        val subtitleText = if (activeTab == AppTab.STUDY) {
            when (v2Route) {
                is StudyV2Route.CourseDetail -> v2Route.course.teacher.ifBlank { "课程详情" }
                is StudyV2Route.WebPage -> v2Route.subtitle
                else -> ""
            }
        } else {
            ""
        }
        val hasSubtitle = subtitleText.isNotBlank()
        var previousTitleText by remember { mutableStateOf(titleText) }
        var displayedTitleText by remember { mutableStateOf(titleText) }
        val titleFadeAnim = remember { Animatable(1f) }
        LaunchedEffect(titleText) {
            if (titleText != displayedTitleText) {
                previousTitleText = displayedTitleText
                displayedTitleText = titleText
                titleFadeAnim.snapTo(0f)
                titleFadeAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 460, easing = NeoMotion.EmphasizedDecelerate),
                )
            }
        }
        var lastNonBlankSubtitle by remember { mutableStateOf(subtitleText) }
        if (subtitleText.isNotBlank()) {
            lastNonBlankSubtitle = subtitleText
        }

        val titleMotionSpec = tween<androidx.compose.ui.unit.Dp>(
            durationMillis = 440,
            easing = NeoMotion.EmphasizedDecelerate,
        )
        val backSlotWidthDpState = animateDpAsState(
            targetValue = if (showBack) 40.dp else 0.dp,
            animationSpec = titleMotionSpec,
            label = "topBarBackSlotWidth",
        )
        val titleOffsetYDpState = animateDpAsState(
            targetValue = if (hasSubtitle) (-8).dp else 0.dp,
            animationSpec = titleMotionSpec,
            label = "topBarTitleOffsetY",
        )
        val backAlphaState = animateFloatAsState(
            targetValue = if (showBack) 1f else 0f,
            animationSpec = tween(durationMillis = 440, easing = NeoMotion.EmphasizedDecelerate),
            label = "topBarBackAlpha",
        )
        val subtitleAlphaState = animateFloatAsState(
            targetValue = if (hasSubtitle) 1f else 0f,
            animationSpec = tween(durationMillis = 460, easing = NeoMotion.EmphasizedDecelerate),
            label = "topBarSubtitleAlpha",
        )
        val globeAlphaState = animateFloatAsState(
            targetValue = if (actionMode == 1) 1f else 0f,
            animationSpec = tween(durationMillis = 440, easing = NeoMotion.EmphasizedDecelerate),
            label = "topBarGlobeAlpha",
        )

        Box(modifier = Modifier.fillMaxWidth()) {
            TopAppBar(
            navigationIcon = {},
            title = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    // Kept-alive back IconButton faded in GPU draw phase (0 mount/unmount, 0 layout thrashing)
                    IconButton(
                        enabled = showBack,
                        onClick = {
                            studyConsoleExpanded = false
                            studyV2State.navigateBack()
                        },
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .graphicsLayer {
                                alpha = backAlphaState.value
                                translationX = with(density) { (-12).dp.toPx() }
                            },
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回上一页")
                    }
                    // The back-slot shift and title/subtitle fades all run in graphicsLayer (0 Measure/Layout passes).
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = TopBarTitleTrailingReserve)
                            .graphicsLayer { translationX = backSlotWidthDpState.value.toPx() },
                    ) {
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            // Outgoing title fades out smoothly in GPU draw phase (zero Crossfade subcomposition)
                            Text(
                                text = previousTitleText,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        translationY = with(density) { titleOffsetYDpState.value.toPx() }
                                        alpha = (1f - titleFadeAnim.value).coerceIn(0f, 1f)
                                    },
                            )
                            Text(
                                text = displayedTitleText,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        translationY = with(density) { titleOffsetYDpState.value.toPx() }
                                        alpha = titleFadeAnim.value.coerceIn(0f, 1f)
                                    },
                            )
                            Text(
                                text = lastNonBlankSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        translationY = with(density) { 10.dp.toPx() }
                                        alpha = subtitleAlphaState.value
                                    },
                            )
                        }
                        if (inlineSpacerWidthDp > 0.dp) {
                            Spacer(modifier = Modifier.width(inlineSpacerWidthDp))
                        }
                    }
                }
            },
            actions = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (actionMode == 3) {
                                // 1-tap Phone UA <-> Desktop UA switch right on the WebView toolbar!
                                val isMobileMode = browserMode == ChaoxingBrowserMode.MOBILE_PHONE
                                IconButton(
                                    onClick = {
                                        val next = if (isMobileMode) {
                                            ChaoxingBrowserMode.DESKTOP
                                        } else {
                                            ChaoxingBrowserMode.MOBILE_PHONE
                                        }
                                        PythonBackendManager.chaoxingController?.setBrowserMode(
                                            mode = next,
                                            reloadCurrent = true,
                                        )
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(
                                                if (next == ChaoxingBrowserMode.MOBILE_PHONE) {
                                                    "已切换为手机模式（本机 Android UA），正在刷新"
                                                } else {
                                                    "已切换为电脑版模式，正在刷新"
                                                },
                                            )
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (isMobileMode) Icons.Rounded.Smartphone else Icons.Rounded.Computer,
                                        contentDescription = if (isMobileMode) "当前手机模式（点此切电脑版）" else "当前电脑版（点此切手机模式）",
                                    )
                                }
                                IconButton(onClick = { overflowExpanded = true }) {
                                    Icon(Icons.Rounded.MoreVert, contentDescription = "网页工具")
                                }
                                DropdownMenu(
                                    expanded = overflowExpanded,
                                    onDismissRequest = { overflowExpanded = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("重新加载当前网页") },
                                        leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            PythonBackendManager.chaoxingController?.reload()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("网页内后退") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            PythonBackendManager.chaoxingController?.goBack()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("放大页面") },
                                        leadingIcon = { Icon(Icons.Rounded.ZoomIn, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            PythonBackendManager.chaoxingController?.zoomIn()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("缩小页面") },
                                        leadingIcon = { Icon(Icons.Rounded.ZoomOut, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            PythonBackendManager.chaoxingController?.zoomOut()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (chapterMobileUiEnabled) "恢复章节原电脑排版" else "开启章节手机排版",
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                if (chapterMobileUiEnabled) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            overflowExpanded = false
                                            val next = !chapterMobileUiEnabled
                                            PythonBackendManager.chaoxingController?.setChapterMobileUiEnabled(next, reloadCurrent = true)
                                            coroutineScope.launch {
                                                snackbarHostState.showSnackbar(
                                                    if (next) "已开启章节手机排版（保持电脑版刷课内核）" else "已恢复章节原电脑网页排版",
                                                )
                                            }
                                        },
                                    )
                                }
                            } else {
                                // Kept-alive Globe IconButton faded purely in GPU draw phase (0 Crossfade subcomposition on Home <-> CourseDetail)
                                IconButton(
                                    enabled = actionMode == 1,
                                    onClick = {
                                        studyV2State.openWebPage(
                                            title = "学习通网页版",
                                            url = PythonBackendManager.currentUrl.value.ifBlank { "https://i.chaoxing.com" },
                                            fromCourse = null,
                                        )
                                    },
                                    modifier = Modifier.graphicsLayer { alpha = globeAlphaState.value },
                                ) {
                                    Icon(Icons.Rounded.Language, contentDescription = "打开学习通网页")
                                }
                            }
                        }
            },
        )
            // Single unified pill at fixed TopAppBar vertical height: fast fade in/out in place, smooth spring slide when switching position.
            // Its own composable scope collects the high-frequency liveState so per-second task
            // ticks never recompose the TopAppBar or XxtCrackedScreen.
            TopBarTaskPill(
                isOnTaskPage = isOnTaskPage,
                onboardingFullscreen = onboardingFullscreen,
                rightActionsReserveDp = rightActionsReserveDp,
                snackbarHostState = snackbarHostState,
                onGhostPillDoubleTap = ghostPillDoubleTap,
                onRegisterGhostPillHandler = onRegisterGhostPillHandler,
                onTitleReserveWidthChanged = { pillTitleReserveTarget.value = it },
                onTriggerSubmitClick = {
                    studyConsoleExpanded = false
                    PythonBackendManager.triggerManualWebSubmit { ok, msg ->
                        if (!ok && msg.isNotBlank()) {
                            coroutineScope.launch {
                                snackbarHostState.currentSnackbarData?.dismiss()
                                snackbarHostState.showSnackbar(
                                    msg,
                                    duration = SnackbarDuration.Short,
                                )
                            }
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth(),
            )
        }
    }

    val mainBody: @Composable (Modifier) -> Unit = { bodyModifier ->
        BackendOrContent(
            initError = initError,
            uiUrl = uiUrl,
            modifier = bodyModifier.fillMaxSize(),
        ) {
            StudyWorkspaceV2Content(
                uiUrl = uiUrl,
                m3SkinJs = m3SkinJs,
                activeTab = activeTab,
                studyState = studyV2State,
                studyConsoleExpanded = studyConsoleExpanded,
                onStudyConsoleExpandedChange = { studyConsoleExpanded = it },
                showLiveUpdatePromoPrompt = showLiveUpdatePromoPrompt,
                onboardingFullscreen = onboardingFullscreen,
                dialogOverlayOpen = showBingMap || oauthUrl != null || pluginDialogTarget != null || updateDialogState.visible || studyV2State.pendingInterruptedNavigation != null,
                onRequestLiveUpdatePermission = onRequestLiveUpdatePermission,
                onExportLogs = onShareLogs,
                onGoToAccountSettings = { selectTab(AppTab.SETTINGS) },
                onJumpToSignAndDetect = {
                    selectTab(AppTab.SIGN)
                    signDetectRequestSeq++
                },
                signDetectRequestSeq = signDetectRequestSeq,
                onReturnToTask = onReturnToTask,
                onGhostPillBoundsChanged = { rect ->
                    onRegisterGhostPillHandler(rect) { ghostPillDoubleTap() }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    when (windowSizeClass.widthSizeClass) {
        WindowWidthSizeClass.Expanded -> {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                topBar = {
                    if (!onboardingFullscreen) {
                        ModalScrimLockContainer(locked = webModalOpen) { topBar() }
                    }
                },
                snackbarHost = { SnackbarHost(snackbarHostState) },
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (!onboardingFullscreen) {
                        ModalScrimLockContainer(locked = webModalOpen) {
                            Row(modifier = Modifier.fillMaxHeight()) {
                                PermanentDrawerSheet(
                                    modifier = Modifier
                                        .width(224.dp)
                                        .fillMaxHeight(),
                                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                ) {
                                    Text(
                                        text = stringResource(R.string.app_name),
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 22.dp),
                                    )
                                    AppTab.entries.forEach { tab ->
                                        NavigationDrawerItem(
                                            selected = activeTab == tab,
                                            onClick = { selectTab(tab) },
                                            icon = { Icon(tab.icon, contentDescription = null) },
                                            label = { Text(tab.label) },
                                            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                                        )
                                    }
                                }
                                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                    mainBody(Modifier.weight(1f))
                }
            }
        }

        WindowWidthSizeClass.Medium -> {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                topBar = {
                    if (!onboardingFullscreen) {
                        ModalScrimLockContainer(locked = webModalOpen) { topBar() }
                    }
                },
                snackbarHost = { SnackbarHost(snackbarHostState) },
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (!onboardingFullscreen) {
                        ModalScrimLockContainer(locked = webModalOpen) {
                            Row(modifier = Modifier.fillMaxHeight()) {
                                NavigationRail(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                ) {
                                    Spacer(Modifier.height(12.dp))
                                    AppTab.entries.forEach { tab ->
                                        NavigationRailItem(
                                            selected = activeTab == tab,
                                            onClick = { selectTab(tab) },
                                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                                            alwaysShowLabel = false,
                                        )
                                    }
                                }
                                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                    mainBody(Modifier.weight(1f))
                }
            }
        }

        else -> {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                topBar = {
                    if (!onboardingFullscreen) {
                        ModalScrimLockContainer(locked = webModalOpen) { topBar() }
                    }
                },
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!onboardingFullscreen && !imeVisible) {
                        ModalScrimLockContainer(locked = webModalOpen) {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                AppTab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = activeTab == tab,
                                        onClick = { selectTab(tab) },
                                        icon = {
                                            Icon(tab.icon, contentDescription = null, modifier = Modifier.size(24.dp))
                                        },
                                        label = { Text(tab.label, maxLines = 1, softWrap = false) },
                                    )
                                }
                            }
                        }
                    }
                },
            ) { innerPadding ->
                mainBody(Modifier.padding(innerPadding))
            }
        }
    }

    if (studyV2State.pendingInterruptedNavigation != null) {
        AlertDialog(
            onDismissRequest = { studyV2State.dismissPendingNavigation() },
            title = {
                Text("当前有任务正在进行")
            },
            text = {
                Text("打开新页面会中断正在进行的任务。如需回到原任务，请双击上方悬浮窗。")
            },
            dismissButton = {
                TextButton(onClick = { studyV2State.confirmForcePendingNavigation() }) {
                    Text("强制打开", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(onClick = { studyV2State.dismissPendingNavigation() }) {
                    Text("好的")
                }
            },
        )
    }

    if (showBingMap && uiUrl.isNotBlank()) {
        BingMapPickerSheet(
            apiBaseUrl = uiUrl,
            onDismiss = { PythonBackendManager.dismissBingMapPicker() },
            onRequestLocationPermission = onRequestLocationPermission,
        )
    }

    oauthUrl?.let { targetUrl ->
        OAuthWebViewDialog(
            url = targetUrl,
            onDismiss = { PythonBackendManager.dismissOAuthDialog() },
        )
    }

    pluginDialogTarget?.let { target ->
        CliPluginInstallDialog(
            target = target,
            onDismiss = { CliPluginManager.dismissInstallDialog() },
        )
    }

    LaunchedEffect(uiUrl, onboardingFullscreen) {
        if (uiUrl.isNotBlank() && !onboardingFullscreen) {
            kotlinx.coroutines.delay(1200L)
            AppUpdateChecker.checkAllInstalledUpdates(context, isAutoDaily = true)
        }
    }

    if (updateDialogState.visible && updateDialogState.items.isNotEmpty()) {
        AppUpdateSummaryDialog(
            items = updateDialogState.items,
            onUpdateItem = { item -> AppUpdateChecker.openUpdateItemDownload(context, item) },
            onIgnoreForever = { AppUpdateChecker.ignoreCurrentUpdateVersion(context) },
            onIgnoreToday = { AppUpdateChecker.temporarilyIgnoreToday(context) },
            onDismiss = { AppUpdateChecker.dismissUpdateDialog() },
            latestVersion = updateDialogState.latestVersion,
            latestSummary = updateDialogState.latestSummary,
        )
    }

    if (cameraQrState.active) {
        NativeCameraQrOverlay(
            statusText = cameraQrState.statusText,
            onDismiss = { AndroidCameraQrManager.dismissByUser() },
        )
    }

    // One-time brand-aware Live Updates / Island guide dialog (also triggered manually on Samsung)
    var showBrandLiveGuideDialog by remember { mutableStateOf(false) }
    val manualBrandGuideVisible by com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.manualGuideDialogVisible.collectAsState()
    LaunchedEffect(uiUrl, onboardingFullscreen) {
        if (uiUrl.isNotBlank() && !onboardingFullscreen) {
            kotlinx.coroutines.delay(900L)
            if (com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.shouldAutoPromptOnce(context)) {
                showBrandLiveGuideDialog = true
            }
        }
    }
    if (showBrandLiveGuideDialog || manualBrandGuideVisible) {
        val brandLiveInfo = com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.detectBrandInfo(context)
        val basicNotifOn = com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.areBasicNotificationsEnabled(context)
        val deviceModel = android.os.Build.MODEL.orEmpty().trim()
        val deviceTitle = if (deviceModel.isNotEmpty()) "${brandLiveInfo.brandLabel}（$deviceModel）" else brandLiveInfo.brandLabel
        val isSamsungGuideOnly = basicNotifOn && brandLiveInfo.brandKey == "samsung"
        val dialogTitle = if (!basicNotifOn) "开启通知权限" else "开启 ${brandLiveInfo.featureName}"
        val dialogBody = if (!basicNotifOn) {
            "检测到当前应用通知已关闭，建议开启通知以实时查看刷课、答题与签到进度。\n\n点击「去开启」将跳转到通知管理页。"
        } else {
            "检测到当前设备为 $deviceTitle。\n\n${brandLiveInfo.guideMessage}"
        }
        val dismissGuide = {
            com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.markAutoPromptDismissed(context)
            com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.dismissManualGuideDialog()
            showBrandLiveGuideDialog = false
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = dismissGuide,
            title = {
                Text(text = dialogTitle)
            },
            text = {
                Text(text = dialogBody)
            },
            dismissButton = if (isSamsungGuideOnly) {
                null
            } else {
                {
                    androidx.compose.material3.TextButton(onClick = dismissGuide) {
                        Text("暂不开启")
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        dismissGuide()
                        if (!isSamsungGuideOnly) {
                            onRequestLiveUpdatePermission()
                        }
                    },
                ) {
                    Text(if (isSamsungGuideOnly) "我知道了" else "去开启")
                }
            },
        )
    }
}

/** Trailing reserve that keeps the graphics-layer-shifted title clear of the right-hand action icons. */
private val TopBarTitleTrailingReserve = 40.dp

/** Minimum movement (px) of the ghost pill before the host is told about its new bounds. */
private const val GhostPillBoundsEpsilonPx = 1.5f

/**
 * Task status pill pinned at TopAppBar height: fast fade in/out in place, smooth spring slide when
 * switching between the centered (away) and right-aligned (on task page) positions.
 *
 * Isolation notes:
 * - Collects the high-frequency [PythonBackendManager.liveState] in its own scope, so the
 *   per-second countdown / progress ticks never recompose XxtCrackedScreen or the TopAppBar.
 * - The ghost-pill bounds live in a plain (non-State) slot. `onGloballyPositioned` fires on every
 *   layout pass, so storing its result in Compose State (and re-registering the handler from a
 *   State-keyed effect) created a recompose -> re-register feedback loop. The host is now notified
 *   only when the bounds moved by >= [GhostPillBoundsEpsilonPx] or the pill visibility flipped.
 */
@Composable
private fun TopBarTaskPill(
    isOnTaskPage: Boolean,
    onboardingFullscreen: Boolean,
    rightActionsReserveDp: Dp,
    snackbarHostState: SnackbarHostState,
    onGhostPillDoubleTap: () -> Unit,
    onRegisterGhostPillHandler: (bounds: Rect?, onDoubleTap: () -> Unit) -> Unit,
    onTitleReserveWidthChanged: (Dp) -> Unit,
    onTriggerSubmitClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val liveState by PythonBackendManager.liveState.collectAsState()
    val isPendingSubmit = !liveState.running && liveState.stage == "pending_submit"
    val isPostSolveBanner = isPendingSubmit || liveState.stage == "submitted"
    val isSubmitActionPill = isPendingSubmit && isOnTaskPage
    val topPillLabel = if (isSubmitActionPill) "提交" else liveState.compactPillLabel()
    val hasActiveTaskPill = !onboardingFullscreen && (liveState.running || liveState.needsAttention || isPostSolveBanner) && topPillLabel.isNotBlank()
    val showCenteredTopBarPill = hasActiveTaskPill && !isOnTaskPage
    var prevCenteredPill by remember { mutableStateOf(false) }
    LaunchedEffect(showCenteredTopBarPill) {
        if (showCenteredTopBarPill && !prevCenteredPill) {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                "任务仍在后台进行，双击上方悬浮窗可返回",
                duration = SnackbarDuration.Short,
            )
        }
        prevCenteredPill = showCenteredTopBarPill
    }

    // Show a one-time bottom reminder per pending_submit cycle:
    // - Immediately if the user is already on the WebPage/console screen when AI finishes filling;
    // - Deferred until the user double-taps the floating "待提交" pill back to the WebPage if away.
    var pendingSubmitSessionId by remember { mutableIntStateOf(0) }
    var lastNotifiedSubmitSessionId by remember { mutableIntStateOf(0) }
    var wasPendingSubmit by remember { mutableStateOf(false) }
    LaunchedEffect(isPendingSubmit) {
        if (isPendingSubmit && !wasPendingSubmit) {
            pendingSubmitSessionId++
        }
        wasPendingSubmit = isPendingSubmit
    }
    LaunchedEffect(isPendingSubmit, isOnTaskPage, pendingSubmitSessionId) {
        if (isPendingSubmit &&
            isOnTaskPage &&
            pendingSubmitSessionId > 0 &&
            lastNotifiedSubmitSessionId != pendingSubmitSessionId
        ) {
            lastNotifiedSubmitSessionId = pendingSubmitSessionId
            kotlinx.coroutines.delay(140L)
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                "已填完，核对无误后点右上角「提交」",
                duration = SnackbarDuration.Long,
            )
        }
    }

    var lastSubmitTapElapsedMs by remember { mutableStateOf(0L) }
    val handleSubmitPillClick: () -> Unit = {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastSubmitTapElapsedMs >= 1_200L) {
            lastSubmitTapElapsedMs = now
            onTriggerSubmitClick()
        }
    }

    val density = LocalDensity.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.dp
    val pillMaxWidthDp = (screenWidthDp / 2f - rightActionsReserveDp).coerceIn(76.dp, 168.dp)

    var topBarWidthPx by remember { mutableIntStateOf(0) }
    var pillWidthPx by remember { mutableIntStateOf(0) }

    // Ghost-pill bounds: register double-tap return ONLY when not in single-tap "提交" action mode.
    val shouldRegisterGhostDoubleTap = hasActiveTaskPill && !isSubmitActionPill
    val boundsSlot = remember { arrayOfNulls<Rect>(1) }
    val latestOnRegister by rememberUpdatedState(onRegisterGhostPillHandler)
    val latestDoubleTap by rememberUpdatedState(onGhostPillDoubleTap)
    DisposableEffect(shouldRegisterGhostDoubleTap) {
        if (shouldRegisterGhostDoubleTap) {
            latestOnRegister(boundsSlot[0]) { latestDoubleTap() }
        } else {
            latestOnRegister(null) {}
        }
        onDispose {
            latestOnRegister(null) {}
        }
    }

    val rightReservePx = with(density) { (rightActionsReserveDp + 6.dp).toPx() }
    val targetPillX = if (topBarWidthPx > 0 && pillWidthPx > 0) {
        if (isOnTaskPage) {
            // Right-aligned next to right icons, clamped so left edge stops at screen centerline (50%)
            (topBarWidthPx - rightReservePx - pillWidthPx).coerceAtLeast(topBarWidthPx / 2f)
        } else {
            // Horizontally centered at the exact same TopAppBar height
            ((topBarWidthPx - pillWidthPx) / 2f).coerceAtLeast(0f)
        }
    } else {
        0f
    }
    val pillXAnim = remember { Animatable(0f) }
    var pillPositioned by remember { mutableStateOf(false) }
    LaunchedEffect(hasActiveTaskPill, targetPillX, topBarWidthPx, pillWidthPx) {
        if (!hasActiveTaskPill) {
            kotlinx.coroutines.delay(110L)
            pillPositioned = false
            return@LaunchedEffect
        }
        if (topBarWidthPx > 0 && pillWidthPx > 0) {
            if (!pillPositioned) {
                pillXAnim.snapTo(targetPillX)
                pillPositioned = true
            } else {
                pillXAnim.animateTo(
                    targetValue = targetPillX,
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = 360f),
                )
            }
        }
    }

    // Keep the title row informed about the horizontal room the right-aligned pill needs.
    val titleReserve = if (isOnTaskPage && hasActiveTaskPill && pillWidthPx > 0) {
        with(density) { pillWidthPx.toDp() } + 8.dp
    } else {
        0.dp
    }
    SideEffect {
        onTitleReserveWidthChanged(titleReserve)
    }

    // Full-width wrapper only measures the top bar width; the pill itself stays CenterStart-aligned
    // inside it, exactly where it sat when it was a direct child of the top bar Box.
    Box(
        modifier = modifier.onSizeChanged { topBarWidthPx = it.width },
    ) {
        AnimatedVisibility(
            visible = hasActiveTaskPill,
            enter = fadeIn(tween(durationMillis = 110, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(durationMillis = 90, easing = FastOutSlowInEasing)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .statusBarsPadding()
                .graphicsLayer {
                    translationX = pillXAnim.value
                    alpha = if (pillPositioned) 1f else 0f
                }
                .widthIn(max = pillMaxWidthDp)
                .onSizeChanged { pillWidthPx = it.width }
                .onGloballyPositioned { coordinates ->
                    val newBounds = coordinates.boundsInWindow()
                    val oldBounds = boundsSlot[0]
                    val moved = oldBounds == null ||
                        abs(oldBounds.left - newBounds.left) >= GhostPillBoundsEpsilonPx ||
                        abs(oldBounds.top - newBounds.top) >= GhostPillBoundsEpsilonPx ||
                        abs(oldBounds.right - newBounds.right) >= GhostPillBoundsEpsilonPx ||
                        abs(oldBounds.bottom - newBounds.bottom) >= GhostPillBoundsEpsilonPx
                    if (!moved) return@onGloballyPositioned
                    boundsSlot[0] = newBounds
                    if (shouldRegisterGhostDoubleTap) {
                        latestOnRegister(newBounds) { latestDoubleTap() }
                    }
                },
        ) {
            GeminiStatusPill(
                statusLabel = topPillLabel,
                showGlow = !isSubmitActionPill && liveState.shouldShowGeminiGlow(),
                compact = true,
                isSubmitAction = isSubmitActionPill,
                onClick = if (isSubmitActionPill) handleSubmitPillClick else null,
            )
        }
    }
}

@Composable
private fun ModalScrimLockContainer(
    locked: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val blurRadius by animateDpAsState(
        targetValue = if (locked) 8.dp else 0.dp,
        animationSpec = tween(180),
        label = "modalBarBlur",
    )
    val scrimAlpha by animateFloatAsState(
        targetValue = if (locked) 0.48f else 0f,
        animationSpec = tween(180),
        label = "modalBarScrim",
    )
    Box(modifier = modifier) {
        Box(
            modifier = if (blurRadius > 0.dp) Modifier.blur(blurRadius) else Modifier,
        ) {
            content()
        }
        if (locked || scrimAlpha > 0.005f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
                    .then(
                        if (locked) {
                            Modifier.pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            )
        }
    }
}

@Composable
private fun BackendOrContent(
    initError: String?,
    uiUrl: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier) {
        when {
            initError != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = initError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            uiUrl.isBlank() -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text(
                            text = "正在初始化跨端 Python 内核与共享前端...",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
            }
            else -> content()
        }
    }
}
