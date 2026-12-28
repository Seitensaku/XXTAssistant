package com.xxtcracked.mobile.plugin.exam

data class UiNodeInfo(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/**
 * Full accessibility tree snapshot node including viewIdResourceName, selection state,
 * and offscreen WebView children (needed for composite questions like 完型填空 / 阅读理解).
 */
data class RawTreeNode(
    val index: Int,
    val viewId: String,
    val text: String,
    val contentDesc: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val selected: Boolean,
    val checked: Boolean,
    val visibleToUser: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val depth: Int,
)

data class ScannedExamQuestion(
    val id: String,
    val type: String,
    val text: String,
    val imageB64: String = "",
    val imagesB64: List<String> = emptyList(),
    val hasFontSecret: Boolean = false,
    val signature: String = "",
    val requiresManualAttachment: Boolean = false,
)

data class BatchStartResponse(
    val ok: Boolean,
    val jobId: String = "",
    val totalQuestions: Int = 0,
    val totalBatches: Int = 0,
    val statusText: String = "",
    val error: String = "",
)

data class BatchStatusResponse(
    val ok: Boolean,
    val jobId: String = "",
    val status: String = "",
    val totalQuestions: Int = 0,
    val totalBatches: Int = 0,
    val doneBatches: Int = 0,
    val answeredCount: Int = 0,
    val statusText: String = "",
    val answers: Map<String, List<String>> = emptyMap(),
    val error: String = "",
)

data class SolveAction(
    val type: String,
    val nodeId: Int,
    val text: String = "",
)

data class SolveResponse(
    val ok: Boolean,
    val error: String = "",
    val questionType: String = "",
    val actions: List<SolveAction> = emptyList(),
    val nextNodeId: Int? = null,
    val isLastQuestion: Boolean = false,
    val summary: String = "",
    val explanation: String = "",
    val manualRequired: Boolean = false,
)

data class SolverUiState(
    val running: Boolean = false,
    val autoMode: Boolean = false,
    val statusText: String = "就绪",
    val lastSummary: String = "",
    val lastExplanation: String = "",
    val solvedCount: Int = 0,
    val errorText: String = "",
    val canApplyPendingActions: Boolean = false,
    val manualRequired: Boolean = false,
)
