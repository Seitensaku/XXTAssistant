package com.xxtcracked.mobile.plugin.exam

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

object ExamAutoSolverCoordinator {

    private const val TAG = "ExamAutoSolver"
    private const val MAX_AUTO_QUESTIONS = 200
    private const val CAPTURE_HIDE_DELAY_MS = 120L
    private const val PAGE_CHANGE_TIMEOUT_MS = 3500L
    private const val PAGE_CHANGE_POLL_MS = 250L
    private const val PAGE_CHANGE_SETTLE_MS = 750L
    private const val MID_LOAD_RETRY_DELAY_MS = 1200L
    private const val OPTION_PREVIEW_CHECK_DELAY_MS = 240L

    private val OPTION_PREFIX_REGEX = Regex("^[A-Fa-f](?:[.\\s、)）:]|$)")
    private val JUDGE_OPTION_REGEX = Regex("^[对错√×](?:[.\\s、)）:]|$)")

    private val NAVIGATION_IGNORE_KEYWORDS = listOf(
        "下一题",
        "上一题",
        "答题卡",
        "交卷",
        "提交",
        "收藏",
        "标记",
    )

    private val EXAM_ANCHOR_KEYWORDS = listOf(
        "下一题",
        "上一题",
        "答题卡",
    )

    private val IMAGE_PREVIEW_KEYWORDS = listOf(
        "保存图片",
        "查看原图",
        "原图",
        "关闭预览",
    )

    private val MID_LOAD_KEYWORDS = listOf(
        "未加载",
        "加载中",
        "尚未加载",
    )

    private val FORBIDDEN_SUBMIT_KEYWORDS = listOf(
        "交卷",
        "提交试卷",
        "确认提交",
        "提交答卷",
    )

    private val NON_FILLABLE_QUESTION_MARKERS = listOf(
        "计算",
        "证明",
        "简答",
        "解答",
        "论述",
        "问答",
        "应用",
        "主观",
        "材料",
        "作文",
        "分析",
        "综合",
        "编程",
    )

    private val AUTO_FILLABLE_QUESTION_MARKERS = listOf(
        "单选",
        "多选",
        "判断",
        "填空",
        "选择",
        "是非",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(SolverUiState())
    val state: StateFlow<SolverUiState> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var pendingActions: List<SolveAction> = emptyList()

    @Volatile
    private var pendingNodes: List<UiNodeInfo> = emptyList()

    @Volatile
    private var pendingQuestionType: String = ""

    fun startSingle(context: Context) {
        startInternal(context.applicationContext, autoMode = false)
    }

    fun startAuto(context: Context) {
        startInternal(context.applicationContext, autoMode = true)
    }

    fun applyPendingActions(context: Context) {
        val appContext = context.applicationContext
        if (activeJob?.isActive == true) {
            return
        }
        val actions = pendingActions
        val nodes = pendingNodes
        if (actions.isEmpty() || nodes.isEmpty()) {
            return
        }

        activeJob = scope.launch {
            val service = ExamAccessibilityService.awaitConnected(appContext, 1500L)
            if (service == null) {
                val sysEnabled = ExamAccessibilityService.isEnabledInSystemSettings(appContext)
                val errState = _state.value.copy(
                    running = false,
                    autoMode = false,
                    statusText = if (sysEnabled) "无障碍连接已断开" else "无障碍服务未开启",
                    errorText = if (sysEnabled) {
                        "系统开关已开但服务未绑定，请到系统无障碍中关闭再重新开启一次"
                    } else {
                        "请先在配置向导中开启无障碍服务"
                    },
                )
                publishState(appContext, errState)
                activeJob = null
                return@launch
            }

            val snapshotState = _state.value
            var solvedCount = snapshotState.solvedCount
            var finalStatus = "已填入本题答案"
            var finalError = ""

            clearPendingActions()
            publishState(
                appContext,
                snapshotState.copy(
                    running = true,
                    autoMode = false,
                    statusText = "正在填入本题答案...",
                    errorText = "",
                    canApplyPendingActions = false,
                ),
            )

            try {
                val execResult = executeActions(service, actions, nodes)
                if (execResult.ranFillAction) {
                    service.dismissSoftKeyboardIfVisible()
                }
                if (execResult.hitSubmitGuard) {
                    finalStatus = "安全拦截：已阻止点击交卷按钮"
                } else if (execResult.executedCount > 0) {
                    solvedCount++
                    finalStatus = "已填入本题答案"
                } else {
                    finalStatus = "未执行有效填入操作"
                }
            } catch (_: CancellationException) {
                finalStatus = "已停止"
            } catch (t: Throwable) {
                finalStatus = "填入异常"
                finalError = t.message ?: t.javaClass.simpleName
            } finally {
                withContext(NonCancellable) {
                    ExamAccessibilityService.instance?.setSoftKeyboardHidden(false)
                    withContext(Dispatchers.Main.immediate) {
                        ExamOverlayController.setTemporarilyHidden(false)
                    }
                    val doneState = _state.value.copy(
                        running = false,
                        autoMode = false,
                        statusText = finalStatus,
                        solvedCount = solvedCount,
                        errorText = finalError,
                        canApplyPendingActions = false,
                    )
                    publishState(appContext, doneState)
                }
                activeJob = null
            }
        }
    }

    fun stop() {
        activeJob?.cancel()
        activeJob = null
        ExamAccessibilityService.instance?.setSoftKeyboardHidden(false)
        val current = _state.value
        if (current.running) {
            val stopped = current.copy(
                running = false,
                autoMode = false,
                statusText = "已停止",
            )
            _state.value = stopped
            scope.launch(Dispatchers.Main.immediate) {
                ExamOverlayController.updateState(stopped)
            }
        }
    }

    private fun clearPendingActions() {
        pendingActions = emptyList()
        pendingNodes = emptyList()
        pendingQuestionType = ""
    }

    private fun isAutoFillableQuestionType(qType: String): Boolean {
        val normalized = qType.trim()
        if (normalized.isEmpty()) return false
        if (NON_FILLABLE_QUESTION_MARKERS.any { normalized.contains(it) }) return false
        return AUTO_FILLABLE_QUESTION_MARKERS.any { normalized.contains(it) }
    }

    private fun startInternal(appContext: Context, autoMode: Boolean) {
        if (activeJob?.isActive == true) {
            return
        }

        activeJob = scope.launch {
            val initialService = ExamAccessibilityService.awaitConnected(appContext, 1500L)
            if (initialService == null) {
                val sysEnabled = ExamAccessibilityService.isEnabledInSystemSettings(appContext)
                val errState = _state.value.copy(
                    running = false,
                    autoMode = false,
                    statusText = if (sysEnabled) "无障碍连接已断开" else "无障碍服务未开启",
                    errorText = if (sysEnabled) {
                        "系统开关已开但服务未绑定，请到系统无障碍中关闭再重新开启一次"
                    } else {
                        "请先在配置向导中开启无障碍服务"
                    },
                )
                publishState(appContext, errState)
                activeJob = null
                return@launch
            }

            var solvedCount = if (autoMode) 0 else _state.value.solvedCount
            var lastSummary = ""
            var lastExplanation = ""
            var finalStatus = "已完成"
            var finalError = ""
            var finalCanApply = false
            var finalManualRequired = false
            var shouldExpandExplanation = false
            var previousSignature: String? = null
            var identicalScreenCount = 0

            clearPendingActions()

            try {
                val modeLabel = if (autoMode) "全自动作答" else "单题识别"
                publishState(
                    appContext,
                    SolverUiState(
                        running = true,
                        autoMode = autoMode,
                        statusText = "${modeLabel}启动中...",
                        lastSummary = "",
                        lastExplanation = "",
                        solvedCount = solvedCount,
                        errorText = "",
                        canApplyPendingActions = false,
                        manualRequired = false,
                    ),
                )

                val maxSteps = if (autoMode) MAX_AUTO_QUESTIONS else 1
                val modeStr = if (autoMode) "auto" else "single"

                for (step in 1..maxSteps) {
                    if (!currentCoroutineContext().isActive) break

                    val service = ExamAccessibilityService.instance
                    if (service == null) {
                        finalStatus = "无障碍服务已断开"
                        finalError = "无障碍服务连接中断，请重新开启"
                        break
                    }

                    var attempt = captureAndSolveOnce(appContext, service, modeStr, step, autoMode)
                    if (!currentCoroutineContext().isActive) break

                    if (attempt.emptyNodes) {
                        finalStatus = "未检测到界面节点"
                        finalError = "请确保学习通答题页面处于前台"
                        break
                    }

                    if (autoMode && previousSignature != null && attempt.signature == previousSignature) {
                        identicalScreenCount++
                        if (identicalScreenCount >= 1) {
                            finalStatus = "页面内容未变化，已停止"
                            break
                        }
                    } else {
                        identicalScreenCount = 0
                    }
                    previousSignature = attempt.signature

                    var resp = attempt.response ?: break
                    if (!resp.ok) {
                        finalStatus = "识别失败"
                        finalError = resp.error.ifBlank { "后端返回未知错误" }
                        break
                    }

                    if (autoMode && isMidLoadResponse(resp)) {
                        Log.i(TAG, "Step $step looks mid-load (summary=${resp.summary}); retrying after ${MID_LOAD_RETRY_DELAY_MS}ms")
                        publishState(
                            appContext,
                            _state.value.copy(statusText = "第 $step 题页面加载中，稍候重试..."),
                        )
                        delay(MID_LOAD_RETRY_DELAY_MS)
                        if (!currentCoroutineContext().isActive) break

                        val retryAttempt = captureAndSolveOnce(appContext, service, modeStr, step, autoMode)
                        if (!currentCoroutineContext().isActive) break
                        if (retryAttempt.emptyNodes) {
                            finalStatus = "未检测到界面节点"
                            finalError = "请确保学习通答题页面处于前台"
                            break
                        }
                        val retryResp = retryAttempt.response ?: break
                        if (!retryResp.ok) {
                            finalStatus = "识别失败"
                            finalError = retryResp.error.ifBlank { "后端返回未知错误" }
                            break
                        }
                        attempt = retryAttempt
                        resp = retryResp
                        previousSignature = retryAttempt.signature
                        identicalScreenCount = 0
                    }

                    val nodes = attempt.nodes
                    val nodeMap = nodes.associateBy { it.id }

                    val isNonQuestion = resp.questionType.contains("非答题")
                    val manualRequired = resp.manualRequired ||
                        (resp.questionType.isNotBlank() && !isNonQuestion && !isAutoFillableQuestionType(resp.questionType))

                    if (!autoMode) {
                        // Single-question mode: NEVER auto-execute actions; display explanation + optional 1-tap apply.
                        val safePending = if (manualRequired) {
                            emptyList()
                        } else {
                            resp.actions.filter { action ->
                                val target = nodeMap[action.nodeId]
                                target == null || !isForbiddenSubmitNode(target)
                            }
                        }

                        lastExplanation = resp.explanation.trim().ifBlank { resp.summary.trim() }
                        lastSummary = resp.summary.ifBlank {
                            if (resp.questionType.isNotBlank()) resp.questionType else "识别完成"
                        }
                        finalManualRequired = manualRequired
                        if (!manualRequired && safePending.isNotEmpty()) {
                            pendingActions = safePending
                            pendingNodes = nodes
                            pendingQuestionType = resp.questionType
                            finalCanApply = true
                            finalStatus = "识别完成（可点下方「一键填入本题」）"
                        } else {
                            clearPendingActions()
                            finalCanApply = false
                            finalStatus = if (manualRequired) {
                                "${resp.questionType.ifBlank { "计算/主观题" }}：仅展示解析（不自动填）"
                            } else {
                                resp.summary.ifBlank { "识别完成" }
                            }
                        }
                        shouldExpandExplanation = true
                        break
                    }

                    // Auto mode: pause cleanly and show explanation if subjective/calculation question encountered.
                    if (manualRequired) {
                        clearPendingActions()
                        finalCanApply = false
                        finalManualRequired = true
                        lastExplanation = resp.explanation.trim().ifBlank { resp.summary.trim() }
                        lastSummary = resp.summary.ifBlank {
                            resp.questionType.ifBlank { "计算/主观题" }
                        }
                        finalStatus = "遇到${resp.questionType.ifBlank { "计算/主观题" }}，已暂停并展示解析"
                        shouldExpandExplanation = true
                        break
                    }

                    finalManualRequired = false
                    finalCanApply = false
                    clearPendingActions()

                    val execResult = executeActions(service, resp.actions, nodes)
                    if (execResult.hitSubmitGuard) {
                        finalStatus = "安全拦截：已阻止点击交卷按钮"
                        break
                    }

                    val didExecute = resp.actions.isNotEmpty() && execResult.executedCount > 0
                    if (didExecute) {
                        solvedCount++
                    }
                    lastSummary = resp.summary.ifBlank {
                        when {
                            resp.questionType.isNotBlank() -> "已完成 (${resp.questionType})"
                            didExecute -> "已完成第 $solvedCount 题"
                            else -> "未执行操作"
                        }
                    }
                    lastExplanation = resp.explanation.trim()
                    finalStatus = lastSummary

                    publishState(
                        appContext,
                        _state.value.copy(
                            solvedCount = solvedCount,
                            lastSummary = lastSummary,
                            lastExplanation = lastExplanation,
                            statusText = lastSummary,
                            canApplyPendingActions = false,
                            manualRequired = false,
                        ),
                    )

                    if (resp.isLastQuestion) {
                        finalStatus = "已到最后一题，请人工核对后交卷"
                        break
                    }

                    val nextId = resp.nextNodeId
                    if (nextId == null) {
                        finalStatus = "未检测到下一题按钮，已停止"
                        break
                    }

                    val nextNodeInitial = nodeMap[nextId]
                    if (nextNodeInitial == null) {
                        finalStatus = "下一题节点失效，已停止"
                        break
                    }

                    if (isForbiddenSubmitNode(nextNodeInitial)) {
                        finalStatus = "安全拦截：已到达提交按钮，请人工交卷"
                        break
                    }

                    val nextNode: UiNodeInfo
                    val beforeNextNodes: List<UiNodeInfo>
                    if (execResult.ranFillAction) {
                        service.dismissSoftKeyboardIfVisible()
                        beforeNextNodes = service.snapshotVisibleNodes()
                        nextNode = resolveFreshNextNode(nextNodeInitial, beforeNextNodes)
                        if (isForbiddenSubmitNode(nextNode)) {
                            finalStatus = "安全拦截：已到达提交按钮，请人工交卷"
                            break
                        }
                    } else {
                        beforeNextNodes = service.snapshotVisibleNodes()
                        nextNode = nextNodeInitial
                    }

                    val beforeNextSignature = buildScreenSignature(beforeNextNodes)
                    publishState(
                        appContext,
                        _state.value.copy(statusText = "切换下一题..."),
                    )

                    val clickedNext = service.clickRect(
                        nextNode.left,
                        nextNode.top,
                        nextNode.right,
                        nextNode.bottom,
                    )
                    if (!clickedNext) {
                        finalStatus = "点击下一题失败，已停止"
                        break
                    }

                    val pageChanged = waitForPageChange(service, beforeNextSignature)
                    if (!pageChanged) {
                        finalStatus = "翻页后界面未变化，已停止"
                        break
                    }

                    delay(250L)
                }
            } catch (_: CancellationException) {
                finalStatus = "已停止"
            } catch (t: Throwable) {
                finalStatus = "运行异常"
                finalError = t.message ?: t.javaClass.simpleName
            } finally {
                withContext(NonCancellable) {
                    ExamAccessibilityService.instance?.setSoftKeyboardHidden(false)
                    withContext(Dispatchers.Main.immediate) {
                        ExamOverlayController.setTemporarilyHidden(false)
                    }
                    val doneState = SolverUiState(
                        running = false,
                        autoMode = false,
                        statusText = finalStatus,
                        lastSummary = lastSummary,
                        lastExplanation = lastExplanation,
                        solvedCount = solvedCount,
                        errorText = finalError,
                        canApplyPendingActions = finalCanApply,
                        manualRequired = finalManualRequired,
                    )
                    publishState(appContext, doneState)
                    if (shouldExpandExplanation) {
                        withContext(Dispatchers.Main.immediate) {
                            if (!autoMode) {
                                ExamOverlayController.notifySingleResultReady()
                            } else {
                                ExamOverlayController.expandForExplanation()
                            }
                        }
                    }
                }
                activeJob = null
            }
        }
    }

    private data class ActionExecResult(
        val hitSubmitGuard: Boolean,
        val executedCount: Int,
        val ranFillAction: Boolean,
    )

    private suspend fun executeActions(
        service: ExamAccessibilityService,
        actions: List<SolveAction>,
        nodes: List<UiNodeInfo>,
    ): ActionExecResult {
        val nodeMap = nodes.associateBy { it.id }
        val (screenW, screenH) = service.getScreenBounds()
        var hitSubmitGuard = false
        var executedCount = 0
        var ranFillAction = false

        for (action in actions) {
            if (!currentCoroutineContext().isActive) break
            val targetNode = nodeMap[action.nodeId]

            when (action.type.lowercase()) {
                "click" -> {
                    if (targetNode == null) continue
                    if (isForbiddenSubmitNode(targetNode)) {
                        hitSubmitGuard = true
                        break
                    }
                    if (isChoiceOptionNode(targetNode, screenW, screenH)) {
                        if (clickOptionSafely(service, targetNode, nodes, screenW, screenH)) {
                            executedCount++
                        }
                        delay(Random.nextLong(60L, 140L))
                        continue
                    } else if (service.clickRect(
                            targetNode.left,
                            targetNode.top,
                            targetNode.right,
                            targetNode.bottom,
                        )
                    ) {
                        executedCount++
                    }
                }

                "fill", "input", "type" -> {
                    if (targetNode == null) continue
                    if (isForbiddenSubmitNode(targetNode)) {
                        hitSubmitGuard = true
                        break
                    }
                    ranFillAction = true
                    if (service.fillNodeById(action.nodeId, action.text)) {
                        executedCount++
                    }
                }

                "scroll", "scroll_down" -> {
                    if (service.scrollDown()) {
                        executedCount++
                    }
                }
            }

            delay(Random.nextLong(180L, 351L))
        }

        return ActionExecResult(
            hitSubmitGuard = hitSubmitGuard,
            executedCount = executedCount,
            ranFillAction = ranFillAction,
        )
    }

    private suspend fun captureCleanFrame(service: ExamAccessibilityService): Bitmap? {
        val canUseA11yShot = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val canUseMediaProjection = ExamScreenCaptureHolder.isReady()
        if (!canUseA11yShot && !canUseMediaProjection) {
            return null
        }

        withContext(Dispatchers.Main.immediate) {
            ExamOverlayController.setTemporarilyHidden(true)
        }
        return try {
            delay(CAPTURE_HIDE_DELAY_MS)
            if (canUseA11yShot) {
                val a11yBmp = service.takeScreenshotBitmap()
                if (a11yBmp != null) {
                    ExamScreenCaptureHolder.lastGeometry = null
                    Log.i(TAG, "Captured frame via AccessibilityService.takeScreenshot (${a11yBmp.width}x${a11yBmp.height})")
                    return a11yBmp
                }
            }
            if (ExamScreenCaptureHolder.isReady()) {
                val mpBmp = ExamScreenCaptureHolder.captureFrame()
                if (mpBmp != null) {
                    Log.i(TAG, "Captured frame via MediaProjection fallback (${mpBmp.width}x${mpBmp.height})")
                }
                mpBmp
            } else {
                null
            }
        } finally {
            withContext(Dispatchers.Main.immediate + NonCancellable) {
                ExamOverlayController.setTemporarilyHidden(false)
            }
        }
    }

    private data class SolveAttemptResult(
        val nodes: List<UiNodeInfo>,
        val signature: String,
        val response: SolveResponse?,
        val emptyNodes: Boolean = false,
    )

    private suspend fun captureAndSolveOnce(
        appContext: Context,
        service: ExamAccessibilityService,
        modeStr: String,
        step: Int,
        autoMode: Boolean,
    ): SolveAttemptResult {
        publishState(
            appContext,
            _state.value.copy(
                running = true,
                autoMode = autoMode,
                statusText = if (autoMode) "第 $step 题：采集中..." else "采集中...",
                errorText = "",
            ),
        )

        val bitmap = captureCleanFrame(service)
        val nodes = service.snapshotVisibleNodes()

        if (nodes.isEmpty()) {
            bitmap?.recycle()
            return SolveAttemptResult(emptyList(), "", null, emptyNodes = true)
        }

        val imageB64 = try {
            if (bitmap != null) {
                ExamSomAnnotator.annotateToJpegBase64(bitmap, nodes)
            } else {
                ""
            }
        } finally {
            bitmap?.recycle()
        }

        publishState(
            appContext,
            _state.value.copy(
                statusText = if (imageB64.isNotEmpty()) {
                    "AI 识别作答中..."
                } else {
                    "无截图回退，节点识别中..."
                },
            ),
        )

        val resp = ExamBackendClient.solve(appContext, imageB64, nodes, modeStr)
        return SolveAttemptResult(
            nodes = nodes,
            signature = buildScreenSignature(nodes),
            response = resp,
        )
    }

    private fun isMidLoadResponse(resp: SolveResponse): Boolean {
        if (resp.actions.isNotEmpty()) return false
        if (resp.nextNodeId == null && !resp.isLastQuestion) return true
        return MID_LOAD_KEYWORDS.any { keyword -> resp.summary.contains(keyword) }
    }

    private suspend fun waitForPageChange(
        service: ExamAccessibilityService,
        beforeSignature: String,
    ): Boolean {
        val startMs = System.currentTimeMillis()
        while (System.currentTimeMillis() - startMs < PAGE_CHANGE_TIMEOUT_MS) {
            if (!currentCoroutineContext().isActive) return false
            delay(PAGE_CHANGE_POLL_MS)
            val currentNodes = service.snapshotVisibleNodes()
            if (currentNodes.isNotEmpty() && buildScreenSignature(currentNodes) != beforeSignature) {
                delay(PAGE_CHANGE_SETTLE_MS)
                return true
            }
        }
        return false
    }

    private data class SafeOptionClickPlan(
        val safeX: Float,
        val safeY: Float,
        val retryX: Float,
    )

    private fun isChoiceOptionNode(
        node: UiNodeInfo,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val combined = "${node.text} ${node.contentDesc}".trim()
        if (NAVIGATION_IGNORE_KEYWORDS.any { combined.contains(it) }) {
            return false
        }
        val textTrim = node.text.trim()
        val descTrim = node.contentDesc.trim()
        if (OPTION_PREFIX_REGEX.containsMatchIn(textTrim) ||
            OPTION_PREFIX_REGEX.containsMatchIn(descTrim) ||
            JUDGE_OPTION_REGEX.containsMatchIn(textTrim) ||
            JUDGE_OPTION_REGEX.containsMatchIn(descTrim)
        ) {
            return true
        }
        val isImageNode = node.className.contains("Image", ignoreCase = true)
        val width = node.right - node.left
        val height = node.bottom - node.top
        if (isImageNode &&
            screenHeight > 0 &&
            node.top > (screenHeight * 0.12f).toInt() &&
            node.bottom < (screenHeight * 0.90f).toInt() &&
            width >= 40
        ) {
            return true
        }
        if (screenWidth > 0 &&
            screenHeight > 0 &&
            width > (screenWidth * 0.45f).toInt() &&
            height in 36 until (screenHeight * 0.45f).toInt()
        ) {
            return true
        }
        return false
    }

    private fun computeSafeOptionClick(
        targetNode: UiNodeInfo,
        allNodes: List<UiNodeInfo>,
        screenWidth: Int,
    ): SafeOptionClickPlan {
        val isImageNode = targetNode.className.contains("Image", ignoreCase = true)
        val startsFarRight = screenWidth > 0 && targetNode.left > (screenWidth * 0.18f).toInt()

        var rowNode: UiNodeInfo? = null
        var letterNode: UiNodeInfo? = null

        if (isImageNode || startsFarRight) {
            val sameRowCandidates = allNodes.filter { cand ->
                verticalOverlapRatio(targetNode, cand) > 0.40f
            }
            letterNode = sameRowCandidates
                .filter { cand ->
                    val t = cand.text.trim()
                    val d = cand.contentDesc.trim()
                    OPTION_PREFIX_REGEX.containsMatchIn(t) ||
                        OPTION_PREFIX_REGEX.containsMatchIn(d) ||
                        JUDGE_OPTION_REGEX.containsMatchIn(t) ||
                        JUDGE_OPTION_REGEX.containsMatchIn(d)
                }
                .minByOrNull { it.left }

            val anchorForRow = letterNode ?: targetNode
            rowNode = sameRowCandidates
                .filter { cand ->
                    val w = cand.right - cand.left
                    w > 350 &&
                        cand.left <= anchorForRow.left &&
                        cand.right >= targetNode.right - 20 &&
                        !isForbiddenSubmitNode(cand)
                }
                .minByOrNull { (it.right - it.left) }
        } else {
            val t = targetNode.text.trim()
            val d = targetNode.contentDesc.trim()
            val targetIsLetter = OPTION_PREFIX_REGEX.containsMatchIn(t) ||
                OPTION_PREFIX_REGEX.containsMatchIn(d) ||
                JUDGE_OPTION_REGEX.containsMatchIn(t) ||
                JUDGE_OPTION_REGEX.containsMatchIn(d)
            if (targetIsLetter) {
                letterNode = targetNode
                rowNode = allNodes
                    .filter { cand ->
                        cand.id != targetNode.id &&
                            verticalOverlapRatio(targetNode, cand) > 0.40f &&
                            (cand.right - cand.left) > 350 &&
                            cand.left < targetNode.left &&
                            cand.right >= targetNode.right
                    }
                    .minByOrNull { (it.right - it.left) }
            } else if ((targetNode.right - targetNode.left) > 350) {
                rowNode = targetNode
                letterNode = allNodes
                    .filter { cand ->
                        cand.id != targetNode.id &&
                            verticalOverlapRatio(targetNode, cand) > 0.40f &&
                            cand.left >= targetNode.left &&
                            cand.right <= targetNode.right &&
                            (OPTION_PREFIX_REGEX.containsMatchIn(cand.text.trim()) ||
                                OPTION_PREFIX_REGEX.containsMatchIn(cand.contentDesc.trim()) ||
                                JUDGE_OPTION_REGEX.containsMatchIn(cand.text.trim()) ||
                                JUDGE_OPTION_REGEX.containsMatchIn(cand.contentDesc.trim()))
                    }
                    .minByOrNull { it.left }
            }
        }

        val yRef = rowNode ?: letterNode ?: targetNode
        val safeY = ((yRef.top + yRef.bottom) / 2f).coerceAtLeast(1f)

        val safeX: Float
        val retryX: Float
        when {
            rowNode != null && letterNode != null && rowNode.left < letterNode.left -> {
                val midX = (rowNode.left + letterNode.left) / 2f
                safeX = max(rowNode.left + 12f, min(midX, letterNode.left - 16f))
                retryX = max(22f, rowNode.left + 10f)
            }

            rowNode != null && (rowNode.right - rowNode.left) > 350 -> {
                val widthF = (rowNode.right - rowNode.left).toFloat()
                safeX = rowNode.left + min(24f, widthF * 0.05f)
                retryX = max(22f, rowNode.left + 10f)
            }

            (targetNode.right - targetNode.left) > 350 && !isImageNode -> {
                val widthF = (targetNode.right - targetNode.left).toFloat()
                safeX = targetNode.left + min(24f, widthF * 0.05f)
                retryX = max(22f, targetNode.left + 10f)
            }

            letterNode != null -> {
                safeX = max(20f, letterNode.left - 12f)
                retryX = max(22f, min(safeX - 6f, letterNode.left - 18f))
            }

            else -> {
                // Fallback for image node with no detected letter/row: click far-left margin of that row.
                val fallbackMargin = if (screenWidth > 0) min(42f, screenWidth * 0.04f) else 28f
                safeX = max(22f, min(targetNode.left - 16f, fallbackMargin))
                retryX = 22f
            }
        }

        return SafeOptionClickPlan(safeX = safeX, safeY = safeY, retryX = retryX)
    }

    private suspend fun clickOptionSafely(
        service: ExamAccessibilityService,
        targetNode: UiNodeInfo,
        beforeNodes: List<UiNodeInfo>,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val plan = computeSafeOptionClick(targetNode, beforeNodes, screenWidth)
        Log.i(
            TAG,
            "Safe option click node=${targetNode.id} at (${plan.safeX.toInt()}, ${plan.safeY.toInt()}) " +
                "from [${targetNode.left},${targetNode.top},${targetNode.right},${targetNode.bottom}]",
        )

        val clicked = service.clickPoint(plan.safeX, plan.safeY)
        delay(OPTION_PREVIEW_CHECK_DELAY_MS)

        val afterNodes = service.snapshotVisibleNodes()
        if (!isImagePreviewOpened(beforeNodes, afterNodes)) {
            return clicked
        }

        Log.w(TAG, "Image preview detected after option click; dismissing and retrying far-left margin")
        service.dismissOverlayBack()
        delay(380L)

        val recoveredNodes = service.snapshotVisibleNodes()
        if (hasExamAnchors(beforeNodes) && !hasExamAnchors(recoveredNodes)) {
            service.clickPoint(screenWidth / 2f, screenHeight / 2f)
            delay(300L)
        }

        val retryClicked = service.clickPoint(plan.retryX, plan.safeY)
        delay(OPTION_PREVIEW_CHECK_DELAY_MS)
        return retryClicked || clicked
    }

    private fun verticalOverlapRatio(a: UiNodeInfo, b: UiNodeInfo): Float {
        val overlap = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (overlap <= 0) return 0f
        val minH = min(a.bottom - a.top, b.bottom - b.top)
        if (minH <= 0) return 0f
        return overlap.toFloat() / minH.toFloat()
    }

    private fun hasExamAnchors(nodes: List<UiNodeInfo>): Boolean =
        nodes.any { node ->
            val combined = "${node.text} ${node.contentDesc}"
            EXAM_ANCHOR_KEYWORDS.any { combined.contains(it) }
        }

    private fun isImagePreviewOpened(
        beforeNodes: List<UiNodeInfo>,
        afterNodes: List<UiNodeInfo>,
    ): Boolean {
        val beforeCues = beforeNodes.flatMapTo(HashSet()) { node ->
            val combined = "${node.text} ${node.contentDesc}"
            IMAGE_PREVIEW_KEYWORDS.filter { combined.contains(it) }
        }
        val hasNewPreviewCue = afterNodes.any { node ->
            val combined = "${node.text} ${node.contentDesc}"
            IMAGE_PREVIEW_KEYWORDS.any { cue -> combined.contains(cue) && cue !in beforeCues }
        }
        if (hasNewPreviewCue) return true

        val hadAnchors = hasExamAnchors(beforeNodes)
        val stillHasAnchors = hasExamAnchors(afterNodes)
        val visibleTextCount = afterNodes.count { it.text.isNotBlank() || it.contentDesc.isNotBlank() }
        return hadAnchors && !stillHasAnchors && visibleTextCount <= 4
    }

    private fun resolveFreshNextNode(
        original: UiNodeInfo,
        refreshedNodes: List<UiNodeInfo>,
    ): UiNodeInfo {
        if (refreshedNodes.isEmpty()) return original
        val origText = original.text.trim()
        val origDesc = original.contentDesc.trim()

        if (origText.isNotEmpty()) {
            val exact = refreshedNodes.filter { it.text.trim() == origText }
            if (exact.isNotEmpty()) {
                return exact.firstOrNull { it.clickable } ?: exact.first()
            }
        }
        if (origDesc.isNotEmpty()) {
            val exactDesc = refreshedNodes.filter { it.contentDesc.trim() == origDesc }
            if (exactDesc.isNotEmpty()) {
                return exactDesc.firstOrNull { it.clickable } ?: exactDesc.first()
            }
        }
        if (origText.isNotEmpty()) {
            val partial = refreshedNodes.filter { it.text.contains(origText) }
            if (partial.isNotEmpty()) {
                return partial.firstOrNull { it.clickable } ?: partial.first()
            }
        }
        return original
    }

    private fun isForbiddenSubmitNode(node: UiNodeInfo): Boolean {
        val combined = "${node.text} ${node.contentDesc}"
        return FORBIDDEN_SUBMIT_KEYWORDS.any { keyword -> combined.contains(keyword) }
    }

    private fun buildScreenSignature(nodes: List<UiNodeInfo>): String {
        if (nodes.isEmpty()) return ""
        return nodes.take(40).joinToString(separator = "|") { node ->
            "${node.text}#${node.contentDesc}#${node.left},${node.top},${node.right},${node.bottom}"
        }
    }

    private fun publishState(appContext: Context, newState: SolverUiState) {
        _state.value = newState
        scope.launch(Dispatchers.Main.immediate) {
            ExamOverlayController.updateState(newState)
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                ExamBackendClient.postTelemetry(appContext, newState)
            }
        }
    }
}
