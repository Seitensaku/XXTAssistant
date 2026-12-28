package com.xxtcracked.mobile.plugin.exam

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.ByteArrayOutputStream

/**
 * Scan -> Batch AI (reusing main app's ai_engine batching) -> Unified Fill Back
 * auto-solver for the official Chaoxing Android App via pure Accessibility (zero floating overlay).
 *
 * Strictly forbids clicking submit/preview buttons; stops immediately after filling the last question.
 */
object ExamBatchAutoSolver {

    private const val TAG = "ExamBatchAutoSolver"
    private const val MAX_EXAM_QUESTIONS = 120
    private const val BATCH_POLL_INTERVAL_MS = 1400L
    private const val BATCH_POLL_MAX_WAIT_MS = 10 * 60 * 1000L
    private const val BATCH_POLL_MAX_TRANSIENT_ERRORS = 5
    private const val SECURITY_WAIT_MAX_MS = 3 * 60 * 1000L
    private const val WEAK_NET_LOADING_MAX_MS = 12_000L

    private val QUESTION_NUM_REGEX = Regex("^(\\d{1,3})\\s*[.。、]?$")
    private val PROGRESS_HEADER_REGEX = Regex("^(\\d{1,3})\\s*/\\s*(\\d{1,3})$")
    private val SECTION_TYPE_REGEX = Regex(
        "^(?:(?:\\d+\\s*[.。、]|[一二三四五六七八九十]+、)\\s*)?(单选题|多选题|判断题|填空题|简答题|论述题|计算题|证明题|名词解释|完型填空|完形填空|阅读理解|听力题|选词填空|排序题|程序题|分录题|口语题|选做题|共用选项题|测评题|其它|其他|连线题|匹配题|问答题|解答题|综合题|材料题)",
    )
    private val SUB_TYPE_REGEX = Regex(
        "[（(](单选题|多选题|判断题|填空题|简答题|论述题|计算题|证明题|名词解释|问答题|解答题)",
    )
    private val SUB_TAB_REGEX = Regex("^第\\s*(\\d+)\\s*小题$")
    private val OPTION_LETTER_REGEX = Regex("^[A-Ja-j]$")
    private val LIGHTBOX_COUNTER_REGEX = Regex("^\\d+/\\d+$")
    private val LIGHTBOX_TEXT_CUES = listOf("保存图片", "查看原图", "保存至相册")

    private val SECURITY_CAPTCHA_KEYWORDS = listOf(
        "请完成安全验证",
        "向右拖动滑块",
        "拖动滑块",
        "安全验证",
        "行为验证",
        "点击依次",
        "填充拼图",
    )
    private val SECURITY_FACE_KEYWORDS = listOf(
        "人脸识别",
        "人脸核验",
        "活体检测",
        "请正对摄像头",
        "身份核验",
        "面部识别",
        "请眨眼",
        "请张嘴",
        "请摇头",
    )
    private val SECURITY_CRITICAL_KEYWORDS = listOf(
        "即将自动交卷",
        "切屏次数已达上限",
        "考试已结束",
        "强制交卷",
    )
    private val NETWORK_RETRY_CONTEXT_KEYWORDS = listOf(
        "网络异常",
        "网络连接失败",
        "加载失败",
        "请求超时",
        "网络不给力",
        "请检查网络",
        "页面加载出错",
    )
    private val NETWORK_RETRY_BTN_KEYWORDS = listOf(
        "重新加载",
        "点击重试",
        "刷新重试",
        "重试",
        "刷新",
    )
    private val MANUAL_ATTACHMENT_KEYWORDS = listOf(
        "开始录音",
        "点击录音",
        "录制音频",
        "添加附件",
        "上传附件",
        "上传图片",
        "拍照上传",
        "上传文件",
        "上传视频",
    )

    private val FORBIDDEN_KEYWORDS = listOf(
        "交卷",
        "提交试卷",
        "确认提交",
        "提交答卷",
        "整卷预览",
        "整卷浏览",
        "下一步",
    )

    private val IMAGE_PREFERRED_TYPES = setOf(
        "计算题",
        "证明题",
        "分录题",
        "排序题",
        "选词填空",
        "测评题",
        "程序题",
        "连线题",
        "匹配题",
        "其它",
        "其他",
    )

    data class BatchRunResult(
        val statusText: String,
        val summary: String,
        val explanation: String,
        val solvedCount: Int,
        val errorText: String = "",
    )

    private data class ParsedScreen(
        val qNum: String,
        val qType: String,
        val stemLines: List<String>,
        val subTabs: List<RawTreeNode>,
        val subStems: Map<Int, String>,
        val subTypes: Map<Int, String>,
        val optionRows: List<OptionRow>,
        val editables: List<RawTreeNode>,
        val lazyEditorAnchor: RawTreeNode?,
        val compositeDrawerBounds: RawTreeNode?,
        val hasContentImage: Boolean,
        val hasOffscreenVisualContent: Boolean,
        val requiresManualAttachment: Boolean,
        val matchingLeftNodes: List<RawTreeNode>,
        val matchingRightNodes: List<RawTreeNode>,
        val progressCurrent: Int,
        val progressTotal: Int,
        val isExplicitLastPage: Boolean,
        val nextButton: RawTreeNode?,
        val prevButton: RawTreeNode?,
        val sheetButton: RawTreeNode?,
        val modalConfirmBounds: RawTreeNode?,
        val leaveExamContinueBtn: RawTreeNode?,
        val signature: String,
        val structuredText: String,
    )

    private data class OptionRow(
        val letter: String,
        val text: String,
        val clickNode: RawTreeNode,
        val letterNode: RawTreeNode? = null,
        val imageLeft: Int? = null,
        val subGroupIndex: Int,
        val isHorizontalChip: Boolean = false,
    )

    suspend fun runFullExamBatch(
        appContext: Context,
        service: ExamAccessibilityService,
        onStatus: (statusText: String, solvedCount: Int, needAttention: Boolean) -> Unit,
        onJobStarted: (jobId: String) -> Unit,
    ): BatchRunResult {
        val (screenW, screenH) = service.getScreenBounds()

        // 0. Wait if security/face verification is active, dismiss modals, and jump to Q1.
        onStatus("正在检查当前题号并回到第 1 题...", 0, false)
        service.dismissSoftKeyboardIfVisible()
        if (!waitIfSecurityInterruptActive(service, onStatus, 0)) {
            return BatchRunResult("已暂停（等待安全/人脸验证超时）", "需人工验证", "", 0, "请完成安全或人脸验证后重试")
        }
        dismissBlockingModalsIfPresent(service)
        waitUntilLoadingFinished(service)
        val initialNodes = service.snapshotFullWebViewNodes()
        if (initialNodes.isEmpty()) {
            return BatchRunResult(
                statusText = "未检测到学习通答题页面",
                summary = "未检测到题目",
                explanation = "",
                solvedCount = 0,
                errorText = "请确保学习通考试答题页面处于前台",
            )
        }

        val initialParsed = parseScreen(initialNodes, screenH, screenW)
        if (!isAtFirstQuestion(initialParsed)) {
            val jumpedQ1 = jumpToQuestionOne(service, screenW, screenH, onStatus)
            if (!currentCoroutineContext().isActive) {
                return BatchRunResult("已停止", "", "", 0)
            }
            if (!jumpedQ1) {
                Log.w(TAG, "Could not confirm return to Q1; proceeding from current question ${initialParsed.qNum}")
            }
        }

        // 1. Phase 1: Full-exam scan (text + single/multi-screen screenshots for long/image questions).
        val scanned = ArrayList<ScannedExamQuestion>(48)
        val seenIds = LinkedHashSet<String>()
        val manualAttachmentIds = LinkedHashSet<String>()
        var consecutiveNoChange = 0
        var expectedTotalQuestions = 0

        for (step in 1..MAX_EXAM_QUESTIONS) {
            if (!currentCoroutineContext().isActive) {
                return BatchRunResult("已停止", "", "", 0)
            }
            if (!waitIfSecurityInterruptActive(service, onStatus, 0)) {
                return BatchRunResult("已暂停（等待安全/人脸验证超时）", "需人工验证", "", 0, "请完成安全或人脸验证后重试")
            }
            dismissBlockingModalsIfPresent(service)
            waitUntilLoadingFinished(service)

            var nodes = service.snapshotFullWebViewNodes()
            var parsed = parseScreen(nodes, screenH, screenW)

            // Weak-network / mid-load retry if page looks blank
            var blankRetries = 0
            while (isBlankExamScreen(parsed) && blankRetries < 4 && currentCoroutineContext().isActive) {
                blankRetries++
                onStatus("页面加载较慢，等待第 ${step} 题加载（重试 $blankRetries/4）...", 0, false)
                delay(1200L)
                if (!waitIfSecurityInterruptActive(service, onStatus, 0)) {
                    return BatchRunResult("已暂停（等待安全/人脸验证超时）", "需人工验证", "", 0, "请完成安全或人脸验证后重试")
                }
                dismissBlockingModalsIfPresent(service)
                waitUntilLoadingFinished(service)
                nodes = service.snapshotFullWebViewNodes()
                parsed = parseScreen(nodes, screenH, screenW)
            }

            if (parsed.progressTotal > expectedTotalQuestions) {
                expectedTotalQuestions = parsed.progressTotal
            }

            val qId = parsed.qNum.ifBlank { step.toString() }
            if (qId !in seenIds) {
                val needImage = shouldCaptureScreenshotForScan(parsed)
                val imagesB64 = if (needImage) {
                    captureQuestionScreenshots(service, parsed, screenW, screenH)
                } else {
                    emptyList()
                }
                if (parsed.requiresManualAttachment) {
                    manualAttachmentIds.add(qId)
                }
                val question = ScannedExamQuestion(
                    id = qId,
                    type = parsed.qType.ifBlank { "未知题型" },
                    text = parsed.structuredText,
                    imageB64 = imagesB64.firstOrNull().orEmpty(),
                    imagesB64 = imagesB64,
                    hasFontSecret = false,
                    signature = parsed.signature,
                    requiresManualAttachment = parsed.requiresManualAttachment,
                )
                scanned.add(question)
                seenIds.add(qId)
                Log.i(
                    TAG,
                    "Scanned Q$qId (${question.type}) textLen=${question.text.length} imgs=${imagesB64.size} " +
                        "opts=${parsed.optionRows.size} edits=${parsed.editables.size} lazyEd=${parsed.lazyEditorAnchor != null} " +
                        "tabs=${parsed.subTabs.size} match=${parsed.matchingLeftNodes.size}x${parsed.matchingRightNodes.size} " +
                        "attach=${parsed.requiresManualAttachment} last=${parsed.isExplicitLastPage}",
                )
                onStatus("扫描中：已采集 ${scanned.size} 题（第 $qId 题 · ${question.type}）", 0, false)
            }

            // Re-read after multi-screenshot scroll-back so nextBtn coordinates are fresh
            val postScanParsed = parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW)
            val nextBtn = postScanParsed.nextButton ?: parsed.nextButton
            val reachedByProgress = expectedTotalQuestions > 0 &&
                postScanParsed.progressCurrent >= expectedTotalQuestions &&
                scanned.size >= expectedTotalQuestions
            if (postScanParsed.isExplicitLastPage || parsed.isExplicitLastPage ||
                nextBtn == null || isForbiddenNode(nextBtn) || reachedByProgress
            ) {
                Log.i(TAG, "Reached last question at Q$qId (explicitLast=${postScanParsed.isExplicitLastPage}, progress=${postScanParsed.progressCurrent}/$expectedTotalQuestions)")
                break
            }

            val advanced = clickNextAndWaitChange(service, nextBtn, postScanParsed.signature, qId, screenW, screenH, onStatus, 0)
            if (!currentCoroutineContext().isActive) {
                return BatchRunResult("已停止", "", "", 0)
            }
            if (!advanced) {
                consecutiveNoChange++
                val maxNoChange = if (expectedTotalQuestions > 0 && scanned.size < expectedTotalQuestions) 3 else 2
                if (consecutiveNoChange >= maxNoChange) {
                    Log.i(TAG, "Next click caused no page change $consecutiveNoChange times at Q$qId; ending scan")
                    break
                }
                delay(800L)
            } else {
                consecutiveNoChange = 0
            }
        }

        if (scanned.isEmpty()) {
            return BatchRunResult(
                statusText = "扫描失败：未采集到题目",
                summary = "未采集到题目",
                explanation = "",
                solvedCount = 0,
                errorText = "请确认当前位于学习通考试答题页面",
            )
        }

        // 2. Phase 2: Submit entire scanned exam to main app backend for smart batch AI inference.
        onStatus("正在提交 ${scanned.size} 题至 AI 分批作答...", 0, false)
        val startResp = ExamBackendClient.startBatchSolve(appContext, scanned)
        if (!startResp.ok || startResp.jobId.isBlank()) {
            return BatchRunResult(
                statusText = "AI 批量作答启动失败",
                summary = "启动失败",
                explanation = "",
                solvedCount = 0,
                errorText = startResp.error.ifBlank { "后端启动批量作答失败" },
            )
        }

        val jobId = startResp.jobId
        onJobStarted(jobId)
        onStatus(
            startResp.statusText.ifBlank {
                "AI 分批作答中（共 ${startResp.totalBatches} 批，${scanned.size} 题）..."
            },
            0,
            false,
        )

        val pollDeadline = System.currentTimeMillis() + BATCH_POLL_MAX_WAIT_MS
        var finalAnswers: Map<String, List<String>> = emptyMap()
        var batchError = ""
        var consecutivePollErrors = 0

        while (currentCoroutineContext().isActive && System.currentTimeMillis() < pollDeadline) {
            delay(BATCH_POLL_INTERVAL_MS)
            if (!currentCoroutineContext().isActive) break

            val st = ExamBackendClient.pollBatchSolveStatus(appContext, jobId)
            if (!st.ok) {
                consecutivePollErrors++
                Log.w(TAG, "Transient poll error #$consecutivePollErrors: ${st.error}")
                if (consecutivePollErrors >= BATCH_POLL_MAX_TRANSIENT_ERRORS) {
                    batchError = st.error.ifBlank { "查询 AI 进度失败" }
                    break
                }
                delay(1500L)
                continue
            }
            consecutivePollErrors = 0
            if (st.answers.isNotEmpty()) {
                finalAnswers = st.answers
            }
            if (st.statusText.isNotBlank()) {
                onStatus(st.statusText, 0, false)
            }
            when (st.status) {
                "done" -> {
                    finalAnswers = st.answers
                    break
                }
                "cancelled" -> {
                    return BatchRunResult("已停止", "", "", 0)
                }
                "error" -> {
                    batchError = st.error.ifBlank { "AI 批量作答出错" }
                    break
                }
            }
        }

        if (!currentCoroutineContext().isActive) {
            ExamBackendClient.cancelBatchSolve(appContext, jobId)
            return BatchRunResult("已停止", "", "", 0)
        }

        if (finalAnswers.isEmpty()) {
            return BatchRunResult(
                statusText = "AI 批量作答失败",
                summary = "作答失败",
                explanation = "",
                solvedCount = 0,
                errorText = batchError.ifBlank { "未获取到任何有效答案" },
            )
        }

        // 3. Phase 3: Jump back to Q1 and fill every question cleanly (including subjective/calculation).
        onStatus("AI 出答完成（${finalAnswers.size}/${scanned.size} 题），正在返回第 1 题开始回填...", 0, false)
        if (!waitIfSecurityInterruptActive(service, onStatus, 0)) {
            return BatchRunResult("已暂停（等待安全/人脸验证超时）", "需人工验证", "", 0, "请完成安全或人脸验证后重试")
        }
        jumpToQuestionOne(service, screenW, screenH, onStatus)
        if (!currentCoroutineContext().isActive) {
            return BatchRunResult("已停止", "", "", 0)
        }

        var filledCount = 0
        val skippedIds = LinkedHashSet<String>()
        val filledVisited = LinkedHashSet<String>()

        for (idx in 0 until MAX_EXAM_QUESTIONS) {
            if (!currentCoroutineContext().isActive) {
                return BatchRunResult("已停止（已填 $filledCount 题）", "已填 $filledCount 题", "", filledCount)
            }
            if (!waitIfSecurityInterruptActive(service, onStatus, filledCount)) {
                return BatchRunResult("已暂停（已填 $filledCount 题，等待安全验证超时）", "已填 $filledCount 题", "", filledCount)
            }
            dismissBlockingModalsIfPresent(service)
            waitUntilLoadingFinished(service)

            var nodes = service.snapshotFullWebViewNodes()
            var parsed = parseScreen(nodes, screenH, screenW)
            var blankRetries = 0
            while (isBlankExamScreen(parsed) && blankRetries < 4 && currentCoroutineContext().isActive) {
                blankRetries++
                delay(1100L)
                dismissBlockingModalsIfPresent(service)
                waitUntilLoadingFinished(service)
                nodes = service.snapshotFullWebViewNodes()
                parsed = parseScreen(nodes, screenH, screenW)
            }

            val qId = parsed.qNum.ifBlank {
                scanned.getOrNull(idx)?.id ?: (idx + 1).toString()
            }
            val answers = finalAnswers[qId]
                ?: scanned.getOrNull(idx)?.let { finalAnswers[it.id] }
                ?: emptyList()

            if (qId !in filledVisited) {
                filledVisited.add(qId)
                if (parsed.requiresManualAttachment) {
                    manualAttachmentIds.add(qId)
                    Log.i(TAG, "Marked Q$qId (${parsed.qType}) as manual attachment/audio upload; skipping camera/mic click")
                } else {
                    onStatus("正在回填：第 $qId/${scanned.size} 题（${parsed.qType.ifBlank { "作答" }}）", filledCount, false)
                    val ok = if (answers.isNotEmpty()) {
                        fillCurrentQuestion(service, parsed, answers, screenW, screenH)
                    } else {
                        false
                    }
                    if (ok) {
                        filledCount++
                        Log.i(TAG, "Filled Q$qId (${parsed.qType}) answers=${answers.joinToString(" | ").take(80)}")
                    } else {
                        skippedIds.add(qId)
                        Log.w(TAG, "Skipped/unfilled Q$qId (${parsed.qType}) answers=${answers.joinToString(" | ").take(80)}")
                    }
                }
            }

            // Re-read after filling (soft keyboard dismissed, scrolled position may have moved)
            dismissBlockingModalsIfPresent(service)
            val afterNodes = service.snapshotFullWebViewNodes()
            val afterParsed = parseScreen(afterNodes, screenH, screenW)
            val nextBtn = afterParsed.nextButton

            // Stop immediately after filling the last question; NEVER click submit/preview!
            if (afterParsed.isExplicitLastPage || nextBtn == null || isForbiddenNode(nextBtn) || filledVisited.size >= scanned.size) {
                Log.i(TAG, "Completed filling at Q$qId (filled=$filledCount/${scanned.size}, skipped=$skippedIds, manualAttach=$manualAttachmentIds)")
                break
            }

            val advanced = clickNextAndWaitChange(service, nextBtn, afterParsed.signature, qId, screenW, screenH, onStatus, filledCount)
            if (!currentCoroutineContext().isActive) {
                return BatchRunResult("已停止（已填 $filledCount 题）", "已填 $filledCount 题", "", filledCount)
            }
            if (!advanced) {
                Log.i(TAG, "Stopped filling because page did not advance after Q$qId")
                break
            }
            delay(180L)
        }

        // Weak-network reconciliation: if any scanned questions were double-jumped over, try jumping via 答题卡 to fill them!
        val missedIds = scanned.map { it.id }
            .filter { it !in filledVisited && it !in manualAttachmentIds && !finalAnswers[it].isNullOrEmpty() }
        if (missedIds.isNotEmpty() && missedIds.size <= 5 && currentCoroutineContext().isActive) {
            Log.i(TAG, "Reconciling ${missedIds.size} missed question(s) via 答题卡: $missedIds")
            for (missedId in missedIds) {
                if (!currentCoroutineContext().isActive) break
                if (!waitIfSecurityInterruptActive(service, onStatus, filledCount)) break
                if (jumpToQuestionByNumber(service, missedId, screenW, screenH)) {
                    waitUntilLoadingFinished(service)
                    val mParsed = parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW)
                    val mAns = finalAnswers[missedId].orEmpty()
                    if (mAns.isNotEmpty() && !mParsed.requiresManualAttachment) {
                        onStatus("补填漏题：第 $missedId/${scanned.size} 题（${mParsed.qType}）", filledCount, false)
                        if (fillCurrentQuestion(service, mParsed, mAns, screenW, screenH)) {
                            filledCount++
                            filledVisited.add(missedId)
                            skippedIds.remove(missedId)
                        } else {
                            skippedIds.add(missedId)
                        }
                    }
                } else {
                    skippedIds.add(missedId)
                }
            }
        }

        val manualNote = if (manualAttachmentIds.isEmpty()) {
            ""
        } else {
            "\n需人工补做（拍照/附件/录音）：第 ${manualAttachmentIds.joinToString("、")} 题"
        }
        val skippedNote = if (skippedIds.isEmpty()) {
            ""
        } else {
            "\n未自动填写（需人工检查）：第 ${skippedIds.joinToString("、")} 题"
        }
        val errNote = if (batchError.isNotBlank()) "\n部分批次异常：$batchError" else ""
        val summary = "全自动完成 · 已答 $filledCount/${scanned.size} 题"
        val explanation = "已完成全部扫描、分批作答与回填（未自动交卷，请核对后手动交卷）。$manualNote$skippedNote$errNote"
        return BatchRunResult(
            statusText = summary,
            summary = summary,
            explanation = explanation,
            solvedCount = filledCount,
            errorText = "",
        )
    }

    private suspend fun fillCurrentQuestion(
        service: ExamAccessibilityService,
        parsed: ParsedScreen,
        rawAnswers: List<String>,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        val qType = parsed.qType

        // Case 0: Pure attachment / audio-only question (never click camera/mic/file-picker!)
        if (parsed.requiresManualAttachment) {
            return false
        }

        // Case 1: Composite question with sub-question tabs (完型填空 / 阅读理解 / 共用选项题 / 听力题 / 材料题)
        if (parsed.subTabs.size >= 2) {
            return fillCompositeQuestion(service, parsed, rawAnswers, screenW, screenH)
        }

        // Case 1.5: Matching / 连线题 (left column paired with right column)
        if ((qType.contains("连线") || qType.contains("匹配")) &&
            parsed.matchingLeftNodes.isNotEmpty() && parsed.matchingRightNodes.isNotEmpty()
        ) {
            return fillMatchingQuestion(service, parsed, rawAnswers, screenW, screenH)
        }

        // Case 2: Sequential-click questions (排序题 / 选词填空) — click options in exact order
        if ((qType.contains("排序") || qType.contains("选词填空")) && parsed.optionRows.isNotEmpty()) {
            val sequence = expandLetterTokens(rawAnswers)
            if (sequence.isNotEmpty()) {
                var clicked = 0
                for (token in sequence) {
                    val fresh = parseScreen(service.snapshotFullWebViewNodes(), screenH)
                    val row = matchOptionRow(fresh.optionRows, token) ?: continue
                    if (scrollAndClickOptionRow(service, row, screenW, screenH)) {
                        clicked++
                        delay(180L)
                    }
                }
                if (clicked > 0) return true
            }
        }

        // Case 3: Questions with immediate EditText inputs (填空题, 简答题, 名词解释, 程序题, 分录题, 口语题, 选做题, 论述题, 其它)
        if (parsed.editables.isNotEmpty()) {
            return fillEditableQuestion(service, parsed, rawAnswers, screenW, screenH)
        }

        // Case 4: Lazy UEditor rich-text questions (证明题 Q35, 计算题 Q38) — tap ananas-editor to spawn ueditor_0 EditText!
        if (parsed.lazyEditorAnchor != null) {
            val activated = activateLazyEditorAndFill(service, parsed, rawAnswers, screenW, screenH)
            if (activated) return true
        }

        // Case 5: Standard choice / true-false / evaluation questions (单选, 多选, 判断, 测评题)
        if (parsed.optionRows.isNotEmpty()) {
            return fillChoiceQuestion(service, parsed, rawAnswers, screenW, screenH)
        }

        return false
    }

    private suspend fun activateLazyEditorAndFill(
        service: ExamAccessibilityService,
        parsed: ParsedScreen,
        rawAnswers: List<String>,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        val anchor = parsed.lazyEditorAnchor ?: return false
        val combined = rawAnswers.joinToString("\n").trim()
        if (combined.isEmpty()) return false

        waitUntilLoadingFinished(service)
        // Re-read anchor after images/formulas settle because image loading pushes the editor down!
        val settled = parseScreen(service.snapshotFullWebViewNodes(), screenH)
        if (settled.editables.isNotEmpty()) {
            return fillEditableQuestion(service, settled, rawAnswers, screenW, screenH)
        }
        val liveAnchor = settled.lazyEditorAnchor ?: anchor
        val tapX = ((liveAnchor.left + liveAnchor.right) / 2f).coerceIn(120f, (screenW - 120).toFloat())
        val baseTop = liveAnchor.top.coerceIn(450, screenH - 420).toFloat()

        // IMPORTANT: Do NOT setSoftKeyboardHidden(true) before tapping a lazy UEditor;
        // WebView needs normal tap focus to instantiate the ueditor_0 iframe + EditText.
        service.setSoftKeyboardHidden(false)
        val candidateYs = listOf(
            (baseTop + 150f).coerceIn(500f, (screenH - 300).toFloat()),
            (baseTop + 280f).coerceIn(520f, (screenH - 260).toFloat()),
            (baseTop + 60f).coerceIn(480f, (screenH - 320).toFloat()),
        )

        var fresh = settled
        for (tapY in candidateYs) {
            Log.d(TAG, "Activating lazy UEditor (${liveAnchor.viewId}) at (${tapX.toInt()}, ${tapY.toInt()})")
            service.clickPoint(tapX, tapY)
            delay(750L)
            fresh = parseScreen(service.snapshotFullWebViewNodes(), screenH)
            if (fresh.editables.isNotEmpty()) break
        }

        val ok = if (fresh.editables.isNotEmpty()) {
            fillEditableQuestion(service, fresh, rawAnswers, screenW, screenH)
        } else {
            false
        }
        service.dismissSoftKeyboardIfVisible()
        return ok
    }

    private suspend fun fillCompositeQuestion(
        service: ExamAccessibilityService,
        initialParsed: ParsedScreen,
        rawAnswers: List<String>,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        val subCount = initialParsed.subTabs.size
        val subAnswers = if (rawAnswers.size == 1 && subCount > 1) {
            val split = expandLetterTokens(rawAnswers)
            if (split.size >= subCount) split else rawAnswers
        } else {
            rawAnswers
        }

        var filledSubs = 0
        for (subIdx in 0 until subCount) {
            if (!currentCoroutineContext().isActive) break
            val targetAns = subAnswers.getOrNull(subIdx)?.trim().orEmpty()
            if (targetAns.isEmpty()) continue

            val tabLabel = "第${subIdx + 1}小题"
            ensureSubTabSelected(service, tabLabel, screenW, screenH)
            delay(280L)

            val freshNodes = service.snapshotFullWebViewNodes()
            val fresh = parseScreen(freshNodes, screenH, screenW)

            // 1) Immediate EditText sub-questions (填空 / 简答 inside composite drawer)
            val visibleEdits = fresh.editables.filter { isNodeOnScreen(it, screenH) }
            if (visibleEdits.isNotEmpty()) {
                val editTargets = if (visibleEdits.size > 1) {
                    val parts = targetAns.split(Regex("[\\n；;]")).map { it.trim() }.filter { it.isNotEmpty() }
                    if (parts.size >= visibleEdits.size) parts.take(visibleEdits.size) else listOf(targetAns)
                } else {
                    listOf(targetAns)
                }
                var subEditOk = false
                for (eIdx in editTargets.indices) {
                    val ed = visibleEdits.getOrNull(eIdx) ?: break
                    val clean = ExamReadableTextFormatter.toReadablePlainText(editTargets[eIdx]).ifBlank { editTargets[eIdx] }
                    if (service.fillEditableAtBounds(ed.left, ed.top, ed.right, ed.bottom, clean)) {
                        subEditOk = true
                    }
                    delay(120L)
                }
                service.dismissSoftKeyboardIfVisible()
                if (subEditOk) filledSubs++
                continue
            }

            // 2) Lazy UEditor sub-question (证明/计算/富文本简答 inside composite drawer)
            if (fresh.lazyEditorAnchor != null && fresh.optionRows.isEmpty()) {
                if (activateLazyEditorAndFill(service, fresh, listOf(targetAns), screenW, screenH)) {
                    filledSubs++
                }
                continue
            }

            // CRITICAL: When Chaoxing's bottom drawer (`id=page`) switches tabs, older sub-questions
            // can be removed from the WebView DOM, shifting subGroupIndex down to 0!
            // Always detect the currently active group whose option A sits inside `id=page`,
            // falling back to `subGroupIndex == subIdx` for non-drawer composite questions (e.g. 共用选项题).
            val drawer = fresh.compositeDrawerBounds
            val activeGroupIndex: Int? = if (drawer != null) {
                val visGroups = fresh.optionRows
                    .filter { r ->
                        !r.isHorizontalChip &&
                            r.clickNode.bottom > r.clickNode.top + 6 &&
                            r.clickNode.top >= drawer.top - 40 &&
                            r.clickNode.top <= drawer.bottom
                    }
                    .groupBy { it.subGroupIndex }
                visGroups.entries
                    .minByOrNull { (_, rows) -> rows.minOf { it.clickNode.top } }
                    ?.key
            } else {
                subIdx
            }
            val groupOptions = if (activeGroupIndex != null) {
                fresh.optionRows.filter { it.subGroupIndex == activeGroupIndex }
            } else {
                emptyList()
            }
            val candidates = if (groupOptions.isNotEmpty()) {
                groupOptions
            } else {
                fresh.optionRows.filter { it.subGroupIndex == subIdx }
                    .ifEmpty { fresh.optionRows.filter { isNodeOnScreen(it.clickNode, screenH) } }
            }

            // Detect mixed multi-choice sub-questions (e.g. "(多选题 5.0分)" or multi-letter answer like "ACD")
            val declaredSubType = initialParsed.subTypes[subIdx].orEmpty()
                .ifBlank { fresh.subTypes[activeGroupIndex ?: subIdx].orEmpty() }
            val liveDrawerMultiCue = drawer != null && freshNodes.any { n ->
                n.top in (drawer.top - 20)..(drawer.bottom) && n.text.contains("多选题")
            }
            val isSubMulti = declaredSubType.contains("多选") ||
                liveDrawerMultiCue ||
                Regex("^[A-Ja-j]{2,8}$").matches(targetAns) ||
                Regex("^[A-Ja-j](?:[,，、\\s;；]+[A-Ja-j])+$").matches(targetAns)

            val targets = expandChoiceTokensForSingleOrMulti(targetAns, isMulti = isSubMulti)
            val clickedKeys = HashSet<String>()
            var subOk = false
            for (tok in targets) {
                val matched = matchOptionRow(candidates, tok) ?: continue
                val key = matched.letter.ifBlank { matched.text }
                if (key in clickedKeys) continue
                if (matched.clickNode.selected || matched.clickNode.checked) {
                    clickedKeys.add(key)
                    subOk = true
                    continue
                }
                if (scrollAndClickCompositeOptionRow(service, matched, screenW, screenH)) {
                    clickedKeys.add(key)
                    subOk = true
                    delay(180L)
                }
            }
            if (subOk) filledSubs++
        }
        return filledSubs > 0
    }

    private suspend fun fillMatchingQuestion(
        service: ExamAccessibilityService,
        initialParsed: ParsedScreen,
        rawAnswers: List<String>,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        val pairs = ArrayList<Pair<Int, String>>()
        val pairRegex = Regex("^\\s*左?(\\d+)\\s*[-—–>:：→]+\\s*右?([A-Za-z0-9\\u4e00-\\u9fa5]+)\\s*$")
        val flatTokens = rawAnswers.flatMap { ans ->
            ans.split(Regex("[\\n；;，,]")).map { it.trim() }.filter { it.isNotEmpty() }
        }
        for ((idx, tok) in flatTokens.withIndex()) {
            val m = pairRegex.find(tok)
            if (m != null) {
                val leftIdx = (m.groupValues[1].toIntOrNull() ?: (idx + 1)) - 1
                pairs.add(leftIdx to m.groupValues[2].trim())
            } else {
                pairs.add(idx to tok)
            }
        }
        if (pairs.isEmpty()) return false

        var matchedCount = 0
        for ((leftIdx, rightKey) in pairs) {
            if (!currentCoroutineContext().isActive) break
            val fresh = parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW)
            val leftNode = fresh.matchingLeftNodes.getOrNull(leftIdx) ?: continue
            val rightNode = resolveMatchingRightNode(fresh.matchingRightNodes, rightKey) ?: continue

            if (!scrollMatchingNodeIntoViewAndTap(service, leftNode, isLeft = true, leftIdx = leftIdx, rightKey = rightKey, screenW = screenW, screenH = screenH)) {
                continue
            }
            delay(220L)
            if (scrollMatchingNodeIntoViewAndTap(service, rightNode, isLeft = false, leftIdx = leftIdx, rightKey = rightKey, screenW = screenW, screenH = screenH)) {
                matchedCount++
                delay(220L)
            }
        }
        return matchedCount > 0
    }

    private fun resolveMatchingRightNode(rightNodes: List<RawTreeNode>, rawKey: String): RawTreeNode? {
        val clean = rawKey.trim()
        if (clean.isEmpty() || rightNodes.isEmpty()) return null
        val letterMatch = Regex("^([A-Ja-j])(?:[.\\s、)）:]|$)").find(clean)?.groupValues?.get(1)?.uppercase()
        if (letterMatch != null) {
            val idx = letterMatch[0] - 'A'
            rightNodes.getOrNull(idx)?.let { return it }
        }
        val numIdx = clean.toIntOrNull()?.minus(1)
        if (numIdx != null && numIdx in rightNodes.indices) {
            return rightNodes[numIdx]
        }
        return rightNodes.firstOrNull { it.text.equals(clean, ignoreCase = true) }
            ?: rightNodes.firstOrNull { it.text.contains(clean, ignoreCase = true) || clean.contains(it.text, ignoreCase = true) }
    }

    private suspend fun scrollMatchingNodeIntoViewAndTap(
        service: ExamAccessibilityService,
        initialNode: RawTreeNode,
        isLeft: Boolean,
        leftIdx: Int,
        rightKey: String,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        var node = initialNode
        var tries = 0
        while (!isNodeOnScreen(node, screenH) && tries < 6) {
            val needDown = node.top >= screenH - 260 || node.bottom >= screenH - 220
            if (needDown) {
                service.swipeGesture(screenW * 0.5f, screenH * 0.72f, screenW * 0.5f, screenH * 0.32f, 240L)
            } else {
                service.swipeGesture(screenW * 0.5f, screenH * 0.35f, screenW * 0.5f, screenH * 0.72f, 240L)
            }
            delay(250L)
            val fresh = parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW)
            node = (if (isLeft) fresh.matchingLeftNodes.getOrNull(leftIdx) else resolveMatchingRightNode(fresh.matchingRightNodes, rightKey))
                ?: break
            tries++
        }
        if (node.right <= node.left || node.bottom <= node.top) return false
        val ok = service.clickRect(node.left, node.top, node.right, node.bottom)
        if (ok) {
            delay(180L)
            dismissImageLightboxIfPresent(service, screenW, screenH)
        }
        return ok
    }

    private suspend fun scrollAndClickCompositeOptionRow(
        service: ExamAccessibilityService,
        initialRow: OptionRow,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        var row = initialRow
        var fresh = parseScreen(service.snapshotFullWebViewNodes(), screenH)
        var tries = 0

        fun isRowVisibleInComposite(r: OptionRow, p: ParsedScreen): Boolean {
            val c = r.clickNode
            if (c.right - c.left <= 6 || c.bottom - c.top <= 6) return false
            val drawer = p.compositeDrawerBounds
            return if (drawer != null && !r.isHorizontalChip) {
                val visTop = drawer.top + 10
                val visBottom = drawer.bottom - 18
                c.top >= visTop && c.bottom <= visBottom
            } else {
                isNodeOnScreen(c, screenH)
            }
        }

        // Composite sub-questions live in a bottom sheet drawer (`id=page`, e.g. y ~ 1449..2019);
        // swipe strictly inside the drawer viewport so we scroll options (e.g. C/D) without dragging the upper passage!
        while (!isRowVisibleInComposite(row, fresh) && tries < 5) {
            val drawer = fresh.compositeDrawerBounds
            if (drawer != null && !row.isHorizontalChip) {
                val visTop = drawer.top + 10
                val visBottom = drawer.bottom - 18
                val needDown = row.clickNode.bottom > visBottom || row.clickNode.bottom == row.clickNode.top
                val swipeStartY = (drawer.bottom - 85).coerceAtLeast(drawer.top + 100).toFloat()
                val swipeEndY = (drawer.top + 30).coerceAtMost(drawer.bottom - 100).toFloat()
                if (needDown) {
                    service.swipeGesture(screenW * 0.5f, swipeStartY, screenW * 0.5f, swipeEndY, 280L)
                } else {
                    service.swipeGesture(screenW * 0.5f, swipeEndY + 30f, screenW * 0.5f, swipeStartY, 280L)
                }
            } else {
                val needDown = row.clickNode.top >= screenH - 250 || row.clickNode.bottom >= screenH - 210
                if (needDown) {
                    service.swipeGesture(screenW * 0.5f, screenH * 0.78f, screenW * 0.5f, screenH * 0.55f, 260L)
                } else {
                    service.swipeGesture(screenW * 0.5f, screenH * 0.58f, screenW * 0.5f, screenH * 0.80f, 260L)
                }
            }
            delay(280L)
            fresh = parseScreen(service.snapshotFullWebViewNodes(), screenH)
            row = fresh.optionRows.firstOrNull {
                it.subGroupIndex == initialRow.subGroupIndex &&
                    ((initialRow.letter.isNotBlank() && it.letter.equals(initialRow.letter, ignoreCase = true)) ||
                        (initialRow.text.isNotBlank() && it.text == initialRow.text))
            } ?: break
            tries++
        }

        val c = row.clickNode
        if (c.right <= c.left || c.bottom <= c.top) return false
        val drawer = fresh.compositeDrawerBounds
        val minY = if (drawer != null && !row.isHorizontalChip) (drawer.top + 14).toFloat() else 240f
        val maxY = if (drawer != null && !row.isHorizontalChip) (drawer.bottom - 14).toFloat() else (screenH - 220).toFloat()
        val (tapX, tapY) = computeSafeOptionTapPoint(row, minY, maxY)
        val clicked = service.clickPoint(tapX, tapY)
        if (clicked && (row.imageLeft != null || fresh.hasContentImage)) {
            recoverIfImageLightboxOpened(service, row, tapY, screenW, screenH)
        }
        return clicked
    }

    private suspend fun ensureSubTabSelected(
        service: ExamAccessibilityService,
        tabLabel: String,
        screenW: Int,
        screenH: Int,
    ) {
        for (attempt in 0..4) {
            val nodes = service.snapshotFullWebViewNodes()
            val tab = nodes.firstOrNull { it.text.replace(" ", "") == tabLabel }
            if (tab != null && (tab.right - tab.left) >= 48 && tab.bottom > tab.top &&
                tab.left >= 0 && tab.right <= screenW && tab.top >= 220 && tab.bottom <= screenH - 220
            ) {
                service.clickRect(tab.left, tab.top, tab.right, tab.bottom)
                delay(240L)
                return
            }

            val visibleTab = nodes.firstOrNull {
                SUB_TAB_REGEX.matches(it.text.replace(" ", "")) &&
                    (it.right - it.left) >= 40 && it.bottom > it.top && it.top > 250 && it.bottom < screenH - 220
            }
            if (visibleTab != null) {
                val barY = ((visibleTab.top + visibleTab.bottom) / 2f)
                val scrollRightToRevealLeft = tab != null && tab.right <= 40
                if (scrollRightToRevealLeft) {
                    service.swipeGesture(screenW * 0.18f, barY, screenW * 0.85f, barY, 240L)
                } else {
                    service.swipeGesture(screenW * 0.85f, barY, screenW * 0.18f, barY, 240L)
                }
                delay(260L)
            } else {
                service.swipeGesture(screenW * 0.5f, screenH * 0.72f, screenW * 0.5f, screenH * 0.35f, 220L)
                delay(260L)
            }
        }
    }

    private suspend fun fillEditableQuestion(
        service: ExamAccessibilityService,
        parsed: ParsedScreen,
        rawAnswers: List<String>,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        val isProgram = parsed.qType.contains("程序")
        val isFillBlank = parsed.qType.contains("填空")

        if (isProgram) {
            maybeSelectProgramLanguage(service, rawAnswers.joinToString("\n"), screenW, screenH)
        }

        val editCount = parsed.editables.size
        val valuesToFill: List<String> = when {
            isFillBlank && editCount > 1 -> {
                if (rawAnswers.size >= editCount) {
                    rawAnswers.take(editCount)
                } else {
                    val split = rawAnswers.firstOrNull()
                        ?.split(Regex("[\\n；;]"))
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty()
                    if (split.size >= editCount) split.take(editCount) else rawAnswers
                }
            }
            editCount == 1 -> {
                val combined = rawAnswers.joinToString("\n").trim()
                if (combined.isNotEmpty()) listOf(combined) else emptyList()
            }
            else -> {
                if (rawAnswers.size >= editCount) {
                    rawAnswers.take(editCount)
                } else {
                    val combined = rawAnswers.joinToString("\n").trim()
                    if (combined.isNotEmpty()) listOf(combined) else emptyList()
                }
            }
        }

        if (valuesToFill.isEmpty()) return false

        var filled = 0
        for (i in valuesToFill.indices) {
            if (!currentCoroutineContext().isActive) break
            val rawVal = valuesToFill[i]
            val finalVal = if (isProgram) {
                stripMarkdownCodeFence(rawVal)
            } else {
                ExamReadableTextFormatter.toReadablePlainText(rawVal).ifBlank { rawVal }
            }

            var target = findEditableByIndex(service, i, screenH) ?: continue
            var scrollTries = 0
            while (!isNodeOnScreen(target, screenH) && scrollTries < 4) {
                val scrollDown = target.top >= screenH - 260 || target.bottom >= screenH - 220
                if (scrollDown) {
                    service.swipeGesture(screenW * 0.5f, screenH * 0.72f, screenW * 0.5f, screenH * 0.32f, 220L)
                } else {
                    service.swipeGesture(screenW * 0.5f, screenH * 0.35f, screenW * 0.5f, screenH * 0.72f, 220L)
                }
                delay(240L)
                target = findEditableByIndex(service, i, screenH) ?: break
                scrollTries++
            }

            if (target.right > target.left && target.bottom > target.top) {
                // CodeMirror / Ace code editors (e.g. 程序题 with "\u200b") ignore ACTION_SET_TEXT
                // in their JS document model even though textarea.value updates; use real focus + paste!
                val isCodeMirror = isProgram && (target.text.contains("\u200b") || target.text.isEmpty())
                val ok = service.fillEditableAtBounds(
                    left = target.left,
                    top = target.top,
                    right = target.right,
                    bottom = target.bottom,
                    text = finalVal,
                    preferPaste = isCodeMirror,
                )
                if (ok) filled++
                delay(150L)
            }
        }

        service.dismissSoftKeyboardIfVisible()
        return filled > 0
    }

    private suspend fun maybeSelectProgramLanguage(
        service: ExamAccessibilityService,
        codeText: String,
        screenW: Int,
        screenH: Int,
    ) {
        val nodes = service.snapshotFullWebViewNodes()
        val langPicker = nodes.firstOrNull { it.text.contains("请选择程序语言") && isNodeOnScreen(it, screenH) }
            ?: return
        val lower = codeText.lowercase()
        val preferred = when {
            "#include" in lower || "std::" in lower || "cout" in lower -> listOf("C++", "CPP", "C")
            "public class" in lower || "system.out" in lower -> listOf("Java")
            "def " in lower || "print(" in lower || "import " in lower -> listOf("Python 3", "Python3", "Python")
            "function " in lower || "console.log" in lower -> listOf("JavaScript", "JS")
            else -> listOf("Python 3", "Python3", "Python", "C++", "Java", "C")
        }

        service.clickRect(langPicker.left, langPicker.top, langPicker.right, langPicker.bottom)
        delay(420L)

        val popupNodes = service.snapshotFullWebViewNodes()
        var chosen: RawTreeNode? = null
        for (pref in preferred) {
            chosen = popupNodes.firstOrNull { n ->
                n.text.equals(pref, ignoreCase = true) && isNodeOnScreen(n, screenH) && n.top > langPicker.bottom - 10
            } ?: popupNodes.firstOrNull { n ->
                n.text.contains(pref, ignoreCase = true) &&
                    !n.text.contains("请选择") &&
                    isNodeOnScreen(n, screenH) &&
                    n.top > langPicker.bottom - 10
            }
            if (chosen != null) break
        }
        if (chosen != null) {
            service.clickRect(chosen.left, chosen.top, chosen.right, chosen.bottom)
            delay(320L)
        } else {
            service.clickPoint(screenW * 0.5f, 300f)
            delay(200L)
        }
    }

    private suspend fun fillChoiceQuestion(
        service: ExamAccessibilityService,
        parsed: ParsedScreen,
        rawAnswers: List<String>,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        val isMulti = looksLikeMultiChoiceAnswers(parsed.qType, rawAnswers, parsed.optionRows)
        val tokens = if (isMulti) {
            expandLetterTokens(rawAnswers).ifEmpty { rawAnswers }
        } else {
            val first = rawAnswers.firstOrNull()?.trim().orEmpty()
            if (first.isNotEmpty()) listOf(first) else emptyList()
        }
        if (tokens.isEmpty()) return false

        var clicked = 0
        val clickedLetters = HashSet<String>()
        for (tok in tokens) {
            val fresh = parseScreen(service.snapshotFullWebViewNodes(), screenH)
            val row = matchOptionRow(fresh.optionRows, tok) ?: continue
            val dedupKey = row.letter.ifBlank { row.text }
            if (dedupKey in clickedLetters) continue
            if (row.clickNode.selected || row.clickNode.checked) {
                clickedLetters.add(dedupKey)
                clicked++
                continue
            }
            if (scrollAndClickOptionRow(service, row, screenW, screenH)) {
                clickedLetters.add(dedupKey)
                clicked++
                delay(150L)
            }
        }
        return clicked > 0
    }

    /**
     * Detects multi-choice answers reliably on both exam pages (where qType is exposed) and
     * homework pages (where the section header's accessibility text is empty), while guarding
     * against splitting English word answers (e.g. "face", "add") on single-choice questions.
     */
    private fun looksLikeMultiChoiceAnswers(
        qType: String,
        rawAnswers: List<String>,
        optionRows: List<OptionRow>,
    ): Boolean {
        if (qType.contains("多选")) return true
        val cleaned = rawAnswers.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return false
        if (cleaned.size > 1) return true

        val single = cleaned.first()
        // Never split if an option's text literally matches the answer string.
        if (optionRows.any { it.text.isNotBlank() && it.text.trim().equals(single, ignoreCase = true) }) {
            return false
        }

        val availableLetters = optionRows.mapNotNull { it.letter.trim().uppercase().takeIf { l -> l.length == 1 } }.toSet()
        val separatedMatch = Regex("^[A-J](?:[,，、\\s;；/]+[A-J])+$").matches(single)
        val compactMatch = Regex("^[A-J]{2,10}$").matches(single)
        if (!separatedMatch && !compactMatch) return false

        val letters = Regex("[A-J]").findAll(single).map { it.value }.toList()
        if (letters.size < 2 || letters.toSet().size != letters.size) return false
        return availableLetters.isEmpty() || letters.all { it in availableLetters }
    }

    private suspend fun scrollAndClickOptionRow(
        service: ExamAccessibilityService,
        initialRow: OptionRow,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        var row = initialRow
        var tries = 0
        var lastTop = row.clickNode.top
        var stagnantCount = 0
        while (!isNodeOnScreen(row.clickNode, screenH) && tries < 8) {
            val needDown = row.clickNode.top >= screenH - 260 || row.clickNode.bottom >= screenH - 220
            if (needDown) {
                service.swipeGesture(screenW * 0.5f, screenH * 0.72f, screenW * 0.5f, screenH * 0.30f, 240L)
            } else {
                service.swipeGesture(screenW * 0.5f, screenH * 0.34f, screenW * 0.5f, screenH * 0.74f, 240L)
            }
            delay(250L)
            val fresh = parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW)
            row = fresh.optionRows.firstOrNull {
                it.subGroupIndex == initialRow.subGroupIndex &&
                    ((initialRow.letter.isNotBlank() && it.letter.equals(initialRow.letter, ignoreCase = true)) ||
                        (initialRow.text.isNotBlank() && it.text == initialRow.text))
            } ?: break
            if (kotlin.math.abs(row.clickNode.top - lastTop) < 12) {
                stagnantCount++
                if (stagnantCount >= 2) break
            } else {
                stagnantCount = 0
                lastTop = row.clickNode.top
            }
            tries++
        }

        val c = row.clickNode
        if (c.right <= c.left || c.bottom <= c.top) return false
        val (tapX, tapY) = computeSafeOptionTapPoint(row, 240f, (screenH - 220).toFloat())
        if (row.imageLeft != null) {
            Log.d(TAG, "Image-option ${row.letter} safeTap=(${tapX.toInt()}, ${tapY.toInt()}) imgLeft=${row.imageLeft} row=[${c.left}..${c.right}]")
        }
        val clicked = service.clickPoint(tapX, tapY)
        if (clicked && (row.imageLeft != null || parseScreen(service.snapshotFullWebViewNodes(), screenH).hasContentImage)) {
            recoverIfImageLightboxOpened(service, row, tapY, screenW, screenH)
        }
        return clicked
    }

    /**
     * Compute a click coordinate strictly on the option's left letter badge and well to the left
     * of any embedded option image (e.g. Q20/Q24 where letter A is [85..118] and image starts at 159),
     * preventing accidental image lightbox zoom.
     */
    private fun computeSafeOptionTapPoint(
        row: OptionRow,
        minY: Float,
        maxY: Float,
    ): Pair<Float, Float> {
        val c = row.clickNode
        val clampedMaxY = maxY.coerceAtLeast(minY)
        if (row.isHorizontalChip) {
            val cx = (c.left + c.right) / 2f
            val cy = ((c.top + c.bottom) / 2f).coerceIn(minY, clampedMaxY)
            return cx to cy
        }

        val letter = row.letterNode
        val imgLeft = row.imageLeft
        val minSafeX = (c.left + 12).toFloat()
        val maxSafeX = if (imgLeft != null && imgLeft > c.left + 26) {
            (imgLeft - 18f).coerceAtLeast(minSafeX)
        } else {
            (c.right - 10).coerceAtLeast(c.left + 12).toFloat()
        }

        val tapX = when {
            letter != null && letter.right > letter.left -> {
                ((letter.left + letter.right) / 2f).coerceIn(minSafeX, maxSafeX)
            }
            imgLeft != null && imgLeft > c.left + 26 -> {
                ((c.left + imgLeft) / 2f).coerceIn(minSafeX, maxSafeX)
            }
            else -> {
                val safeMargin = minOf(48f, (c.right - c.left) * 0.06f)
                (c.left + safeMargin).coerceIn(minSafeX, maxSafeX)
            }
        }

        val tapY = if (letter != null && letter.bottom > letter.top && letter.top >= c.top - 10 && letter.bottom <= c.bottom + 10) {
            ((letter.top + letter.bottom) / 2f).coerceIn(minY, clampedMaxY)
        } else {
            ((c.top + c.bottom) / 2f).coerceIn(minY, clampedMaxY)
        }
        return tapX to tapY
    }

    private suspend fun recoverIfImageLightboxOpened(
        service: ExamAccessibilityService,
        row: OptionRow,
        tapY: Float,
        screenW: Int,
        screenH: Int,
    ) {
        delay(240L)
        if (!dismissImageLightboxIfPresent(service, screenW, screenH)) return

        // Re-check whether the option was already selected before lightbox opened (event bubbling).
        // Only retry-click at the far-left safe margin if it is still unselected and clickable.
        val afterNodes = service.snapshotFullWebViewNodes()
        val afterParsed = parseScreen(afterNodes, screenH)
        val refreshed = afterParsed.optionRows.firstOrNull {
            it.subGroupIndex == row.subGroupIndex &&
                ((row.letter.isNotBlank() && it.letter.equals(row.letter, ignoreCase = true)) ||
                    (row.text.isNotBlank() && it.text == row.text))
        }
        val alreadySelected = refreshed != null &&
            (refreshed.clickNode.selected || refreshed.clickNode.checked || !refreshed.clickNode.clickable)
        if (!alreadySelected) {
            val target = refreshed ?: row
            val retryX = (target.clickNode.left + 18f)
                .coerceIn(24f, ((target.imageLeft ?: (target.clickNode.left + 60)) - 20).coerceAtLeast(24).toFloat())
            Log.i(TAG, "Retrying option ${target.letter} at far-left safe margin (${retryX.toInt()}, ${tapY.toInt()}) after lightbox close")
            service.clickPoint(retryX, tapY)
            delay(200L)
            dismissImageLightboxIfPresent(service, screenW, screenH)
        }
    }

    private fun matchOptionRow(rows: List<OptionRow>, rawToken: String): OptionRow? {
        val clean = rawToken.trim()
        if (clean.isEmpty() || rows.isEmpty()) return null

        val normJudge = when (clean.lowercase()) {
            "对", "正确", "true", "t", "√", "yes", "是" -> "对"
            "错", "错误", "false", "f", "×", "no", "否" -> "错"
            else -> null
        }
        if (normJudge != null) {
            rows.firstOrNull { r ->
                val t = r.text.trim()
                if (normJudge == "对") {
                    t == "对" || t == "正确" || t.equals("true", ignoreCase = true) || t == "√"
                } else {
                    t == "错" || t == "错误" || t.equals("false", ignoreCase = true) || t == "×"
                }
            }?.let { return it }

            // Homework WebView true/false pages often omit the visible "对"/"错" labels from the
            // accessibility tree, leaving exactly two blank-text rows: A (对) and B (错).
            if (rows.size == 2 && rows.all { it.text.isBlank() }) {
                val optA = rows.firstOrNull { it.letter.equals("A", ignoreCase = true) }
                val optB = rows.firstOrNull { it.letter.equals("B", ignoreCase = true) }
                if (optA != null && optB != null) {
                    return if (normJudge == "对") optA else optB
                }
            }
        }

        val leadingLetter = Regex("^([A-Za-z])(?:[.\\s、)）:]|$)").find(clean)?.groupValues?.get(1)?.uppercase()
        if (leadingLetter != null) {
            rows.firstOrNull { it.letter.equals(leadingLetter, ignoreCase = true) }?.let { return it }
        }

        rows.firstOrNull { it.text.equals(clean, ignoreCase = true) }?.let { return it }
        rows.firstOrNull { it.text.isNotBlank() && (it.text.contains(clean, ignoreCase = true) || clean.contains(it.text, ignoreCase = true)) }?.let { return it }

        return null
    }

    private fun expandLetterTokens(answers: List<String>): List<String> {
        val out = ArrayList<String>()
        for (a in answers) {
            val s = a.trim()
            if (s.isEmpty()) continue
            if (Regex("^[A-Za-z]{2,10}$").matches(s)) {
                for (ch in s) out.add(ch.uppercaseChar().toString())
            } else if (Regex("^[A-Za-z](?:[,，、\\s;；/\\->→]+[A-Za-z])+$").matches(s)) {
                Regex("[A-Za-z]").findAll(s).forEach { m -> out.add(m.value.uppercase()) }
            } else {
                out.add(s)
            }
        }
        return out
    }

    private fun expandChoiceTokensForSingleOrMulti(raw: String, isMulti: Boolean): List<String> {
        val s = raw.trim()
        if (s.isEmpty()) return emptyList()
        return if (isMulti) expandLetterTokens(listOf(s)) else listOf(s)
    }

    private fun stripMarkdownCodeFence(raw: String): String {
        val trimmed = raw.trim()
        val m = Regex("^```[a-zA-Z0-9+#_-]*\\s*\\n([\\s\\S]*?)\\n```$").find(trimmed)
        return m?.groupValues?.get(1)?.trimEnd() ?: trimmed
    }

    private fun findEditableByIndex(
        service: ExamAccessibilityService,
        index: Int,
        screenH: Int,
    ): RawTreeNode? {
        val parsed = parseScreen(service.snapshotFullWebViewNodes(), screenH)
        return parsed.editables.getOrNull(index)
    }

    private fun isNodeOnScreen(node: RawTreeNode, screenH: Int): Boolean {
        val w = node.right - node.left
        val h = node.bottom - node.top
        if (w <= 6 || h <= 6) return false
        val cy = (node.top + node.bottom) / 2
        return cy in 230..(screenH - 210)
    }

    private suspend fun jumpToQuestionOne(
        service: ExamAccessibilityService,
        screenW: Int,
        screenH: Int,
        onStatus: (String, Int, Boolean) -> Unit,
    ): Boolean {
        dismissBlockingModalsIfPresent(service)
        val nodes = service.snapshotFullWebViewNodes()
        val parsed = parseScreen(nodes, screenH, screenW)
        if (isAtFirstQuestion(parsed)) return true

        if (jumpToQuestionByNumber(service, "1", screenW, screenH)) {
            Log.i(TAG, "Jumped cleanly to Q1 via 答题卡")
            return true
        }

        // Fallback: click 上一题 repeatedly until Q1 reached
        for (i in 0 until MAX_EXAM_QUESTIONS) {
            if (!currentCoroutineContext().isActive) return false
            if (!waitIfSecurityInterruptActive(service, onStatus, 0)) return false
            dismissBlockingModalsIfPresent(service)
            val cur = parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW)
            if (isAtFirstQuestion(cur)) return true
            val prev = cur.prevButton ?: return true
            val moved = clickPrevAndWaitChange(service, prev, cur.signature, cur.qNum, screenW, screenH, onStatus)
            if (!moved) break
        }
        return isAtFirstQuestion(parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW))
    }

    private suspend fun jumpToQuestionByNumber(
        service: ExamAccessibilityService,
        targetNum: String,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        dismissBlockingModalsIfPresent(service)
        val parsed = parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW)
        if (parsed.qNum == targetNum) return true

        val sheetBtn = parsed.sheetButton
        val tappedSheet = if (sheetBtn != null && sheetBtn.right > sheetBtn.left && sheetBtn.bottom > sheetBtn.top) {
            service.clickRect(sheetBtn.left, sheetBtn.top, sheetBtn.right, sheetBtn.bottom)
        } else {
            service.clickPoint(screenW * 0.92f, 295f)
        }
        if (!tappedSheet) return false

        delay(750L)
        val targetInt = targetNum.toIntOrNull() ?: 1
        var sawFullScreenSheet = false
        for (scrollTry in 0..5) {
            val sheetNodes = service.snapshotFullWebViewNodes()
            val isFullScreenSheet = sheetNodes.any {
                it.viewId == "com.chaoxing.mobile:id/toolbar_tv_title" && it.text.trim() == "答题卡"
            }
            if (isFullScreenSheet) sawFullScreenSheet = true
            val minTop = if (isFullScreenSheet) 260 else (screenH * 0.40f).toInt()
            val maxBottom = if (isFullScreenSheet) screenH - 120 else screenH - 180
            val qBtn = sheetNodes.firstOrNull { n ->
                n.top >= minTop && n.bottom <= maxBottom &&
                    n.right > n.left && n.bottom > n.top &&
                    (!isFullScreenSheet || n.clickable) &&
                    (n.contentDesc.trim() == targetNum || n.text.trim() == targetNum)
            }
            if (qBtn != null) {
                service.clickRect(qBtn.left, qBtn.top, qBtn.right, qBtn.bottom)
                delay(800L)
                dismissBlockingModalsIfPresent(service)
                waitUntilLoadingFinished(service)
                val afterNodes = service.snapshotFullWebViewNodes()
                val after = parseScreen(afterNodes, screenH, screenW)
                val stillOnFullScreenSheet = afterNodes.any {
                    it.viewId == "com.chaoxing.mobile:id/toolbar_tv_title" && it.text.trim() == "答题卡"
                }
                return after.qNum == targetNum ||
                    (targetNum == "1" && isAtFirstQuestion(after)) ||
                    (isFullScreenSheet && !stillOnFullScreenSheet && (after.nextButton != null || after.prevButton != null))
            }
            if (isFullScreenSheet) {
                if (targetInt <= 15) {
                    service.swipeGesture(screenW * 0.5f, screenH * 0.35f, screenW * 0.5f, screenH * 0.82f, 260L)
                } else {
                    service.swipeGesture(screenW * 0.5f, screenH * 0.78f, screenW * 0.5f, screenH * 0.32f, 260L)
                }
            } else if (targetInt <= 12) {
                service.swipeGesture(screenW * 0.5f, screenH * 0.52f, screenW * 0.5f, screenH * 0.84f, 260L)
            } else {
                service.swipeGesture(screenW * 0.5f, screenH * 0.78f, screenW * 0.5f, screenH * 0.44f, 260L)
            }
            delay(450L)
        }
        // Close 答题卡 overlay safely (back button for fullscreen homework sheet; dimmed backdrop for exam sheet)
        if (sawFullScreenSheet) {
            if (!service.clickNodeByViewId("com.chaoxing.mobile:id/web_toolbar_left_action2")) {
                service.dismissOverlayBack()
            }
        } else {
            service.clickPoint(screenW * 0.5f, 520f)
        }
        delay(350L)
        return false
    }

    private fun isAtFirstQuestion(parsed: ParsedScreen): Boolean {
        if (parsed.qNum == "1") return true
        return parsed.prevButton == null && parsed.nextButton != null
    }

    private suspend fun clickNextAndWaitChange(
        service: ExamAccessibilityService,
        nextBtn: RawTreeNode,
        beforeSig: String,
        beforeNum: String,
        screenW: Int,
        screenH: Int,
        onStatus: (String, Int, Boolean) -> Unit,
        solvedCount: Int,
    ): Boolean {
        if (isForbiddenNode(nextBtn)) return false
        val tapX = nextBtn.left + (nextBtn.right - nextBtn.left) * 0.72f
        val tapY = (nextBtn.top + nextBtn.bottom) / 2f

        for (attempt in 1..3) {
            if (!currentCoroutineContext().isActive) return false
            if (!waitIfSecurityInterruptActive(service, onStatus, solvedCount)) return false

            if (attempt == 1) {
                service.clickPoint(tapX, tapY)
            } else {
                dismissBlockingModalsIfPresent(service)
                // Before retrying a click, double-check we didn't already advance or start loading!
                if (isLoadingSpinnerVisible(service.snapshotFullWebViewNodes())) {
                    waitUntilLoadingFinished(service)
                }
                val mid = parseScreen(service.snapshotFullWebViewNodes(), screenH, screenW)
                if ((mid.qNum.isNotBlank() && mid.qNum != beforeNum) ||
                    (mid.signature.isNotBlank() && mid.signature != beforeSig)
                ) {
                    waitUntilLoadingFinished(service)
                    return true
                }
                if (mid.isExplicitLastPage) return false

                val freshNext = mid.nextButton ?: nextBtn
                val actionClicked = if (freshNext.viewId.isNotBlank()) {
                    service.clickNodeByViewId(freshNext.viewId)
                } else {
                    false
                }
                if (!actionClicked) {
                    val fx = freshNext.left + (freshNext.right - freshNext.left) * 0.72f
                    val fy = (freshNext.top + freshNext.bottom) / 2f
                    service.clickPoint(fx, fy)
                }
            }

            if (waitAfterNavClick(service, beforeSig, beforeNum, screenW, screenH, onStatus, solvedCount, timeoutMs = 4500L)) {
                return true
            }
        }
        return false
    }

    private suspend fun clickPrevAndWaitChange(
        service: ExamAccessibilityService,
        prevBtn: RawTreeNode,
        beforeSig: String,
        beforeNum: String,
        screenW: Int,
        screenH: Int,
        onStatus: (String, Int, Boolean) -> Unit,
    ): Boolean {
        service.clickRect(prevBtn.left, prevBtn.top, prevBtn.right, prevBtn.bottom)
        return waitAfterNavClick(service, beforeSig, beforeNum, screenW, screenH, onStatus, 0, timeoutMs = 4000L)
    }

    private suspend fun waitAfterNavClick(
        service: ExamAccessibilityService,
        beforeSig: String,
        beforeNum: String,
        screenW: Int,
        screenH: Int,
        onStatus: (String, Int, Boolean) -> Unit,
        solvedCount: Int,
        timeoutMs: Long = 4500L,
    ): Boolean {
        var deadline = System.currentTimeMillis() + timeoutMs
        val hardMaxDeadline = System.currentTimeMillis() + WEAK_NET_LOADING_MAX_MS
        var modalHandled = false
        while (System.currentTimeMillis() < deadline) {
            delay(220L)
            if (!currentCoroutineContext().isActive) return false

            val nodes = service.snapshotFullWebViewNodes()
            if (detectSecurityInterrupt(nodes) != null) {
                if (!waitIfSecurityInterruptActive(service, onStatus, solvedCount)) return false
                deadline = minOf(hardMaxDeadline, System.currentTimeMillis() + 3500L)
                continue
            }
            val retryBtn = findNetworkRetryButton(nodes)
            if (retryBtn != null) {
                Log.w(TAG, "Weak-network retry prompt detected during nav; tapping '${retryBtn.text}'")
                service.clickRect(retryBtn.left, retryBtn.top, retryBtn.right, retryBtn.bottom)
                deadline = minOf(hardMaxDeadline, System.currentTimeMillis() + 4500L)
                delay(450L)
                continue
            }
            if (isLoadingSpinnerVisible(nodes)) {
                // Weak network still loading — extend deadline instead of firing a duplicate next click!
                deadline = minOf(hardMaxDeadline, maxOf(deadline, System.currentTimeMillis() + 2200L))
                continue
            }

            val cur = parseScreen(nodes, screenH, screenW)
            if (cur.leaveExamContinueBtn != null) {
                service.clickRect(
                    cur.leaveExamContinueBtn.left,
                    cur.leaveExamContinueBtn.top,
                    cur.leaveExamContinueBtn.right,
                    cur.leaveExamContinueBtn.bottom,
                )
                deadline = minOf(hardMaxDeadline, System.currentTimeMillis() + 3000L)
                delay(320L)
                continue
            }
            if (cur.modalConfirmBounds != null && !modalHandled) {
                modalHandled = true
                clickModalConfirmButton(service, cur.modalConfirmBounds)
                deadline = minOf(hardMaxDeadline, System.currentTimeMillis() + 3200L)
                delay(340L)
                continue
            }
            if ((cur.qNum.isNotBlank() && cur.qNum != beforeNum) ||
                (cur.signature.isNotBlank() && cur.signature != beforeSig)
            ) {
                waitUntilLoadingFinished(service)
                return true
            }
        }
        return false
    }

    private fun isLoadingSpinnerVisible(nodes: List<RawTreeNode>): Boolean =
        nodes.any { it.viewId == "com.chaoxing.mobile:id/loading_view" && it.visibleToUser }

    private fun isBlankExamScreen(parsed: ParsedScreen): Boolean =
        parsed.stemLines.isEmpty() &&
            parsed.optionRows.isEmpty() &&
            parsed.editables.isEmpty() &&
            parsed.lazyEditorAnchor == null &&
            parsed.matchingLeftNodes.isEmpty() &&
            !parsed.hasContentImage &&
            !parsed.requiresManualAttachment

    private suspend fun waitUntilLoadingFinished(service: ExamAccessibilityService) {
        val (screenW, screenH) = service.getScreenBounds()
        val deadline = System.currentTimeMillis() + WEAK_NET_LOADING_MAX_MS
        var sawSpinnerOrBlank = false
        while (System.currentTimeMillis() < deadline) {
            if (!currentCoroutineContext().isActive) return
            val nodes = service.snapshotFullWebViewNodes()
            val retryBtn = findNetworkRetryButton(nodes)
            if (retryBtn != null) {
                Log.w(TAG, "Weak-network retry prompt detected; tapping '${retryBtn.text}'")
                service.clickRect(retryBtn.left, retryBtn.top, retryBtn.right, retryBtn.bottom)
                sawSpinnerOrBlank = true
                delay(500L)
                continue
            }
            val loading = isLoadingSpinnerVisible(nodes)
            val parsed = parseScreen(nodes, screenH, screenW)
            val blank = isBlankExamScreen(parsed) && detectSecurityInterrupt(nodes) == null
            if (!loading && !blank) {
                if (sawSpinnerOrBlank) {
                    delay(340L) // Allow images/UEditor layout pass right after slow load settles
                } else {
                    delay(180L)
                }
                return
            }
            sawSpinnerOrBlank = true
            delay(240L)
        }
    }

    private fun detectSecurityInterrupt(nodes: List<RawTreeNode>): String? {
        if (nodes.isEmpty()) return null
        val joined = nodes.joinToString(" ") { "${it.text} ${it.contentDesc}" }
        for (kw in SECURITY_CRITICAL_KEYWORDS) {
            if (joined.contains(kw)) return "严重考试告警（$kw）"
        }
        for (kw in SECURITY_FACE_KEYWORDS) {
            if (joined.contains(kw)) return "人脸/身份核验（$kw）"
        }
        for (kw in SECURITY_CAPTCHA_KEYWORDS) {
            if (joined.contains(kw)) return "安全验证（滑块/拼图）"
        }
        return null
    }

    /**
     * Pure read-only pause when Chaoxing displays CAPTCHA / Face / Liveness verification.
     * NEVER clicks or attempts to bypass verification; alerts user via Live Update (`。` dot)
     * and seamlessly resumes from the exact same question once verification clears.
     */
    private suspend fun waitIfSecurityInterruptActive(
        service: ExamAccessibilityService,
        onStatus: (String, Int, Boolean) -> Unit,
        solvedCount: Int,
    ): Boolean {
        val initialReason = detectSecurityInterrupt(service.snapshotFullWebViewNodes()) ?: return true
        Log.w(TAG, "Security/verification interrupt detected: $initialReason; pausing for manual user completion")
        onStatus("需人工处理：$initialReason（完成后自动继续）", solvedCount, true)

        val deadline = System.currentTimeMillis() + SECURITY_WAIT_MAX_MS
        while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline) {
            delay(900L)
            val nodes = service.snapshotFullWebViewNodes()
            val curReason = detectSecurityInterrupt(nodes)
            if (curReason == null) {
                val hasExamAnchors = nodes.any { n ->
                    n.viewId == "nextQuestion" || n.viewId == "preQuestion" ||
                        n.viewId == "topreview2" || n.viewId == "submitTest" ||
                        (n.text == "答题卡" && n.top < 420)
                }
                if (hasExamAnchors) {
                    delay(800L)
                    if (detectSecurityInterrupt(service.snapshotFullWebViewNodes()) == null) {
                        Log.i(TAG, "Security/verification cleared by user; resuming seamlessly")
                        onStatus("验证已完成，正在继续作答...", solvedCount, false)
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun findNetworkRetryButton(nodes: List<RawTreeNode>): RawTreeNode? {
        val hasNetErr = nodes.any { n ->
            val t = "${n.text} ${n.contentDesc}"
            NETWORK_RETRY_CONTEXT_KEYWORDS.any { t.contains(it) }
        }
        if (!hasNetErr) return null
        return nodes.firstOrNull { n ->
            n.right > n.left && n.bottom > n.top && !isForbiddenNode(n) &&
                NETWORK_RETRY_BTN_KEYWORDS.any { n.text.trim() == it || n.contentDesc.trim() == it }
        }
    }

    private suspend fun dismissBlockingModalsIfPresent(service: ExamAccessibilityService): Boolean {
        val (screenW, screenH) = service.getScreenBounds()
        var dismissed = false
        for (attempt in 0..2) {
            val nodes = service.snapshotFullWebViewNodes()
            // Never click anything while CAPTCHA / Face verification is on screen!
            if (detectSecurityInterrupt(nodes) != null) return dismissed

            val retryBtn = findNetworkRetryButton(nodes)
            if (retryBtn != null) {
                Log.w(TAG, "Auto-clicking weak-network retry button '${retryBtn.text}'")
                service.clickRect(retryBtn.left, retryBtn.top, retryBtn.right, retryBtn.bottom)
                delay(500L)
                dismissed = true
                continue
            }
            val leaveContinue = findLeaveExamContinueButton(nodes)
            if (leaveContinue != null) {
                Log.d(TAG, "Auto-dismissing Chaoxing leave/switch-screen prompt via ${leaveContinue.text}")
                service.clickRect(leaveContinue.left, leaveContinue.top, leaveContinue.right, leaveContinue.bottom)
                delay(420L)
                dismissed = true
                continue
            }
            val confirmNode = findUnansweredModalConfirmNode(nodes)
            if (confirmNode != null) {
                clickModalConfirmButton(service, confirmNode)
                delay(420L)
                dismissed = true
                continue
            }
            if (dismissImageLightboxIfPresent(service, screenW, screenH, preCapturedNodes = nodes)) {
                dismissed = true
                continue
            }
            break
        }
        return dismissed
    }

    private enum class LightboxKind { NONE, WEBVIEW_DIALOG, NATIVE_PREVIEW }

    private fun detectImageLightbox(
        nodes: List<RawTreeNode>,
        screenW: Int,
        screenH: Int,
    ): LightboxKind {
        if (nodes.isEmpty() || screenW <= 0 || screenH <= 0) return LightboxKind.NONE
        // Never misclassify Chaoxing's text modals (leave-exam or unanswered sub-question) as image lightboxes.
        if (findLeaveExamContinueButton(nodes) != null || findUnansweredModalConfirmNode(nodes) != null) {
            return LightboxKind.NONE
        }

        val hasFullscreenWebDialog = nodes.any { n ->
            (n.className.endsWith(".AlertDialog") || n.className.endsWith(".Dialog")) &&
                (n.right - n.left) >= (screenW * 0.85f).toInt() &&
                (n.bottom - n.top) >= (screenH * 0.60f).toInt()
        }
        val hasBottomCounter = nodes.any { n ->
            n.top >= (screenH * 0.72f).toInt() &&
                LIGHTBOX_COUNTER_REGEX.matches(n.text.trim())
        }
        val hasWidePreviewImage = nodes.any { n ->
            (n.className.endsWith(".Image") || n.className.endsWith(".ImageView")) &&
                (n.right - n.left) >= (screenW * 0.78f).toInt() &&
                n.top >= 220 &&
                n.bottom <= screenH - 120
        }
        if (hasFullscreenWebDialog && (hasBottomCounter || hasWidePreviewImage)) {
            return LightboxKind.WEBVIEW_DIALOG
        }

        val hasExplicitCue = nodes.any { n ->
            val combined = "${n.text} ${n.contentDesc}"
            LIGHTBOX_TEXT_CUES.any { combined.contains(it) }
        }
        val hasExamAnchors = nodes.any { n ->
            n.viewId == "nextQuestion" || n.viewId == "preQuestion" ||
                n.viewId == "topreview2" || n.viewId == "submitTest" ||
                (n.text == "答题卡" && n.top < 420)
        }
        if (hasExplicitCue && !hasExamAnchors) {
            return LightboxKind.NATIVE_PREVIEW
        }
        if (!hasExamAnchors && hasWidePreviewImage) {
            val nonEmptyTexts = nodes.count { it.text.isNotBlank() && it.top >= 220 }
            if (nonEmptyTexts <= 4) {
                return LightboxKind.NATIVE_PREVIEW
            }
        }
        return LightboxKind.NONE
    }

    private suspend fun dismissImageLightboxIfPresent(
        service: ExamAccessibilityService,
        screenW: Int,
        screenH: Int,
        preCapturedNodes: List<RawTreeNode>? = null,
    ): Boolean {
        val initialNodes = preCapturedNodes ?: service.snapshotFullWebViewNodes()
        val kind = detectImageLightbox(initialNodes, screenW, screenH)
        if (kind == LightboxKind.NONE) return false

        Log.w(TAG, "Image lightbox detected ($kind); closing safely")
        if (kind == LightboxKind.WEBVIEW_DIALOG) {
            // Chaoxing's WebView DOM lightbox (`AlertDialog` overlay): tap upper black backdrop
            // so we NEVER risk triggering WebView back navigation out of the exam!
            val backdropY = (screenH * 0.22f).coerceIn(280f, 560f)
            service.clickPoint(screenW * 0.50f, backdropY)
            delay(340L)
            if (detectImageLightbox(service.snapshotFullWebViewNodes(), screenW, screenH) != LightboxKind.NONE) {
                service.clickPoint(screenW * 0.50f, screenH * 0.50f)
                delay(320L)
            }
        } else {
            // Separate native image preview Activity (no exam anchors present): safe to send BACK.
            service.dismissOverlayBack()
            delay(380L)
            if (detectImageLightbox(service.snapshotFullWebViewNodes(), screenW, screenH) != LightboxKind.NONE) {
                service.clickPoint(screenW * 0.50f, screenH * 0.50f)
                delay(320L)
            }
        }
        return true
    }

    private fun findLeaveExamContinueButton(nodes: List<RawTreeNode>): RawTreeNode? {
        if (detectSecurityInterrupt(nodes) != null) return null
        val hasLeavePrompt = nodes.any {
            it.text.contains("离开考试提示") ||
                it.text.contains("离开考试，请不要中途离开") ||
                it.text.contains("切屏") ||
                it.text.contains("已离开考试页面")
        }
        if (!hasLeavePrompt) return null
        return nodes.firstOrNull {
            it.right > it.left && it.bottom > it.top && !isForbiddenNode(it) &&
                (it.text == "继续考试" || it.text == "继续答题" || it.text == "我知道了" || it.text == "确定")
        }
    }

    private suspend fun clickModalConfirmButton(
        service: ExamAccessibilityService,
        confirmNode: RawTreeNode,
    ) {
        val w = confirmNode.right - confirmNode.left
        val cy = (confirmNode.top + confirmNode.bottom) / 2f
        val cx = if (confirmNode.text.contains("取消") && confirmNode.text.contains("确定")) {
            confirmNode.left + w * 0.75f
        } else {
            confirmNode.left + w * 0.50f
        }
        Log.d(TAG, "Auto-confirming unanswered sub-question modal at (${cx.toInt()}, ${cy.toInt()})")
        service.clickPoint(cx, cy)
    }

    private fun findUnansweredModalConfirmNode(nodes: List<RawTreeNode>): RawTreeNode? {
        val hasUnansweredPrompt = nodes.any {
            it.text.contains("仍有小题未作答") || (it.text.contains("未作答") && it.text.contains("下一题"))
        }
        if (!hasUnansweredPrompt) return null
        return nodes.firstOrNull {
            it.right > it.left && it.bottom > it.top &&
                (it.text == "确定取消" || it.text == "取消确定" || it.text == "确定")
        }
    }

    private fun shouldCaptureScreenshotForScan(parsed: ParsedScreen): Boolean {
        if (parsed.hasContentImage) return true
        if (parsed.qType in IMAGE_PREFERRED_TYPES) return true
        val stemLen = parsed.stemLines.sumOf { it.length }
        if (stemLen < 4) return true
        if (parsed.optionRows.isNotEmpty() && parsed.optionRows.all { it.text.isBlank() } && parsed.subTabs.isEmpty()) return true
        return false
    }

    /**
     * Capture 1 screenshot for normal image questions, and up to 3 sequential vertical screenshots
     * when long stems/images/5+ options overflow past the visible viewport.
     */
    private suspend fun captureQuestionScreenshots(
        service: ExamAccessibilityService,
        initialParsed: ParsedScreen,
        screenW: Int,
        screenH: Int,
    ): List<String> {
        val shots = ArrayList<String>(3)
        val first = captureCompressedScreenshot(service)
        if (first.isNotBlank()) shots.add(first)
        if (!initialParsed.hasOffscreenVisualContent || initialParsed.subTabs.size >= 2) {
            return shots
        }

        var prevAnchorY = findScrollAnchorY(service.snapshotFullWebViewNodes(), screenH)
        var swipesDone = 0
        for (extra in 1..2) {
            if (!currentCoroutineContext().isActive) break
            service.swipeGesture(screenW * 0.5f, screenH * 0.76f, screenW * 0.5f, screenH * 0.24f, 280L)
            delay(360L)
            val afterNodes = service.snapshotFullWebViewNodes()
            val curAnchorY = findScrollAnchorY(afterNodes, screenH)
            if (prevAnchorY != null && curAnchorY != null && kotlin.math.abs(curAnchorY - prevAnchorY) < 60) {
                break // Reached bottom; avoid capturing duplicate screenshot
            }
            swipesDone++
            prevAnchorY = curAnchorY
            val nextShot = captureCompressedScreenshot(service)
            if (nextShot.isNotBlank()) shots.add(nextShot)
            val afterParsed = parseScreen(afterNodes, screenH, screenW)
            if (!afterParsed.hasOffscreenVisualContent) break
        }

        // Scroll cleanly back toward top so nextQuestion & state remain predictable
        repeat(swipesDone) {
            service.swipeGesture(screenW * 0.5f, screenH * 0.28f, screenW * 0.5f, screenH * 0.80f, 240L)
            delay(200L)
        }
        return shots
    }

    private fun findScrollAnchorY(nodes: List<RawTreeNode>, screenH: Int): Int? {
        val candidate = nodes.lastOrNull { n ->
            n.top in 450..(screenH + 800) &&
                n.bottom > n.top + 8 &&
                (n.className.endsWith(".Image") || OPTION_LETTER_REGEX.matches(n.text))
        }
        return candidate?.top
    }

    private suspend fun captureCompressedScreenshot(service: ExamAccessibilityService): String {
        val bmp = service.takeScreenshotBitmap() ?: return ""
        return try {
            val scaled = scaleBitmapIfNeeded(bmp, maxDim = 1080)
            try {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            } finally {
                if (scaled !== bmp) scaled.recycle()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Screenshot compress failed", t)
            ""
        } finally {
            bmp.recycle()
        }
    }

    private fun scaleBitmapIfNeeded(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        if (longest <= maxDim || w <= 0 || h <= 0) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    private fun isForbiddenNode(node: RawTreeNode): Boolean {
        if (node.viewId.equals("topreview2", ignoreCase = true) ||
            node.viewId.contains("submit", ignoreCase = true)
        ) {
            return true
        }
        val combined = "${node.text} ${node.contentDesc}"
        return FORBIDDEN_KEYWORDS.any { combined.contains(it) }
    }

    private fun parseScreen(nodes: List<RawTreeNode>, screenH: Int, screenW: Int = 1080): ParsedScreen {
        var qNum = ""
        var qType = ""
        var nextBtn: RawTreeNode? = null
        var prevBtn: RawTreeNode? = null
        var sheetBtn: RawTreeNode? = null
        var lazyEditorAnchor: RawTreeNode? = null
        var compositeDrawerBounds: RawTreeNode? = null
        var isExplicitLastPage = false
        var progressCurrent = 0
        var progressTotal = 0
        val subTabs = ArrayList<RawTreeNode>()
        val editables = ArrayList<RawTreeNode>()
        val stemLines = ArrayList<String>()
        var hasContentImage = false
        var hasOffscreenImage = false
        var hasAttachmentCue = false

        val modalConfirm = findUnansweredModalConfirmNode(nodes)
        val leaveContinue = findLeaveExamContinueButton(nodes)

        // Pass 1: Identify navigation, progress, question number/type, sub-tabs, editables, lazy UEditor, and content images
        for (n in nodes) {
            if (n.viewId == "topreview2" || n.text.contains("已经是最后一题了")) {
                isExplicitLastPage = true
                continue
            }
            if (n.viewId == "nextQuestion" || (n.clickable && (n.contentDesc == "下一题" || n.text == "下一题"))) {
                if (!isForbiddenNode(n) && n.right > n.left && n.bottom > n.top) {
                    nextBtn = n
                }
                continue
            }
            if (n.viewId == "preQuestion" || (n.clickable && (n.contentDesc == "上一题" || n.text == "上一题"))) {
                if (n.right > n.left && n.bottom > n.top) {
                    prevBtn = n
                }
                continue
            }
            if (n.text.trim() == "答题卡" && n.right > n.left && n.bottom > n.top) {
                if (n.clickable && n.top < 420) {
                    sheetBtn = n
                } else if (sheetBtn == null && n.top >= 420) {
                    // Homework pages place "答题卡 " in the bottom bar inside a clickable View container.
                    sheetBtn = n
                }
                continue
            }
            if (progressTotal == 0 && n.top in 220..380 && n.text.isNotBlank()) {
                val pm = PROGRESS_HEADER_REGEX.find(n.text.trim())
                if (pm != null) {
                    progressCurrent = pm.groupValues[1].toIntOrNull() ?: 0
                    progressTotal = pm.groupValues[2].toIntOrNull() ?: 0
                }
            }

            if (n.viewId.startsWith("com.chaoxing.mobile:id/")) continue
            if (n.bottom <= 230 && n.bottom > 0) continue

            if (n.viewId == "page" && n.bottom - n.top > 150 && n.top >= 400) {
                compositeDrawerBounds = n
            }

            if (n.viewId.startsWith("ans-inner-editor") || n.viewId.startsWith("ananas-editor")) {
                if (lazyEditorAnchor == null || n.viewId.startsWith("ans-inner-editor")) {
                    lazyEditorAnchor = n
                }
            }

            if (qType.isEmpty() && n.text.isNotBlank()) {
                val tm = SECTION_TYPE_REGEX.find(n.text.trim())
                if (tm != null) {
                    qType = tm.groupValues[1]
                    continue
                }
            }

            if (qNum.isEmpty() && n.top in 450..620 && n.left < 160 && n.text.isNotBlank()) {
                val nm = QUESTION_NUM_REGEX.find(n.text.trim())
                if (nm != null) {
                    qNum = nm.groupValues[1]
                    continue
                }
            }

            if (SUB_TAB_REGEX.matches(n.text.replace(" ", ""))) {
                subTabs.add(n)
                continue
            }

            if (n.editable) {
                editables.add(n)
            }

            val combinedCue = "${n.text} ${n.contentDesc}"
            if (!hasAttachmentCue && n.top >= 450 && MANUAL_ATTACHMENT_KEYWORDS.any { combinedCue.contains(it) }) {
                hasAttachmentCue = true
            }

            val isImg = n.className.endsWith(".Image") || n.className.endsWith(".ImageView")
            if (isImg) {
                val isMarkIcon = n.left > (screenW * 0.74f).toInt() && n.top < 520 && (n.right - n.left) < 80
                if (!isMarkIcon && n.top >= 450) {
                    if (n.top < screenH - 180) {
                        hasContentImage = true
                    }
                    if (n.bottom > screenH - 220 || n.top >= screenH - 220) {
                        hasContentImage = true
                        hasOffscreenImage = true
                    }
                }
            }
        }

        // Pass 2: Extract option rows (both vertical list options & horizontal letter chips like 共用选项题)
        val optionRows = extractOptionRows(nodes, screenH)

        // Pass 2.2: Matching / 连线题 two-column items (only when standard options & editables are absent)
        val matchingLeftNodes = ArrayList<RawTreeNode>()
        val matchingRightNodes = ArrayList<RawTreeNode>()
        if ((qType.contains("连线") || qType.contains("匹配")) && optionRows.isEmpty() && editables.isEmpty()) {
            val midX = (screenW * 0.48f).toInt()
            val candidates = nodes.filter { n ->
                n.top >= 580 && n.bottom < screenH - 180 &&
                    n.right > n.left + 20 && n.bottom > n.top + 20 &&
                    (n.right - n.left) < (screenW * 0.56f).toInt() &&
                    !n.viewId.startsWith("com.chaoxing.mobile:id/") &&
                    !isForbiddenNode(n) &&
                    n.text.isNotBlank() &&
                    n.text != "标记" && n.text != "上一题" && n.text != "下一题" &&
                    !SECTION_TYPE_REGEX.matches(n.text.trim()) &&
                    !QUESTION_NUM_REGEX.matches(n.text.trim())
            }
            for (cand in candidates.sortedBy { it.top }) {
                val cx = (cand.left + cand.right) / 2
                if (cx < midX) {
                    if (matchingLeftNodes.none { kotlin.math.abs(it.top - cand.top) < 24 }) {
                        matchingLeftNodes.add(cand)
                    }
                } else {
                    if (matchingRightNodes.none { kotlin.math.abs(it.top - cand.top) < 24 }) {
                        matchingRightNodes.add(cand)
                    }
                }
            }
        }

        // Pass 2.5: For composite questions, extract each sub-question's stem & sub-type appearing before its option group
        val subStems = LinkedHashMap<Int, String>()
        val subTypes = LinkedHashMap<Int, String>()
        if (subTabs.size >= 2) {
            val firstSubTabIdx = subTabs.first().index
            val groupStartIndices = optionRows.groupBy { it.subGroupIndex }
                .mapValues { (_, list) -> list.minOf { it.clickNode.index } }
            val sortedGroups = groupStartIndices.entries.sortedBy { it.key }
            for ((pos, entry) in sortedGroups.withIndex()) {
                val gIdx = entry.key
                val optStart = entry.value
                val prevEnd = if (pos == 0) {
                    subTabs.last().index + 1
                } else {
                    val prevGroup = sortedGroups[pos - 1].key
                    optionRows.filter { it.subGroupIndex == prevGroup }.maxOf { it.clickNode.index } + 1
                }
                val subParts = ArrayList<String>()
                for (n in nodes) {
                    if (n.index < maxOf(firstSubTabIdx, prevEnd) || n.index >= optStart) continue
                    if (n.className.endsWith(".Image") || n.className.endsWith(".ImageView")) continue
                    val t = n.text.trim()
                    if (t.isEmpty() || OPTION_LETTER_REGEX.matches(t) || SUB_TAB_REGEX.matches(t.replace(" ", ""))) continue
                    if (t == "下一题" || t == "上一题" || t == "标记") continue
                    subParts.add(t)
                }
                if (subParts.isNotEmpty()) {
                    val fullSubStem = subParts.joinToString(" ")
                    subStems[gIdx] = fullSubStem
                    SUB_TYPE_REGEX.find(fullSubStem)?.groupValues?.get(1)?.let { st ->
                        subTypes[gIdx] = st
                    }
                }
            }
        }

        // Pass 3: Collect main stem text (before sub-tabs or before options)
        val stemStopIdx = minOf(
            subTabs.firstOrNull()?.index ?: Int.MAX_VALUE,
            optionRows.firstOrNull()?.clickNode?.index ?: Int.MAX_VALUE,
        )
        for (n in nodes) {
            if (n.index >= stemStopIdx) break
            if (n.viewId.startsWith("com.chaoxing.mobile:id/")) continue
            if (n.className.endsWith(".Image") || n.className.endsWith(".ImageView")) continue
            if (n.bottom <= 230 && n.bottom > 0) continue
            val t = n.text.trim()
            if (t.isEmpty()) continue
            if (t == "标记" || t == "答题卡" || t == "下一题" || t == "上一题" ||
                t == "确定取消" || t == "离开考试提示" || t == "继续考试"
            ) continue
            if (t.contains("仍有小题未作答") || t.contains("离开考试，请不要中途离开")) continue
            if (SECTION_TYPE_REGEX.matches(t) || t.startsWith("$qType ") || t.startsWith("${qType}（")) continue
            if (QUESTION_NUM_REGEX.matches(t) || PROGRESS_HEADER_REGEX.matches(t)) continue
            if (SUB_TAB_REGEX.matches(t.replace(" ", ""))) continue
            if (t == "请输入答案" || t == "请输入程序代码！" || t == "\u200b") continue
            if (t == "运行" || t == "重置" || t == "复制" || t == "全屏") continue
            stemLines.add(t)
        }

        val hasOffscreenOptions = subTabs.isEmpty() && optionRows.size >= 5 &&
            optionRows.any { it.clickNode.bottom > screenH - 220 || it.clickNode.top >= screenH - 220 }
        val hasOffscreenVisualContent = hasOffscreenImage || hasOffscreenOptions
        val requiresManualAttachment = hasAttachmentCue &&
            editables.isEmpty() &&
            lazyEditorAnchor == null &&
            optionRows.isEmpty() &&
            subTabs.isEmpty() &&
            matchingLeftNodes.isEmpty()

        // Build structured prompt text aligned with main app's ai_engine schema
        val sb = StringBuilder()
        if (stemLines.isNotEmpty()) {
            sb.append(stemLines.joinToString(" "))
        } else if (hasContentImage) {
            sb.append("[本题题干为图片，请直接阅读附带截图作答]")
        }
        if (requiresManualAttachment) {
            sb.append("\n[本题需拍照/上传附件或录音，请给出参考答案供人工补做]")
        }
        if (editables.size > 1 && qType.contains("填空")) {
            sb.append("\n（共 ${editables.size} 个填空）")
        }
        if (subTabs.size >= 2) {
            sb.append("\n（共 ${subTabs.size} 道小题，请按小题顺序在数组中返回与小题数完全一致的元素；若某小题为多选题请把全部正确字母合并为一个元素如 ACD）")
            val grouped = optionRows.groupBy { it.subGroupIndex }
            for (g in 0 until subTabs.size) {
                val subStem = subStems[g].orEmpty()
                val subType = subTypes[g].orEmpty()
                val opts = grouped[g].orEmpty()
                sb.append("\n第${g + 1}小题")
                if (subType.isNotEmpty() && !subStem.contains(subType)) {
                    sb.append("（$subType）")
                }
                if (subStem.isNotEmpty()) {
                    sb.append("：").append(subStem)
                }
                if (opts.isNotEmpty()) {
                    sb.append(" 选项：")
                    for (o in opts) {
                        sb.append(" ${o.letter}")
                        if (o.text.isNotBlank()) sb.append(". ${o.text}")
                    }
                }
            }
        } else if (matchingLeftNodes.isNotEmpty() && matchingRightNodes.isNotEmpty()) {
            sb.append("\n（连线题：请按左列顺序返回配对数组，如 [\"1-B\", \"2-A\"]）")
            sb.append("\n左列：")
            matchingLeftNodes.forEachIndexed { idx, node -> sb.append(" ${idx + 1}. ${node.text}") }
            sb.append("\n右列：")
            matchingRightNodes.forEachIndexed { idx, node ->
                val lbl = ('A'.code + idx).toChar()
                sb.append(" $lbl. ${node.text}")
            }
        } else if (optionRows.isNotEmpty()) {
            for (o in optionRows) {
                sb.append("\n${o.letter}. ${o.text.ifBlank { "[选项图片见截图]" }}")
            }
        }

        val sig = "$qNum|$qType|${stemLines.joinToString("").take(60)}|${optionRows.take(4).joinToString(",") { "${it.letter}:${it.text.take(12)}" }}|e=${editables.size}|le=${lazyEditorAnchor?.viewId.orEmpty()}|m=${matchingLeftNodes.size}"
        return ParsedScreen(
            qNum = qNum,
            qType = qType,
            stemLines = stemLines,
            subTabs = subTabs,
            subStems = subStems,
            subTypes = subTypes,
            optionRows = optionRows,
            editables = editables,
            lazyEditorAnchor = lazyEditorAnchor,
            compositeDrawerBounds = compositeDrawerBounds,
            hasContentImage = hasContentImage,
            hasOffscreenVisualContent = hasOffscreenVisualContent,
            requiresManualAttachment = requiresManualAttachment,
            matchingLeftNodes = matchingLeftNodes,
            matchingRightNodes = matchingRightNodes,
            progressCurrent = progressCurrent,
            progressTotal = progressTotal,
            isExplicitLastPage = isExplicitLastPage,
            nextButton = if (isExplicitLastPage) null else nextBtn,
            prevButton = prevBtn,
            sheetButton = sheetBtn,
            modalConfirmBounds = modalConfirm,
            leaveExamContinueBtn = leaveContinue,
            signature = sig,
            structuredText = sb.toString().trim(),
        )
    }

    private fun extractOptionRows(nodes: List<RawTreeNode>, screenH: Int): List<OptionRow> {
        val rows = ArrayList<OptionRow>()
        var subGroup = 0
        var lastLetterChar = '\u0000'

        var i = 0
        while (i < nodes.size) {
            val n = nodes[i]
            if (n.viewId == "nextQuestion" || n.viewId == "preQuestion" || n.viewId == "topreview2") {
                i++
                continue
            }

            val isVerticalLetter = n.className.endsWith(".TextView") &&
                OPTION_LETTER_REGEX.matches(n.text) &&
                n.left in 40..180 &&
                n.top >= 420
            val isHorizontalChipLetter = n.className.endsWith(".TextView") &&
                n.clickable &&
                OPTION_LETTER_REGEX.matches(n.text) &&
                n.left in 30..920 &&
                n.top >= 420

            if (isVerticalLetter || isHorizontalChipLetter) {
                val letter = n.text.uppercase()
                val ch = letter[0]
                if (ch == 'A' && lastLetterChar != '\u0000') {
                    subGroup++
                }
                lastLetterChar = ch

                // Horizontal option chip (e.g. 共用选项题 A/B/C/D buttons): self is clickable, no trailing body text
                if (isHorizontalChipLetter && n.left > 140 || (isHorizontalChipLetter && (n.right - n.left) in 60..160)) {
                    if (n.bottom <= screenH + 400) {
                        rows.add(
                            OptionRow(
                                letter = letter,
                                text = "",
                                clickNode = n,
                                subGroupIndex = subGroup,
                                isHorizontalChip = true,
                            ),
                        )
                    }
                    i++
                    continue
                }

                // Vertical option row: enclosing clickable View container + trailing body TextViews / Images
                var container: RawTreeNode = n
                for (back in (i - 1) downTo maxOf(0, i - 3)) {
                    val prev = nodes[back]
                    if (prev.className.endsWith(".View") && prev.depth <= n.depth &&
                        (prev.right - prev.left) > 350 && prev.top <= n.top + 8 && prev.bottom >= n.bottom - 8
                    ) {
                        container = prev
                        break
                    }
                }

                val bodyParts = ArrayList<String>()
                var minImageLeft: Int? = null
                var j = i + 1
                while (j < nodes.size && j <= i + 8) {
                    val next = nodes[j]
                    if (next.depth < n.depth) break
                    if (next.className.endsWith(".View") && next.depth <= container.depth) break
                    if (next.className.endsWith(".TextView") && OPTION_LETTER_REGEX.matches(next.text) &&
                        (next.left in 40..180 || next.clickable)
                    ) break

                    val isImgNode = next.className.endsWith(".Image") || next.className.endsWith(".ImageView")
                    val isImageWrapper = next.clickable && next.className.endsWith(".View") &&
                        next.depth > container.depth && next.left > n.right &&
                        next.contentDesc.length >= 24
                    if (isImgNode || isImageWrapper) {
                        if (next.left > n.left && next.right > next.left) {
                            minImageLeft = if (minImageLeft == null) next.left else minOf(minImageLeft, next.left)
                        }
                    } else if (next.text.isNotBlank() && next.className.endsWith(".TextView")) {
                        bodyParts.add(next.text.trim())
                    }
                    j++
                }

                val clickNode = if (container.right > container.left && container.bottom > container.top) {
                    container
                } else {
                    n
                }
                if (clickNode.bottom <= screenH + 400) {
                    rows.add(
                        OptionRow(
                            letter = letter,
                            text = bodyParts.joinToString(" ").trim(),
                            clickNode = clickNode,
                            letterNode = n,
                            imageLeft = minImageLeft,
                            subGroupIndex = subGroup,
                            isHorizontalChip = false,
                        ),
                    )
                }
                i = j
                continue
            }
            i++
        }
        return rows
    }
}
