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
