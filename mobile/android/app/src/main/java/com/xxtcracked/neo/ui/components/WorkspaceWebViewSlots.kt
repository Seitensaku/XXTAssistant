package com.xxtcracked.neo.ui.components

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Outline
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.xxtcracked.neo.runtime.AndroidCameraPermissionHelper
import com.xxtcracked.neo.runtime.AndroidCameraQrManager
import com.xxtcracked.neo.runtime.AndroidScreenShareManager
import com.xxtcracked.neo.runtime.AppUpdateChecker
import com.xxtcracked.neo.runtime.AppUpdateDownloadManager
import com.xxtcracked.neo.runtime.CliPluginManager
import com.xxtcracked.neo.runtime.CliPluginUiState
import com.xxtcracked.neo.runtime.DebugLogExporter
import com.xxtcracked.neo.runtime.ExamPluginLauncher
import com.xxtcracked.neo.runtime.ExamPluginStatus
import com.xxtcracked.neo.runtime.MainAppUpdateState
import com.xxtcracked.neo.runtime.PythonBackendManager
import com.xxtcracked.neo.service.LiveUpdateState
import com.xxtcracked.neo.ui.theme.Material3WebInjector
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

private val AI_GLOW_STAGES = setOf(
    "inspecting",
    "preview",
    "scanning",
    "browsing",
    "capturing",
    "thinking",
    "filling",
    "video_quiz",
    "submitting",
)

enum class AnsweringTouchLockPhase(val promptText: String) {
    COLLECTING("AI 正在采集数据，手动操作请停止任务后执行"),
    THINKING("AI 正在思考答题，手动操作请停止任务后执行"),
    FILLING("AI 正在填入答案，手动操作请停止任务后执行"),
}

private val COLLECTING_LOCK_STAGES = setOf(
    "inspecting",
    "preview",
    "scanning",
    "browsing",
    "capturing",
)

private val THINKING_LOCK_STAGES = setOf(
    "thinking",
    "video_quiz",
)

private val FILLING_LOCK_STAGES = setOf(
    "filling",
    "submitting",
)

private val ANSWERING_LOCK_MODES = setOf(
    "exam",
    "homework",
    "chapter",
)

fun LiveUpdateState.answeringTouchLockPhase(): AnsweringTouchLockPhase? {
    if (!running || paused) return null
    val isAnsweringScope = mode in ANSWERING_LOCK_MODES || kind == "solve"
    if (!isAnsweringScope) return null
    return when (stage) {
        in COLLECTING_LOCK_STAGES -> {
            if (stage == "inspecting" && kind != "solve" && mode == "chapter") null
            else AnsweringTouchLockPhase.COLLECTING
        }
        in THINKING_LOCK_STAGES -> AnsweringTouchLockPhase.THINKING
        in FILLING_LOCK_STAGES -> AnsweringTouchLockPhase.FILLING
        else -> if (kind == "solve") AnsweringTouchLockPhase.THINKING else null
    }
}

fun LiveUpdateState.shouldShowGeminiGlow(): Boolean {
    return running && (kind == "solve" || stage in AI_GLOW_STAGES)
}

/**
 * Reusable zero-allocation ViewOutlineProvider for ChaoxingWebView hardware corner rounding:
 * - When only top corners are rounded (console rising): extends outline bottom by +radius so ONLY
 *   top-left and top-right corners curve smoothly from sharp (0px) to rounded (24dp).
 * - When all 4 corners are rounded (WebPage predictive back / collapse): rounds all 4 corners
 *   and optionally clips the bottom edge upward to [customBottomPx].
 */
private class DynamicWebCornerOutlineProvider : ViewOutlineProvider() {
    var topCornerRadiusPx: Float = 0f
    var allCornersRadiusPx: Float = 0f
    var customBottomPx: Int = -1

    override fun getOutline(view: View, outline: Outline) {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        val bottomBound = if (customBottomPx in 1..h) customBottomPx else h
        val allR = allCornersRadiusPx.coerceAtLeast(0f)
        if (allR > 0.5f || customBottomPx in 1 until h) {
            outline.setRoundRect(0, 0, w, bottomBound, allR)
            return
        }
        val topR = topCornerRadiusPx.coerceAtLeast(0f)
        if (topR > 0.5f) {
            val rInt = topR.roundToInt()
            // Extend bottom by +rInt so bottom-left and bottom-right corners remain strictly sharp
            outline.setRoundRect(0, 0, w, h + rInt, topR)
        } else {
            outline.setRect(0, 0, w, h)
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
fun ChaoxingWebViewSlot(
    visible: Boolean,
    touchLocked: Boolean = false,
    onLockedTouch: () -> Unit = {},
    topCornerRadiusPxProvider: (() -> Float)? = null,
    allCornersRadiusPxProvider: (() -> Float)? = null,
    customBottomPxProvider: (() -> Int)? = null,
    modifier: Modifier = Modifier,
) {
    val initJs = PythonBackendManager.getAlwaysForegroundInitJs()
    val latestTouchLocked by rememberUpdatedState(touchLocked)
    val latestOnLockedTouch by rememberUpdatedState(onLockedTouch)
    val density = LocalDensity.current
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(this).toDp().value }
    var chaoxingWvRef by remember { mutableStateOf<WebView?>(null) }
    val outlineProvider = remember { DynamicWebCornerOutlineProvider() }

    LaunchedEffect(imeBottomDp, visible) {
        val wv = chaoxingWvRef ?: return@LaunchedEffect
        if (visible && imeBottomDp > 0f) {
            wv.postDelayed({
                wv.evaluateJavascript(
                    """
                    (function(){
                      try {
                        var el = document.activeElement;
                        if (!el) return;
                        var tag = (el.tagName || '').toUpperCase();
                        if (tag === 'INPUT' || tag === 'TEXTAREA' || el.isContentEditable) {
                          el.scrollIntoView({ behavior: 'smooth', block: 'center' });
                        }
                      } catch (_) {}
                    })();
                    """.trimIndent(),
                    null,
                )
            }, 90L)
        }
    }

    val outlineSyncModifier = if (
        topCornerRadiusPxProvider != null ||
        allCornersRadiusPxProvider != null ||
        customBottomPxProvider != null
    ) {
        Modifier.drawWithContent {
            val wv = chaoxingWvRef
            if (wv != null) {
                val topR = topCornerRadiusPxProvider?.invoke() ?: 0f
                val allR = allCornersRadiusPxProvider?.invoke() ?: 0f
                val customBottom = customBottomPxProvider?.invoke() ?: -1
                val changed = abs(topR - outlineProvider.topCornerRadiusPx) >= 0.4f ||
                    abs(allR - outlineProvider.allCornersRadiusPx) >= 0.4f ||
                    customBottom != outlineProvider.customBottomPx
                if (changed) {
                    outlineProvider.topCornerRadiusPx = topR
                    outlineProvider.allCornersRadiusPx = allR
                    outlineProvider.customBottomPx = customBottom
                    val shouldClip = topR > 0.5f || allR > 0.5f || customBottom > 0
                    if (wv.clipToOutline != shouldClip) {
                        wv.clipToOutline = shouldClip
                    }
                    wv.invalidateOutline()
                }
            }
            drawContent()
        }
    } else {
        Modifier
    }

    AndroidView(
        modifier = modifier.then(outlineSyncModifier),
        factory = { ctx ->
            val wv = PythonBackendManager.chaoxingController!!.getOrCreateWebView(ctx, initJs)
            chaoxingWvRef = wv
            wv.outlineProvider = outlineProvider
            wv.clipToOutline = false
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            wv.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            wv.isFocusable = visible
            wv.isFocusableInTouchMode = visible
            wv.descendantFocusability = if (visible) {
                ViewGroup.FOCUS_AFTER_DESCENDANTS
            } else {
                ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            wv.setOnTouchListener { _, event ->
                if (latestTouchLocked) {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        latestOnLockedTouch()
                    }
                    true
                } else {
                    false
                }
            }
            wv
        },
        update = { wv ->
            val target = if (visible) View.VISIBLE else View.INVISIBLE
            if (wv.visibility != target) {
                wv.visibility = target
                if (visible) {
                    wv.isFocusable = true
                    wv.isFocusableInTouchMode = true
                    wv.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                    wv.requestLayout()
                } else {
                    // Prevent hidden Chaoxing WebView from stealing focus/IME from Compose or ControlPanelWebView
                    wv.clearFocus()
                    wv.isFocusable = false
                    wv.isFocusableInTouchMode = false
                    wv.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
            }
            if (touchLocked && wv.hasFocus()) {
                wv.clearFocus()
                wv.cancelLongPress()
            }
        },
    )
}

private class AndroidDebugLogJsBridge(
    private val onExportLogs: () -> Unit,
) {
    @JavascriptInterface
    fun exportLogs() {
        onExportLogs()
    }
}

private class AndroidSubViewBridge {
    @JavascriptInterface
    fun setAiSettingsOpen(open: Boolean) {
        PythonBackendManager.setWebSubViewOpen(open)
    }
}

private class AndroidShareJsBridge(
    private val context: Context,
) {
    @JavascriptInterface
    fun shareText(text: String, title: String): Boolean {
        val content = text.trim().ifEmpty { "https://xxt.reistone.top/" }
        val chooserTitle = title.trim().ifEmpty { "分享XXT助手" }
        return runCatching {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, content)
            }
            val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    @JavascriptInterface
    fun openExternalUrl(url: String): Boolean {
        val target = url.trim()
        if (!target.startsWith("https://")) return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    @JavascriptInterface
    fun getAppVersion(): String {
        return runCatching { com.xxtcracked.neo.BuildConfig.VERSION_NAME }.getOrDefault("")
    }
}

private class AndroidAuthClipboardJsBridge(
    private val context: Context,
) {
    @JavascriptInterface
    fun readClipboardText(): String {
        return runCatching {
            val cm = context.getSystemService(ClipboardManager::class.java) ?: return ""
            if (!cm.hasPrimaryClip()) return ""
            val clip = cm.primaryClip ?: return ""
            if (clip.itemCount <= 0) return ""
            clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        }.getOrDefault("")
    }
}

private class AndroidCliPluginJsBridge(
    private val context: Context,
) {
    @JavascriptInterface
    fun getPluginStatusesJson(): String = CliPluginManager.getAllStatusesJson(context)

    @JavascriptInterface
    fun downloadPlugin(target: String) {
        CliPluginManager.requestDownloadOrInstall(context, target)
    }

    @JavascriptInterface
    fun checkPluginUpdate(target: String) {
        CliPluginManager.checkForPluginUpdate(context, target)
    }

    @JavascriptInterface
    fun uninstallPlugin(target: String) {
        CliPluginManager.uninstallPlugin(context, target)
    }
}

private class AndroidChaoxingAppJsBridge(
    private val context: Context,
) {
    @JavascriptInterface
    fun openChaoxingApp(): Boolean {
        val launch = runCatching {
            context.packageManager.getLaunchIntentForPackage("com.chaoxing.mobile")
        }.getOrNull()
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                context.startActivity(launch)
                true
            }.getOrDefault(false)
        }
        val fallback = Intent(Intent.ACTION_VIEW, Uri.parse("chaoxing://")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(fallback)
            true
        }.getOrDefault(false)
    }
}

private class AndroidLiveUpdateJsBridge(
    private val context: Context,
) {
    @JavascriptInterface
    fun openSettings() {
        com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.openBrandLiveUpdateSettings(context)
    }

    @JavascriptInterface
    fun getStatusJson(): String {
        return com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.buildStatusJson(context)
    }
}

private class AndroidThemeJsBridge(
    private val context: Context,
) {
    @JavascriptInterface
    fun getStyle(): String {
        com.xxtcracked.neo.ui.theme.AndroidThemePreferences.ensureLoaded(context)
        return com.xxtcracked.neo.ui.theme.AndroidThemePreferences.style.value.key
    }

    @JavascriptInterface
    fun setStyle(style: String) {
        com.xxtcracked.neo.ui.theme.AndroidThemePreferences.setStyle(context, style)
    }
}

private class AndroidExamPluginJsBridge(
    private val context: Context,
) {
    @JavascriptInterface
    fun getStatusJson(): String = ExamPluginLauncher.getStatusJson(context)

    @JavascriptInterface
    fun installPlugin() {
        ExamPluginLauncher.installBundledExamPlugin(context)
    }

    @JavascriptInterface
    fun checkPluginUpdate() {
        ExamPluginLauncher.checkForUpdate(context)
    }

    @JavascriptInterface
    fun uninstallPlugin() {
        ExamPluginLauncher.uninstall(context)
    }

    @JavascriptInterface
    fun openPluginConfig() {
        ExamPluginLauncher.launchPluginConfig(context)
    }
}

private class AndroidAppUpdateJsBridge(
    private val context: Context,
) {
    @JavascriptInterface
    fun getStatusJson(): String = AppUpdateChecker.getMainAppStateJson()

    @JavascriptInterface
    fun checkUpdate() {
        AppUpdateChecker.checkMainAppUpdate(context)
    }

    @JavascriptInterface
    fun downloadUpdate() {
        AppUpdateChecker.openMainAppDownload(context)
    }

    @JavascriptInterface
    fun installDownloadedUpdate(id: String) {
        AppUpdateDownloadManager.installById(context, id)
    }

    @JavascriptInterface
    fun retryDownloadedUpdate(id: String) {
        AppUpdateDownloadManager.retryDownload(context, id)
    }

    @JavascriptInterface
    fun pauseDownloadedUpdate(id: String) {
        AppUpdateDownloadManager.pauseDownload(context, id)
    }

    @JavascriptInterface
    fun resumeDownloadedUpdate(id: String) {
        AppUpdateDownloadManager.resumeDownload(context, id)
    }

    @JavascriptInterface
    fun deleteDownloadedUpdate(id: String) {
        AppUpdateDownloadManager.deleteById(context, id)
    }
}

private fun serializeExamPluginStatus(st: ExamPluginStatus): String = JSONObject().apply {
    put("installed", st.installed)
    put("versionName", st.versionName)
    put("versionCode", st.versionCode)
    put("checkingUpdate", st.checkingUpdate)
    put("updateAvailable", st.updateAvailable)
    put("latestVersion", st.latestVersion)
    put("downloadUrl", st.downloadUrl)
}.toString()

private fun serializeMainAppUpdateState(st: MainAppUpdateState): String = JSONObject().apply {
    put("checking", st.checking)
    put("updateAvailable", st.updateAvailable)
    put("latestVersion", st.latestVersion)
    put("downloadUrl", st.downloadUrl)
}.toString()

private fun serializeCliPluginStates(states: Map<String, CliPluginUiState>): String {
    val root = JSONObject()
    for ((key, st) in states) {
        val obj = JSONObject()
        obj.put("target", st.target)
        obj.put("installed", st.installed)
        obj.put("bundled", st.bundled)
        obj.put("version", st.versionName)
        obj.put("versionCode", st.versionCode)
        obj.put("downloading", st.downloading)
        obj.put("checkingUpdate", st.checkingUpdate)
        obj.put("updateAvailable", st.updateAvailable)
        obj.put("latestVersion", st.latestVersion)
        obj.put("percent", st.percent)
        obj.put("message", st.message)
        root.put(key, obj)
    }
    return root.toString()
}

private suspend fun WebView.evaluateJavascriptAwait(script: String): String? =
    suspendCancellableCoroutine { cont ->
        try {
            evaluateJavascript(script) { result ->
                if (cont.isActive) cont.resume(result)
            }
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun ControlPanelWebViewSlot(
    uiUrl: String,
    m3SkinJs: String,
    targetWebTab: String,
    interactive: Boolean,
    dialogOverlayOpen: Boolean,
    onExportLogs: () -> Unit,
    modifier: Modifier = Modifier,
    backgroundColorArgb: Int? = null,
    signDetectRequestSeq: Int = 0,
    onTabReady: ((String) -> Unit)? = null,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var skinInjected by remember { mutableStateOf(false) }
    var renderProcessReloaded by remember { mutableStateOf(false) }
    val latestSkinJs by rememberUpdatedState(m3SkinJs)
    val latestTargetTab by rememberUpdatedState(targetWebTab)
    val latestOnExportLogs by rememberUpdatedState(onExportLogs)
    val latestOnTabReady by rememberUpdatedState(onTabReady)
    val pluginStates by CliPluginManager.states.collectAsState()
    val pluginStatesJson = remember(pluginStates) { serializeCliPluginStates(pluginStates) }
    val latestPluginStatesJson by rememberUpdatedState(pluginStatesJson)
    val examPluginStatus by ExamPluginLauncher.status.collectAsState()
    val examPluginStatusJson = remember(examPluginStatus) { serializeExamPluginStatus(examPluginStatus) }
    val latestExamPluginStatusJson by rememberUpdatedState(examPluginStatusJson)
    val mainAppUpdateState by AppUpdateChecker.mainAppState.collectAsState()
    val mainAppUpdateStateJson = remember(mainAppUpdateState) { serializeMainAppUpdateState(mainAppUpdateState) }
    val updateDownloadRecords by AppUpdateDownloadManager.records.collectAsState()
    val updateDownloadRecordsJson = remember(updateDownloadRecords) { AppUpdateDownloadManager.recordsToJson() }
    val latestUpdateDownloadRecordsJson by rememberUpdatedState(updateDownloadRecordsJson)
    val density = LocalDensity.current
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(this).toDp().value }
    val isPanelVisibleInteractive = interactive && !dialogOverlayOpen
    val latestPanelVisibleInteractive by rememberUpdatedState(isPanelVisibleInteractive)

    LaunchedEffect(m3SkinJs) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.evaluateJavascript(m3SkinJs) {
            skinInjected = true
        }
    }

    LaunchedEffect(pluginStatesJson) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.evaluateJavascript(
            "window.__neoAndroidRefreshPlugins && window.__neoAndroidRefreshPlugins(${JSONObject.quote(pluginStatesJson)});",
            null,
        )
    }

    LaunchedEffect(examPluginStatusJson) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.evaluateJavascript(
            "window.__neoAndroidRefreshExamPlugin && window.__neoAndroidRefreshExamPlugin(${JSONObject.quote(examPluginStatusJson)});",
            null,
        )
    }

    LaunchedEffect(mainAppUpdateStateJson) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.evaluateJavascript(
            "window.__neoAndroidRefreshMainUpdate && window.__neoAndroidRefreshMainUpdate(${JSONObject.quote(mainAppUpdateStateJson)});",
            null,
        )
    }

    LaunchedEffect(updateDownloadRecordsJson) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.evaluateJavascript(
            "window.__neoAndroidRefreshUpdateDownloads && window.__neoAndroidRefreshUpdateDownloads(${JSONObject.quote(updateDownloadRecordsJson)});",
            null,
        )
    }

    LaunchedEffect(Unit) {
        AppUpdateChecker.webToastEvents.collect { msg ->
            webViewRef?.evaluateJavascript(
                "window.showToast && window.showToast(${JSONObject.quote(msg)});",
                null,
            )
        }
    }

    LaunchedEffect(targetWebTab, interactive, dialogOverlayOpen) {
        val wv = webViewRef ?: return@LaunchedEffect
        val tab = targetWebTab
        val panelActive = interactive && !dialogOverlayOpen
        if (tab != "settings") {
            PythonBackendManager.setWebSubViewOpen(false)
        }
        wv.evaluateJavascript("window.__neoAndroidPanelInteractive = $panelActive;", null)

        val skinCheck = withTimeoutOrNull(600L) {
            wv.evaluateJavascriptAwait("window.__neoM3SkinInjected === true")
        }
        val skinReady = skinCheck?.trim() == "true"
        if (skinReady) {
            skinInjected = true
        } else if (latestTargetTab == tab) {
            wv.evaluateJavascript(latestSkinJs) {
                skinInjected = true
            }
        }
        if (latestTargetTab == tab) {
            wv.evaluateJavascript(Material3WebInjector.buildSwitchTabJs(tab)) {
                wv.postDelayed({
                    if (latestTargetTab == tab) latestOnTabReady?.invoke(tab)
                }, 36L)
            }
        }
    }

    LaunchedEffect(imeBottomDp, isPanelVisibleInteractive) {
        val wv = webViewRef ?: return@LaunchedEffect
        val imeVal = if (isPanelVisibleInteractive) imeBottomDp.toInt().coerceAtLeast(0) else 0
        wv.evaluateJavascript(
            "window.__neoOnAndroidImeChanged && window.__neoOnAndroidImeChanged($imeVal);",
            null,
        )
    }

    LaunchedEffect(Unit) {
        PythonBackendManager.webSubViewCloseEvents.collect {
            webViewRef?.evaluateJavascript(
                "window.__neoCloseAiSettingsSubView && window.__neoCloseAiSettingsSubView();",
                null,
            )
        }
    }

    LaunchedEffect(Unit) {
        PythonBackendManager.webSubViewBackEvents.collect { ev ->
            val wv = webViewRef ?: return@collect
            if (ev.cancelled) {
                wv.evaluateJavascript(
                    "window.__neoCancelAiSubViewBack && window.__neoCancelAiSubViewBack();",
                    null,
                )
            } else {
                val p = ev.progress.coerceIn(0f, 1f)
                wv.evaluateJavascript(
                    "window.__neoSetAiSubViewBackProgress && window.__neoSetAiSubViewBackProgress($p, ${ev.swipeEdge});",
                    null,
                )
            }
        }
    }

    LaunchedEffect(signDetectRequestSeq) {
        if (signDetectRequestSeq <= 0) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        wv.postDelayed({
            wv.evaluateJavascript(
                """
                (function(){
                  try {
                    if (typeof window.__neoCloseSignHistoryDetail === 'function') {
                      window.__neoCloseSignHistoryDetail();
                    }
                    var tc = document.querySelector('#tab-sign .tab-content') || document.querySelector('.tab-content');
                    if (tc) tc.scrollTop = 0;
                    var card = document.getElementById('signDetectCard');
                    if (card && typeof card.scrollIntoView === 'function') {
                      card.scrollIntoView({ behavior: 'smooth', block: 'start' });
                    }
                    var btn = document.getElementById('btnDetectSigns');
                    if (btn && !btn.disabled) {
                      btn.click();
                    }
                  } catch (_) {}
                })();
                """.trimIndent(),
                null,
            )
        }, 120L)
    }

    LaunchedEffect(Unit) {
        PythonBackendManager.windowFocusEvents.collect {
            webViewRef?.evaluateJavascript(
                "window.__neoAndroidCheckAuthClipboard && window.__neoAndroidCheckAuthClipboard(); window.__neoAndroidRefreshLiveUpdateBtn && window.__neoAndroidRefreshLiveUpdateBtn();",
                null,
            )
        }
    }

    LaunchedEffect(interactive, dialogOverlayOpen) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.evaluateJavascript("window.__neoAndroidPanelInteractive = ${interactive && !dialogOverlayOpen};", null)
        if (interactive && !dialogOverlayOpen) {
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            wv.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            wv.onResume()
            wv.resumeTimers()
            wv.post {
                wv.requestLayout()
                wv.invalidate()
                wv.requestFocus()
            }
            // Force Chromium WebView on OriginOS / HyperOS to rasterize tiles after moving from offscreen -> onscreen
            wv.postDelayed({
                wv.requestLayout()
                wv.invalidate()
                wv.evaluateJavascript(
                    "(function(){try{document.documentElement.style.transform='translateZ(0)';void document.body.offsetHeight;setTimeout(function(){document.documentElement.style.transform='';},40);}catch(_){}})();",
                    null,
                )
            }, 80L)
        } else if (!interactive) {
            wv.clearFocus()
            wv.isFocusable = false
            wv.isFocusableInTouchMode = false
            wv.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                webViewRef = this
                if (backgroundColorArgb != null) {
                    setBackgroundColor(backgroundColorArgb)
                }
                isFocusable = true
                isFocusableInTouchMode = true
                AndroidScreenShareManager.attachWebView(this)
                addJavascriptInterface(AndroidScreenShareManager.jsBridge, "AndroidScreenShare")
                AndroidCameraQrManager.attachWebView(this)
                addJavascriptInterface(AndroidCameraQrManager.jsBridge, "AndroidCameraQr")
                addJavascriptInterface(
                    AndroidDebugLogJsBridge { post { latestOnExportLogs() } },
                    "AndroidDebugLogBridge",
                )
                addJavascriptInterface(
                    AndroidAuthClipboardJsBridge(ctx.applicationContext),
                    "AndroidAuthClipboardBridge",
                )
                addJavascriptInterface(
                    AndroidCliPluginJsBridge(ctx.applicationContext),
                    "AndroidCliPluginBridge",
                )
                addJavascriptInterface(
                    AndroidChaoxingAppJsBridge(ctx.applicationContext),
                    "AndroidChaoxingApp",
                )
                addJavascriptInterface(
                    AndroidLiveUpdateJsBridge(ctx.applicationContext),
                    "AndroidLiveUpdateBridge",
                )
                addJavascriptInterface(
                    AndroidThemeJsBridge(ctx.applicationContext),
                    "AndroidThemeBridge",
                )
                addJavascriptInterface(
                    AndroidExamPluginJsBridge(ctx.applicationContext),
                    "AndroidExamPluginBridge",
                )
                addJavascriptInterface(
                    AndroidAppUpdateJsBridge(ctx.applicationContext),
                    "AndroidAppUpdateBridge",
                )
                addJavascriptInterface(
                    AndroidSubViewBridge(),
                    "AndroidSubViewBridge",
                )
                addJavascriptInterface(
                    AndroidShareJsBridge(ctx.applicationContext),
                    "AndroidShareBridge",
                )
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    runCatching {
                        WebViewCompat.addDocumentStartJavaScript(
                            this,
                            Material3WebInjector.buildDocumentStartHideWindowsJs(),
                            setOf("*"),
                        )
                    }.onFailure { err ->
                        DebugLogExporter.recordAppEvent(
                            "WebView",
                            "ControlPanelWebView addDocumentStartJavaScript failed: ${err.message}",
                        )
                    }
                }
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_ALWAYS
                setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            v.isFocusable = true
                            v.isFocusableInTouchMode = true
                            if (!v.hasFocus()) {
                                v.requestFocus()
                                v.requestFocusFromTouch()
                            }
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        MotionEvent.ACTION_MOVE -> {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    false
                }
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    loadsImagesAutomatically = true
                    blockNetworkImage = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    textZoom = 100
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    mediaPlaybackRequiresUserGesture = false
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                        DebugLogExporter.recordAppEvent("PanelWV", "onPageStarted url=$url size=${view.width}x${view.height}")
                        skinInjected = false
                        super.onPageStarted(view, url, favicon)
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: android.webkit.WebResourceRequest,
                        error: android.webkit.WebResourceError,
                    ) {
                        DebugLogExporter.recordAppEvent(
                            "PanelWV",
                            "onReceivedError main=${request.isForMainFrame} code=${error.errorCode} desc=${error.description} url=${request.url}",
                        )
                        super.onReceivedError(view, request, error)
                    }

                    override fun onReceivedHttpError(
                        view: WebView,
                        request: android.webkit.WebResourceRequest,
                        errorResponse: android.webkit.WebResourceResponse,
                    ) {
                        DebugLogExporter.recordAppEvent(
                            "PanelWV",
                            "onReceivedHttpError main=${request.isForMainFrame} status=${errorResponse.statusCode} url=${request.url}",
                        )
                        super.onReceivedHttpError(view, request, errorResponse)
                    }

                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail,
                    ): Boolean {
                        DebugLogExporter.recordAppEvent(
                            "WebView",
                            "ControlPanelWebView renderProcessGone didCrash=${detail.didCrash()} priority=${detail.rendererPriorityAtExit()}",
                        )
                        skinInjected = false
                        if (!renderProcessReloaded) {
                            renderProcessReloaded = true
                            view.post {
                                runCatching {
                                    if (uiUrl.isNotBlank()) view.loadUrl(uiUrl) else view.reload()
                                }.onFailure { err ->
                                    DebugLogExporter.recordAppEvent(
                                        "WebView",
                                        "ControlPanelWebView reload after renderProcessGone failed: ${err.message}",
                                    )
                                }
                            }
                        }
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        DebugLogExporter.recordAppEvent("PanelWV", "onPageFinished url=$url size=${view.width}x${view.height}")
                        renderProcessReloaded = false
                        view.evaluateJavascript("window.__neoAndroidPanelInteractive = $latestPanelVisibleInteractive;", null)
                        view.evaluateJavascript(latestSkinJs) {
                            skinInjected = true
                            val tab = latestTargetTab
                            view.evaluateJavascript(Material3WebInjector.buildSwitchTabJs(tab)) {
                                view.postDelayed({
                                    if (latestTargetTab == tab) latestOnTabReady?.invoke(tab)
                                }, 70L)
                            }
                        }
                        view.evaluateJavascript(
                            "window.__neoAndroidRefreshPlugins && window.__neoAndroidRefreshPlugins(${JSONObject.quote(latestPluginStatesJson)});",
                            null,
                        )
                        view.evaluateJavascript(
                            "window.__neoAndroidRefreshExamPlugin && window.__neoAndroidRefreshExamPlugin(${JSONObject.quote(latestExamPluginStatusJson)});",
                            null,
                        )
                        view.evaluateJavascript(
                            "window.__neoAndroidRefreshUpdateDownloads && window.__neoAndroidRefreshUpdateDownloads(${JSONObject.quote(latestUpdateDownloadRecordsJson)});",
                            null,
                        )
                        view.postDelayed({
                            view.evaluateJavascript(
                                """
                                (function(){
                                  try {
                                    var ob = document.getElementById('onboardingOverlay');
                                    var obSt = ob ? getComputedStyle(ob) : null;
                                    var obRect = ob ? ob.getBoundingClientRect() : null;
                                    var st0 = document.querySelector('.ob-stage.active');
                                    return JSON.stringify({
                                      ready: document.readyState,
                                      vp: window.innerWidth + 'x' + window.innerHeight,
                                      bodyCls: document.body ? document.body.className : '',
                                      bodyLen: document.body ? document.body.innerHTML.length : 0,
                                      obCls: ob ? ob.className : 'null',
                                      obDisp: obSt ? (obSt.display + '/' + obSt.visibility + '/op=' + obSt.opacity + '/bg=' + obSt.backgroundColor) : 'null',
                                      obRect: obRect ? (Math.round(obRect.width) + 'x' + Math.round(obRect.height) + '@' + Math.round(obRect.left) + ',' + Math.round(obRect.top)) : 'null',
                                      activeStage: st0 ? st0.getAttribute('data-stage') : 'none',
                                      rootBg: getComputedStyle(document.documentElement).backgroundColor
                                    });
                                  } catch(e) { return 'ERR:' + e; }
                                })();
                                """.trimIndent(),
                            ) { domInfo ->
                                DebugLogExporter.recordAppEvent("PanelWV-DOM", "view=${view.width}x${view.height} vis=${view.visibility} dom=$domInfo")
                            }
                        }, 600L)
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest) {
                        AndroidCameraPermissionHelper.handleWebPermissionRequest(ctx, request)
                    }

                    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                        DebugLogExporter.recordWebConsole(
                            source = "panel",
                            level = consoleMessage.messageLevel().name,
                            message = "${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})",
                        )
                        return super.onConsoleMessage(consoleMessage)
                    }

                    override fun onShowFileChooser(
                        webView: WebView,
                        filePathCallback: ValueCallback<Array<Uri>>,
                        fileChooserParams: FileChooserParams,
                    ): Boolean {
                        return PythonBackendManager.chaoxingController?.invokeFileChooser(
                            filePathCallback,
                            fileChooserParams,
                        ) ?: false
                    }
                }
                loadUrl(uiUrl)
            }
        },
        update = { wv ->
            if (backgroundColorArgb != null) {
                wv.setBackgroundColor(backgroundColorArgb)
            }
            if (wv.visibility != View.VISIBLE) {
                wv.visibility = View.VISIBLE
            }
            if (wv.url.isNullOrBlank() && uiUrl.isNotBlank()) {
                wv.loadUrl(uiUrl)
            }
        },
    )
}
