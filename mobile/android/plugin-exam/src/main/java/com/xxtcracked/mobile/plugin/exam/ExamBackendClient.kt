package com.xxtcracked.mobile.plugin.exam

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object ExamBackendClient {

    private val BRIDGE_URI: Uri = Uri.parse("content://com.XxtAssistant.mobile.exam.bridge")
    private const val PATH_SOLVE = "/api/exam_overlay/solve"
    private const val PATH_SOLVE_BATCH_START = "/api/exam_overlay/solve_batch_start"
    private const val PATH_SOLVE_BATCH_STATUS = "/api/exam_overlay/solve_batch_status"
    private const val PATH_SOLVE_BATCH_CANCEL = "/api/exam_overlay/solve_batch_cancel"
    private const val PATH_TELEMETRY = "/api/exam_overlay/telemetry"
    private const val PATH_AI_STATUS = "/api/exam_overlay/ai_status"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val SOLVE_READ_TIMEOUT_MS = 260_000
    private const val BATCH_START_READ_TIMEOUT_MS = 30_000
    private const val BATCH_POLL_READ_TIMEOUT_MS = 15_000
    private const val TELEMETRY_READ_TIMEOUT_MS = 5_000
    private const val AI_STATUS_READ_TIMEOUT_MS = 20_000

    data class AiEngineStatus(
        val ok: Boolean,
        val engineOk: Boolean,
        val provider: String = "",
        val model: String = "",
        val effort: String = "",
        val effortLabel: String = "",
        val statusText: String = "",
        val error: String = "",
    )

    data class HandshakeResult(
        val ok: Boolean,
        val baseUrl: String = "",
        val token: String = "",
        val error: String = "",
        val themeMode: String = "",
        val themeJson: String = "",
    )

    data class HostThemeSpec(
        val mode: String,
        val uiStyle: String = "",
        val primaryColor: Int? = null,
        val onPrimaryColor: Int? = null,
    )

    private data class BridgeSession(
        val baseUrl: String,
        val token: String,
    )

    private data class HttpResponse(
        val statusCode: Int,
        val body: String,
    )

    @Volatile
    private var cachedSession: BridgeSession? = null

    @Volatile
    private var cachedThemeMode: String = ""

    @Volatile
    private var cachedThemeJson: String = ""

    suspend fun checkBridgeHandshake(context: Context): HandshakeResult =
        withContext(Dispatchers.IO) {
            performHandshakeSync(context.applicationContext)
        }

    suspend fun fetchHostThemeMode(context: Context): String =
        fetchHostThemeSpec(context).mode

    suspend fun fetchHostThemeSpec(context: Context): HostThemeSpec =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val hs = performHandshakeSync(appCtx)
            val rawMode = hs.themeMode.ifBlank { cachedThemeMode }.trim().lowercase()
            val rawJson = hs.themeJson.ifBlank { cachedThemeJson }.trim()
            resolveThemeSpec(appCtx, rawMode, rawJson)
        }

    fun resolveCachedOrSystemThemeSpec(context: Context): HostThemeSpec =
        resolveThemeSpec(context.applicationContext, cachedThemeMode, cachedThemeJson)

    private fun resolveThemeSpec(
        context: Context,
        rawMode: String,
        rawJson: String,
    ): HostThemeSpec {
        val jsonObj = if (rawJson.isNotBlank()) runCatching { JSONObject(rawJson) }.getOrNull() else null
        val uiStyle = jsonObj?.optString("android_ui_style", "")?.trim()?.lowercase().orEmpty()
        val jsonTheme = jsonObj?.optString("theme", "")?.trim()?.lowercase().orEmpty()

        val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val resolvedMode = when {
            rawMode == "oled" || uiStyle == "oled" -> "oled"
            rawMode == "dark" -> "dark"
            rawMode == "light" -> "light"
            jsonTheme == "dark" -> "dark"
            jsonTheme == "light" -> "light"
            systemDark -> "dark"
            else -> "light"
        }

        val primaryColor = parseHexColorOrNull(jsonObj?.optString("primary", ""))
            ?: parseHexColorOrNull(jsonObj?.optString("accent", ""))
        val onPrimaryColor = parseHexColorOrNull(jsonObj?.optString("on_primary", ""))

        return HostThemeSpec(
            mode = resolvedMode,
            uiStyle = uiStyle,
            primaryColor = primaryColor,
            onPrimaryColor = onPrimaryColor,
        )
    }

    private fun parseHexColorOrNull(hex: String?): Int? {
        val clean = hex?.trim().orEmpty()
        if (!clean.startsWith("#")) return null
        return runCatching { Color.parseColor(clean) }.getOrNull()
    }

    suspend fun solve(
        context: Context,
        imageB64: String,
        nodes: List<UiNodeInfo>,
        mode: String,
    ): SolveResponse = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val nodesArray = JSONArray()
        for (node in nodes) {
            nodesArray.put(
                JSONObject().apply {
                    put("id", node.id)
                    put("text", node.text)
                    put("contentDesc", node.contentDesc)
                    put("className", node.className)
                    put("clickable", node.clickable)
                    put("editable", node.editable)
                    put("left", node.left)
                    put("top", node.top)
                    put("right", node.right)
                    put("bottom", node.bottom)
                },
            )
        }

        val payload = JSONObject().apply {
            put("image_b64", imageB64)
            put("nodes", nodesArray)
            put("mode", mode)
        }.toString()

        val result = postWithAutoRehandshake(
            context = appContext,
            path = PATH_SOLVE,
            jsonBody = payload,
            readTimeoutMs = SOLVE_READ_TIMEOUT_MS,
        )

        return@withContext result.fold(
            onSuccess = { resp -> parseSolveResponse(resp.statusCode, resp.body) },
            onFailure = { err ->
                SolveResponse(
                    ok = false,
                    error = err.message?.takeIf { it.isNotBlank() } ?: "连接主程序后端失败",
                )
            },
        )
    }

    suspend fun startBatchSolve(
        context: Context,
        questions: List<ScannedExamQuestion>,
    ): BatchStartResponse = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val arr = JSONArray()
        for (q in questions) {
            arr.put(
                JSONObject().apply {
                    put("id", q.id)
                    put("type", q.type)
                    put("text", q.text)
                    val imgs = q.imagesB64.filter { it.isNotBlank() }.ifEmpty {
                        if (q.imageB64.isNotBlank()) listOf(q.imageB64) else emptyList()
                    }
                    if (imgs.isNotEmpty()) {
                        put("image_b64", imgs.first())
                        if (imgs.size > 1) {
                            val imgArr = JSONArray()
                            for (b in imgs.take(3)) imgArr.put(b)
                            put("images_b64", imgArr)
                        }
                    }
                    if (q.hasFontSecret) {
                        put("hasFontSecret", true)
                    }
                },
            )
        }
        val payload = JSONObject().apply {
            put("questions", arr)
        }.toString()

        val result = postWithAutoRehandshake(
            context = appContext,
            path = PATH_SOLVE_BATCH_START,
            jsonBody = payload,
            readTimeoutMs = BATCH_START_READ_TIMEOUT_MS,
        )
        return@withContext result.fold(
            onSuccess = { resp -> parseBatchStartResponse(resp.statusCode, resp.body) },
            onFailure = { err ->
                BatchStartResponse(
                    ok = false,
                    error = err.message?.takeIf { it.isNotBlank() } ?: "启动批量作答失败",
                )
            },
        )
    }

    suspend fun pollBatchSolveStatus(
        context: Context,
        jobId: String,
    ): BatchStatusResponse = withContext(Dispatchers.IO) {
        val encoded = Uri.encode(jobId)
        val result = getWithAutoRehandshake(
            context = context.applicationContext,
            path = "$PATH_SOLVE_BATCH_STATUS?job_id=$encoded",
            readTimeoutMs = BATCH_POLL_READ_TIMEOUT_MS,
        )
        return@withContext result.fold(
            onSuccess = { resp -> parseBatchStatusResponse(resp.statusCode, resp.body) },
            onFailure = { err ->
                BatchStatusResponse(
                    ok = false,
                    jobId = jobId,
                    status = "error",
                    error = err.message?.takeIf { it.isNotBlank() } ?: "查询批量作答进度失败",
                )
            },
        )
    }

    suspend fun cancelBatchSolve(context: Context, jobId: String) {
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("job_id", jobId)
                }.toString()
                postWithAutoRehandshake(
                    context = context.applicationContext,
                    path = PATH_SOLVE_BATCH_CANCEL,
                    jsonBody = payload,
                    readTimeoutMs = TELEMETRY_READ_TIMEOUT_MS,
                )
            }
        }
    }

    private fun parseBatchStartResponse(statusCode: Int, rawBody: String): BatchStartResponse {
        val obj = runCatching { JSONObject(rawBody) }.getOrNull()
            ?: return BatchStartResponse(ok = false, error = "后端返回非 JSON 响应 (HTTP $statusCode)")
        val ok = obj.optBoolean("ok", false)
        if (!ok) {
            return BatchStartResponse(
                ok = false,
                error = obj.optString("error", "启动批量作答失败 (HTTP $statusCode)").ifBlank { "启动批量作答失败" },
            )
        }
        return BatchStartResponse(
            ok = true,
            jobId = obj.optString("job_id", ""),
            totalQuestions = obj.optInt("total_questions", 0),
            totalBatches = obj.optInt("total_batches", 1),
            statusText = obj.optString("status_text", ""),
        )
    }

    private fun parseBatchStatusResponse(statusCode: Int, rawBody: String): BatchStatusResponse {
        val obj = runCatching { JSONObject(rawBody) }.getOrNull()
            ?: return BatchStatusResponse(ok = false, status = "error", error = "后端返回非 JSON 响应 (HTTP $statusCode)")
        val ok = obj.optBoolean("ok", false)
        if (!ok) {
            return BatchStatusResponse(
                ok = false,
                status = "error",
                error = obj.optString("error", "查询进度失败 (HTTP $statusCode)").ifBlank { "查询进度失败" },
            )
        }
        val answersMap = LinkedHashMap<String, List<String>>()
        val ansObj = obj.optJSONObject("answers")
        if (ansObj != null) {
            val keys = ansObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val rawVal = ansObj.opt(k)
                val list = mutableListOf<String>()
                when (rawVal) {
                    is JSONArray -> {
                        for (i in 0 until rawVal.length()) {
                            val s = rawVal.optString(i, "").trim()
                            if (s.isNotEmpty()) list.add(s)
                        }
                    }
                    else -> {
                        val s = rawVal?.toString()?.trim().orEmpty()
                        if (s.isNotEmpty()) list.add(s)
                    }
                }
                if (list.isNotEmpty()) {
                    answersMap[k] = list
                }
            }
        }
        return BatchStatusResponse(
            ok = true,
            jobId = obj.optString("job_id", ""),
            status = obj.optString("status", ""),
            totalQuestions = obj.optInt("total_questions", 0),
            totalBatches = obj.optInt("total_batches", 1),
            doneBatches = obj.optInt("done_batches", 0),
            answeredCount = obj.optInt("answered_count", answersMap.size),
            statusText = obj.optString("status_text", ""),
            answers = answersMap,
            error = obj.optString("error", ""),
        )
    }

    suspend fun postTelemetry(context: Context, state: SolverUiState) {
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("running", state.running)
                    put("auto_mode", state.autoMode)
                    put("status_text", state.statusText)
                    put("last_summary", state.lastSummary)
                    put("solved_count", state.solvedCount)
                    put("error_text", state.errorText)
                }.toString()

                postWithAutoRehandshake(
                    context = context.applicationContext,
                    path = PATH_TELEMETRY,
                    jsonBody = payload,
                    readTimeoutMs = TELEMETRY_READ_TIMEOUT_MS,
                )
            }
        }
    }

    suspend fun fetchAiEngineStatus(context: Context): AiEngineStatus =
        withContext(Dispatchers.IO) {
            val result = getWithAutoRehandshake(
                context = context.applicationContext,
                path = PATH_AI_STATUS,
                readTimeoutMs = AI_STATUS_READ_TIMEOUT_MS,
            )
            result.fold(
                onSuccess = { resp -> parseAiEngineStatus(resp.statusCode, resp.body) },
                onFailure = { err ->
                    AiEngineStatus(
                        ok = false,
                        engineOk = false,
                        statusText = "异常 · ${err.message?.takeIf { it.isNotBlank() } ?: "无法获取 AI 引擎状态"}",
                        error = err.message.orEmpty(),
                    )
                },
            )
        }

    private fun getWithAutoRehandshake(
        context: Context,
        path: String,
        readTimeoutMs: Int,
    ): Result<HttpResponse> {
        var session = cachedSession
        if (session == null) {
            val hs = performHandshakeSync(context)
            if (!hs.ok) {
                return Result.failure(IllegalStateException(hs.error.ifBlank { "主程序桥接握手失败" }))
            }
            session = BridgeSession(hs.baseUrl, hs.token)
        }

        val firstAttempt = runCatching {
            executeGet("${session.baseUrl}$path", session.token, readTimeoutMs)
        }
        val needsRehandshake = when {
            firstAttempt.isFailure -> firstAttempt.exceptionOrNull() is IOException
            else -> firstAttempt.getOrNull()?.statusCode == HttpURLConnection.HTTP_UNAUTHORIZED
        }
        if (!needsRehandshake) return firstAttempt

        cachedSession = null
        val reHs = performHandshakeSync(context)
        if (!reHs.ok) {
            val reason = reHs.error.ifBlank {
                firstAttempt.exceptionOrNull()?.message ?: "主程序后端连接已断开"
            }
            return Result.failure(IllegalStateException(reason))
        }
        val freshSession = BridgeSession(reHs.baseUrl, reHs.token)
        return runCatching {
            executeGet("${freshSession.baseUrl}$path", freshSession.token, readTimeoutMs)
        }
    }

    private fun executeGet(
        urlStr: String,
        token: String,
        readTimeoutMs: Int,
    ): HttpResponse {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = readTimeoutMs
            doInput = true
            useCaches = false
            setRequestProperty("Accept", "application/json")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpResponse(statusCode = code, body = text)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseAiEngineStatus(statusCode: Int, body: String): AiEngineStatus {
        if (body.isBlank()) {
            return AiEngineStatus(
                ok = false,
                engineOk = false,
                statusText = "异常 · 后端返回空响应 (HTTP $statusCode)",
                error = "empty",
            )
        }
        val json = runCatching { JSONObject(body) }.getOrElse {
            return AiEngineStatus(
                ok = false,
                engineOk = false,
                statusText = "异常 · 响应格式错误 (HTTP $statusCode)",
                error = "parse",
            )
        }
        if (statusCode !in 200..299 || !json.optBoolean("ok", false)) {
            val err = json.optString("error").ifBlank { "HTTP $statusCode" }
            return AiEngineStatus(
                ok = false,
                engineOk = false,
                statusText = "异常 · $err",
                error = err,
            )
        }
        return AiEngineStatus(
            ok = true,
            engineOk = json.optBoolean("engine_ok", false),
            provider = json.optString("provider", ""),
            model = json.optString("model", ""),
            effort = json.optString("effort", ""),
            effortLabel = json.optString("effort_label", ""),
            statusText = json.optString("status_text", ""),
        )
    }

    private fun postWithAutoRehandshake(
        context: Context,
        path: String,
        jsonBody: String,
        readTimeoutMs: Int,
    ): Result<HttpResponse> {
        var session = cachedSession
        if (session == null) {
            val hs = performHandshakeSync(context)
            if (!hs.ok) {
                return Result.failure(IllegalStateException(hs.error.ifBlank { "主程序桥接握手失败" }))
            }
            session = BridgeSession(hs.baseUrl, hs.token)
        }

        val firstAttempt = runCatching {
            executePost("${session.baseUrl}$path", session.token, jsonBody, readTimeoutMs)
        }

        val needsRehandshake = when {
            firstAttempt.isFailure -> firstAttempt.exceptionOrNull() is IOException
            else -> firstAttempt.getOrNull()?.statusCode == HttpURLConnection.HTTP_UNAUTHORIZED
        }

        if (!needsRehandshake) {
            return firstAttempt
        }

        // Host app may have restarted with a new port or bridge token: re-handshake once.
        cachedSession = null
        val reHs = performHandshakeSync(context)
        if (!reHs.ok) {
            val reason = reHs.error.ifBlank {
                firstAttempt.exceptionOrNull()?.message ?: "主程序后端连接已断开"
            }
            return Result.failure(IllegalStateException(reason))
        }

        val freshSession = BridgeSession(reHs.baseUrl, reHs.token)
        return runCatching {
            executePost("${freshSession.baseUrl}$path", freshSession.token, jsonBody, readTimeoutMs)
        }
    }

    private fun performHandshakeSync(context: Context): HandshakeResult {
        val bundle = runCatching {
            context.contentResolver.call(BRIDGE_URI, "handshake", null, null)
        }.getOrElse { err ->
            return HandshakeResult(
                ok = false,
                error = "无法调用主程序桥接接口：${err.message ?: "请先启动 XXT助手 主程序"}",
            )
        }

        if (bundle == null) {
            return HandshakeResult(
                ok = false,
                error = "未找到 XXT助手 主程序，请确认主程序已安装并启动",
            )
        }

        val ok = bundle.getBoolean("ok", false)
        val baseUrl = bundle.getString("base_url").orEmpty().trim().trimEnd('/')
        val token = bundle.getString("token").orEmpty().trim()
        val error = bundle.getString("error").orEmpty().trim()
        val themeMode = bundle.getString("theme_mode").orEmpty().trim().lowercase()
        val themeJson = bundle.getString("theme_json").orEmpty().trim()

        if (themeMode.isNotBlank()) {
            cachedThemeMode = themeMode
        }
        if (themeJson.isNotBlank()) {
            cachedThemeJson = themeJson
        }

        if (ok && baseUrl.isNotBlank()) {
            cachedSession = BridgeSession(baseUrl, token)
            return HandshakeResult(
                ok = true,
                baseUrl = baseUrl,
                token = token,
                error = "",
                themeMode = themeMode,
                themeJson = themeJson,
            )
        }

        return HandshakeResult(
            ok = false,
            baseUrl = baseUrl,
            token = token,
            error = error.ifBlank { "主程序本地服务仍在启动中，请稍候再试" },
            themeMode = themeMode,
            themeJson = themeJson,
        )
    }

    private fun executePost(
        urlStr: String,
        token: String,
        jsonBody: String,
        readTimeoutMs: Int,
    ): HttpResponse {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = readTimeoutMs
            doInput = true
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }

        return try {
            val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bodyBytes.size)
            conn.outputStream.use { os ->
                os.write(bodyBytes)
                os.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpResponse(statusCode = code, body = text)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseSolveResponse(statusCode: Int, body: String): SolveResponse {
        if (body.isBlank()) {
            return SolveResponse(
                ok = false,
                error = "后端返回空响应 (HTTP $statusCode)",
            )
        }

        val json = runCatching { JSONObject(body) }.getOrElse {
            return SolveResponse(
                ok = false,
                error = "后端响应格式异常 (HTTP $statusCode)",
            )
        }

        if (statusCode !in 200..299) {
            val err = json.optString("error").ifBlank {
                json.optString("detail").ifBlank { "后端请求失败 (HTTP $statusCode)" }
            }
            return SolveResponse(ok = false, error = err)
        }

        val ok = json.optBoolean("ok", false)
        val error = if (json.has("error") && !json.isNull("error")) json.optString("error", "") else ""
        val questionType = when {
            json.has("question_type") && !json.isNull("question_type") -> json.optString("question_type", "")
            json.has("questionType") && !json.isNull("questionType") -> json.optString("questionType", "")
            else -> ""
        }
        val summary = if (json.has("summary") && !json.isNull("summary")) json.optString("summary", "") else ""
        val explanation = if (json.has("explanation") && !json.isNull("explanation")) json.optString("explanation", "") else ""

        val actions = mutableListOf<SolveAction>()
        val actionsArr = json.optJSONArray("actions")
        if (actionsArr != null) {
            for (i in 0 until actionsArr.length()) {
                val obj = actionsArr.optJSONObject(i) ?: continue
                val type = obj.optString("type", "").trim()
                if (type.isBlank()) continue
                val nodeId = when {
                    obj.has("node_id") && !obj.isNull("node_id") -> obj.optInt("node_id", -1)
                    obj.has("nodeId") && !obj.isNull("nodeId") -> obj.optInt("nodeId", -1)
                    else -> -1
                }
                val text = obj.optString("text", "")
                actions.add(SolveAction(type = type, nodeId = nodeId, text = text))
            }
        }

        val nextNodeId = when {
            json.has("next_node_id") && !json.isNull("next_node_id") -> json.optInt("next_node_id")
            json.has("nextNodeId") && !json.isNull("nextNodeId") -> json.optInt("nextNodeId")
            else -> null
        }

        val isLastQuestion = when {
            json.has("is_last_question") -> json.optBoolean("is_last_question", false)
            else -> json.optBoolean("isLastQuestion", false)
        }

        val manualRequired = when {
            json.has("manual_required") -> json.optBoolean("manual_required", false)
            else -> json.optBoolean("manualRequired", false)
        }

        return SolveResponse(
            ok = ok,
            error = error,
            questionType = questionType,
            actions = actions,
            nextNodeId = nextNodeId,
            isLastQuestion = isLastQuestion,
            summary = summary,
            explanation = explanation,
            manualRequired = manualRequired,
        )
    }
}
