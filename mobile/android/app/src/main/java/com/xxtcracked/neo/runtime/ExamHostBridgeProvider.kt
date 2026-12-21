package com.xxtcracked.neo.runtime

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import com.xxtcracked.neo.BuildConfig
import com.xxtcracked.neo.service.StudyLiveUpdateService

/**
 * Exported ContentProvider IPC bridge for the standalone Exam Plugin (:plugin-exam).
 *
 * Allows `com.XxtAssistant.mobile.plugin.exam` to wake/ensure the main app's embedded Python
 * HTTP server and obtain the loopback `base_url` plus per-process `token` without exposing
 * sensitive permissions in the main app.
 */
class ExamHostBridgeProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val caller = callingPackage
        val isAuthorized = caller == EXAM_PLUGIN_PACKAGE ||
            (BuildConfig.DEBUG && caller == SHELL_PACKAGE)
        if (!isAuthorized) {
            DebugLogExporter.recordAppEvent(
                "ExamBridge",
                "Rejected unauthorized call method=$method caller=${caller ?: "null"}",
            )
            return errorBundle("未授权的调用方：${caller ?: "unknown"}")
        }

        if (method != METHOD_HANDSHAKE) {
            return errorBundle("不支持的方法：$method")
        }

        val appCtx = context?.applicationContext
            ?: return errorBundle("宿主应用上下文尚未就绪")

        PythonBackendManager.ensureStarted(appCtx)
        StudyLiveUpdateService.postUpdate(appCtx)

        val deadlineMs = SystemClock.elapsedRealtime() + HANDSHAKE_WAIT_TIMEOUT_MS
        var handshake = PythonBackendManager.getExamBridgeHandshake()
        while (!handshake.third && SystemClock.elapsedRealtime() < deadlineMs) {
            val initErr = PythonBackendManager.initError.value
            if (!initErr.isNullOrBlank()) {
                DebugLogExporter.recordAppEvent("ExamBridge", "Handshake failed: $initErr")
                return errorBundle(initErr)
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
            handshake = PythonBackendManager.getExamBridgeHandshake()
        }

        val (uiUrl, token, isReady) = handshake
        if (!isReady || uiUrl.isBlank() || token.isBlank()) {
            val err = PythonBackendManager.initError.value
                ?.takeIf { it.isNotBlank() }
                ?: "主应用后端服务正在启动中，请稍后重试"
            DebugLogExporter.recordAppEvent("ExamBridge", "Handshake timeout/not ready: $err")
            return errorBundle(err)
        }

        val cleanBaseUrl = uiUrl.trimEnd('/')
        val themeJson = PythonBackendManager.getCurrentThemeInfoJson()
        val themeMode = PythonBackendManager.getCurrentThemeMode(appCtx)
        DebugLogExporter.recordAppEvent(
            "ExamBridge",
            "Handshake succeeded for caller=$caller baseUrl=$cleanBaseUrl themeMode=$themeMode",
        )
        return Bundle().apply {
            putBoolean(KEY_OK, true)
            putString(KEY_BASE_URL, cleanBaseUrl)
            putString(KEY_TOKEN, token)
            putString(KEY_ERROR, "")
            putString(KEY_THEME_JSON, themeJson)
            putString(KEY_THEME_MODE, themeMode)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private fun errorBundle(message: String): Bundle = Bundle().apply {
        putBoolean(KEY_OK, false)
        putString(KEY_BASE_URL, "")
        putString(KEY_TOKEN, "")
        putString(KEY_ERROR, message)
    }

    companion object {
        const val AUTHORITY = "com.XxtAssistant.mobile.exam.bridge"
        const val EXAM_PLUGIN_PACKAGE = "com.XxtAssistant.mobile.plugin.exam"
        private const val SHELL_PACKAGE = "com.android.shell"
        const val METHOD_HANDSHAKE = "handshake"

        const val KEY_OK = "ok"
        const val KEY_BASE_URL = "base_url"
        const val KEY_TOKEN = "token"
        const val KEY_ERROR = "error"
        const val KEY_THEME_JSON = "theme_json"
        const val KEY_THEME_MODE = "theme_mode"

        private const val HANDSHAKE_WAIT_TIMEOUT_MS = 5_000L
        private const val POLL_INTERVAL_MS = 100L
    }
}
