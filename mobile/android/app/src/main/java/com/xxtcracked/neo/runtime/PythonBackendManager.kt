package com.xxtcracked.neo.runtime

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.xxtcracked.neo.service.LiveUpdateState
import com.xxtcracked.neo.service.StudyLiveUpdateService
import com.xxtcracked.neo.ui.theme.AndroidThemePreferences
import com.xxtcracked.neo.ui.theme.AndroidUiStyle
import com.xxtcracked.neo.webview.ChaoxingWebViewController
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/**
 * Explicit Java/Kotlin method surface exposed to Chaquopy Python (``mobile/android_bridge.py``).
 * Avoids passing Kotlin FunctionN lambdas directly to Python, which are not Python-callable in Chaquopy.
 */
class AndroidHostDelegate(
    private val appContext: Context,
    private val mainHandler: Handler,
    private val webViewController: ChaoxingWebViewController,
    private val themeInfoProvider: () -> String,
    private val onOpenAuthUrl: (String) -> Unit,
    private val onCloseAuthWindow: () -> Unit,
    private val onOpenMapPicker: () -> Unit,
    private val onLiveUpdate: (String) -> Unit,
    private val onAccountSwitch: (String) -> Unit,
    private val onOnboardingFullscreen: (Boolean) -> Unit,
    private val onWebModalOpen: (Boolean) -> Unit = {},
) {
    fun isWebViewReady(): Boolean = webViewController.isReady()

    fun getCurrentUrl(): String = webViewController.getCurrentUrlSync()

    fun navigate(url: String) = webViewController.navigate(url)

    fun goBack() = webViewController.goBack()

    fun goForward() = webViewController.goForward()

    fun reload() = webViewController.reload()

    fun evalJsSync(script: String, frameId: String, timeoutMs: Long): String? {
        return webViewController.evaluateJavascriptSync(script, timeoutMs)
    }

    fun captureRectPngBase64(
        x: Double,
        y: Double,
        width: Double,
        height: Double,
        vw: Double,
        vh: Double,
    ): String? {
        return webViewController.captureRectPngBase64(x, y, width, height, vw, vh)
    }

    fun stitchPngsVerticallyBase64(b64ListJson: String): String? {
        return webViewController.stitchPngsVerticallyBase64(b64ListJson)
    }

    fun getChaoxingCookiesJson(): String = webViewController.getChaoxingCookiesJson()

    fun openExternalUrl(url: String) {
        mainHandler.post {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
            }
        }
    }

    fun openAuthUrl(url: String) {
        val lower = url.lowercase()
        // Launch the phone's default system browser for Google / Claude / OpenAI (ChatGPT) OAuth
        // so existing browser logins, Cloudflare checks, and localhost callbacks work natively.
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            openExternalUrl(url)
            return
        }
        onOpenAuthUrl(url)
    }

    fun closeAuthWindow() {
        onCloseAuthWindow()
        // Gently bring xxtcracked back to foreground once default-browser OAuth succeeds
        mainHandler.post {
            runCatching {
                val launch = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
                if (launch != null) {
                    launch.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                    )
                    appContext.startActivity(launch)
                }
            }
        }
    }

    fun openMapPicker() = onOpenMapPicker()

    fun getThemeInfoJson(): String = themeInfoProvider()

    fun setMuted(muted: Boolean): Boolean = webViewController.setSoftMuted(muted)

    fun onLiveUpdateJson(stateJson: String) = onLiveUpdate(stateJson)

    fun onAccountSwitchStarted(username: String) = onAccountSwitch(username)

    fun setOnboardingFullscreen(active: Boolean) = onOnboardingFullscreen(active)

    fun setWebModalOpen(active: Boolean) = onWebModalOpen(active)

    fun getPluginNativeLibDir(target: String): String =
        CliPluginManager.getPluginNativeLibDir(appContext, target)

    fun getPluginAssetText(target: String, assetName: String): String =
        CliPluginManager.getPluginAssetText(appContext, target, assetName)
}

/**
 * Application-scoped bridge between Kotlin UI / Services and the embedded Python ``core/`` server.
 *
 * Ensures Python server & WebView survive configuration changes (foldables, rotation, split-screen)
 * required by Android 17 (API 37).
 */
object PythonBackendManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var started = false
    private var appContext: Context? = null
    private var pyBridge: PyObject? = null
    private var pyServer: PyObject? = null
    private var pyController: PyObject? = null
    private var pyRelay: PyObject? = null
    private var alwaysForegroundJs: String = ""

    var chaoxingController: ChaoxingWebViewController? = null
        private set

    private val _uiUrl = MutableStateFlow("")
    val uiUrl: StateFlow<String> = _uiUrl.asStateFlow()

    private val _currentUrl = MutableStateFlow("https://i.chaoxing.com")
    val currentUrl: StateFlow<String> = _currentUrl.asStateFlow()

    private val _liveState = MutableStateFlow(LiveUpdateState())
    val liveState: StateFlow<LiveUpdateState> = _liveState.asStateFlow()

    private val _showBingMapPicker = MutableStateFlow(false)
    val showBingMapPicker: StateFlow<Boolean> = _showBingMapPicker.asStateFlow()

    private val _oauthUrl = MutableStateFlow<String?>(null)
    val oauthUrl: StateFlow<String?> = _oauthUrl.asStateFlow()

    private val _initError = MutableStateFlow<String?>(null)
    val initError: StateFlow<String?> = _initError.asStateFlow()

    private val _accountSwitchEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val accountSwitchEvents: SharedFlow<String> = _accountSwitchEvents.asSharedFlow()

    private val _onboardingFullscreen = MutableStateFlow(false)
    val onboardingFullscreen: StateFlow<Boolean> = _onboardingFullscreen.asStateFlow()

    private val _webModalOpen = MutableStateFlow(false)
    val webModalOpen: StateFlow<Boolean> = _webModalOpen.asStateFlow()

    private val _webSubViewOpen = MutableStateFlow(false)
    val webSubViewOpen: StateFlow<Boolean> = _webSubViewOpen.asStateFlow()

    private val _webSubViewCloseEvents = MutableSharedFlow<Long>(extraBufferCapacity = 4)
    val webSubViewCloseEvents: SharedFlow<Long> = _webSubViewCloseEvents.asSharedFlow()

    /** Predictive-back drag / cancel signals for in-WebView sub-views (e.g. AI Engine Settings). */
    data class WebSubViewBackEvent(
        val progress: Float,
        val swipeEdge: Int,
        val cancelled: Boolean = false,
    )

    private val _webSubViewBackEvents = MutableSharedFlow<WebSubViewBackEvent>(extraBufferCapacity = 32)
    val webSubViewBackEvents: SharedFlow<WebSubViewBackEvent> = _webSubViewBackEvents.asSharedFlow()

    fun setWebSubViewOpen(open: Boolean) {
        _webSubViewOpen.value = open
    }

    fun emitWebSubViewBackProgress(progress: Float, swipeEdge: Int) {
        _webSubViewBackEvents.tryEmit(WebSubViewBackEvent(progress = progress, swipeEdge = swipeEdge, cancelled = false))
    }

    fun emitWebSubViewBackCancelled() {
        _webSubViewBackEvents.tryEmit(WebSubViewBackEvent(progress = 0f, swipeEdge = 0, cancelled = true))
    }

    fun requestCloseWebSubView() {
        _webSubViewCloseEvents.tryEmit(System.currentTimeMillis())
    }

    fun stopAgyDaemon() {
        runCatching {
            if (!Python.isStarted()) return
            Python.getInstance()
                .getModule("core.cli_manager")
                .get("agy_daemon")
                ?.callAttr("stop")
        }
    }

    private val _windowFocusEvents = MutableSharedFlow<Long>(extraBufferCapacity = 4)
    val windowFocusEvents: SharedFlow<Long> = _windowFocusEvents.asSharedFlow()

    private val examBridgeToken: String = run {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }
    }

    fun getExamBridgeHandshake(): Triple<String, String, Boolean> {
        val url = _uiUrl.value
        val ready = url.isNotBlank() && _initError.value == null
        return Triple(url, examBridgeToken, ready)
    }

    fun notifyWindowFocusGained() {
        _windowFocusEvents.tryEmit(System.currentTimeMillis())
    }

    @Volatile
    private var themeInfoSupplier: () -> String = { """{"theme":"light","transparent":false}""" }
    @Volatile
    private var hasCustomThemeInfoSupplier: Boolean = false

    fun setThemeInfoSupplier(supplier: () -> String) {
        themeInfoSupplier = supplier
        hasCustomThemeInfoSupplier = true
    }

    fun getCurrentThemeInfoJson(): String {
        if (hasCustomThemeInfoSupplier) {
            return themeInfoSupplier()
        }
        val ctx = appContext ?: return themeInfoSupplier()
        AndroidThemePreferences.ensureLoaded(ctx)
        val style = AndroidThemePreferences.style.value
        val systemDark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val effectiveDark = style == AndroidUiStyle.OLED || systemDark
        return JSONObject().apply {
            put("theme", if (effectiveDark) "dark" else "light")
            put("android_ui_style", style.key)
            put("transparent", false)
        }.toString()
    }

    fun getCurrentThemeMode(context: Context? = null): String {
        val ctx = (context ?: appContext)?.applicationContext
        if (ctx != null) {
            AndroidThemePreferences.ensureLoaded(ctx)
            val style = AndroidThemePreferences.style.value
            if (style == AndroidUiStyle.OLED) return "oled"
        }
        val rawJson = getCurrentThemeInfoJson()
        val parsedTheme = runCatching {
            val obj = JSONObject(rawJson)
            if (obj.optString("android_ui_style") == AndroidUiStyle.OLED.key) {
                return "oled"
            }
            obj.optString("theme").trim().lowercase()
        }.getOrNull()
        if (parsedTheme == "dark" || parsedTheme == "light") {
            return parsedTheme
        }
        if (ctx != null) {
            val systemDark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            return if (systemDark) "dark" else "light"
        }
        return "auto"
    }

    fun dismissBingMapPicker() {
        _showBingMapPicker.value = false
    }

    fun openBingMapPicker() {
        _showBingMapPicker.value = true
    }

    fun dismissOAuthDialog() {
        _oauthUrl.value = null
    }

    fun getAlwaysForegroundInitJs(): String = alwaysForegroundJs

    /**
     * Returns the external app-specific directory (``Android/data/<pkg>/files``) for user-visible
     * ``config.json`` and ``data/`` (question cache, screenshots, logs, sign history), falling back
     * to internal ``filesDir/neo_runtime`` if external storage is unavailable.
     */
    fun resolveUserDataRoot(context: Context): java.io.File {
        val ext = context.getExternalFilesDir(null)
        if (ext != null && (ext.exists() || ext.mkdirs())) {
            return ext
        }
        return java.io.File(context.filesDir, "neo_runtime").apply { mkdirs() }
    }

    fun ensureStarted(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            _initError.value = null
            appContext = context.applicationContext
            chaoxingController = ChaoxingWebViewController(
                appContext = context.applicationContext,
                onUrlChanged = { url ->
                    _currentUrl.value = url
                    scope.launch {
                        runCatching {
                            pyBridge?.callAttr("set_current_url", url)
                            pyController?.callAttr("on_url_changed", url)
                        }
                    }
                },
                onPageLoaded = { url ->
                    scope.launch {
                        runCatching {
                            pyBridge?.callAttr("set_current_url", url)
                            pyController?.callAttr("on_page_loaded", url)
                        }
                    }
                },
            )
        }

        scope.launch {
            try {
                // Give the UI thread uncontested Prime-core priority for the initial Compose frames
                // and cached course list render before booting Chaquopy CPython & Chromium CookieManager.
                delay(650L)
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                val ctx = appContext!!
                val runtimeRoot = AssetRuntimeSyncer.ensureSynced(ctx)
                val externalUserRoot = resolveUserDataRoot(ctx)
                synchronized(Python::class.java) {
                    if (!Python.isStarted()) {
                        Python.start(AndroidPlatform(ctx))
                    }
                }
                val py = Python.getInstance()
                val mobileMod = py.getModule("android_bridge")

                mobileMod.callAttr(
                    "bootstrap_android_runtime",
                    runtimeRoot.absolutePath,
                    ctx.applicationInfo.nativeLibraryDir.orEmpty(),
                    "${runtimeRoot.absolutePath}/home",
                    externalUserRoot.absolutePath,
                )
                runCatching {
                    py.getModule("os")
                        .get("environ")
                        ?.callAttr("__setitem__", "NEO_EXAM_BRIDGE_TOKEN", examBridgeToken)
                }
                runCatching {
                    mobileMod.callAttr(
                        "set_runtime_user_agents",
                        ChaoxingWebViewController.buildRealAndroidWebViewUa(ctx),
                        ChaoxingWebViewController.buildDynamicDesktopChromeUa(ctx),
                    )
                }

                alwaysForegroundJs = runCatching {
                    mobileMod.callAttr("get_always_foreground_js").toString()
                }.getOrDefault("")

                val wvCtrl = chaoxingController!!
                val hostDelegate = AndroidHostDelegate(
                    appContext = ctx,
                    mainHandler = mainHandler,
                    webViewController = wvCtrl,
                    themeInfoProvider = { themeInfoSupplier() },
                    onOpenAuthUrl = { url -> _oauthUrl.value = url },
                    onCloseAuthWindow = { _oauthUrl.value = null },
                    onOpenMapPicker = { _showBingMapPicker.value = true },
                    onLiveUpdate = { stateJson -> onLiveUpdateTelemetry(stateJson) },
                    onAccountSwitch = { username -> _accountSwitchEvents.tryEmit(username) },
                    onOnboardingFullscreen = { active -> _onboardingFullscreen.value = active },
                    onWebModalOpen = { open -> _webModalOpen.value = open },
                )

                val bridge = mobileMod.callAttr("create_android_bridge_from_host", hostDelegate)
                val resultTuple = mobileMod.callAttr("start_mobile_backend", bridge, 0).asList()
                pyBridge = bridge
                pyServer = resultTuple[0]
                pyController = resultTuple[1]
                runCatching {
                    py.getModule("core.server").callAttr("set_exam_bridge_token", examBridgeToken)
                }
                _uiUrl.value = resultTuple[2].toString()
                pyRelay = resultTuple[3]

                // Start Live Updates foreground service shortly after cold-start UI settles
                // so Notification/Service class loading never drops frames right after launch.
                scope.launch {
                    delay(2200L)
                    if (StudyLiveUpdateService.isUserSessionActive() && !_liveState.value.running) {
                        StudyLiveUpdateService.postUpdate(ctx)
                    }
                }
            } catch (t: Throwable) {
                _initError.value = "后端初始化失败：${t.message ?: t}"
                started = false
            }
        }
    }

    @Volatile
    private var lastVideoStateLogMs: Long = 0L

    private fun onLiveUpdateTelemetry(stateJson: String) {
        val prev = _liveState.value
        val prevStage = prev.stage
        val prevSub = prev.subtitle
        val state = LiveUpdateState.fromJson(stateJson)
        _liveState.value = state
        val shouldKeepWebViewVisible = state.running || state.mode == "exam" || state.mode == "homework"
        val prevShouldKeepVisible = prev.running || prev.mode == "exam" || prev.mode == "homework"
        if (shouldKeepWebViewVisible != prevShouldKeepVisible) {
            chaoxingController?.setBackgroundKeepAlive(shouldKeepWebViewVisible)
        }
        if (state.stage != prevStage || state.subtitle != prevSub) {
            val isSameVideoStage = state.stage == "video" && prevStage == "video"
            val nowMs = System.currentTimeMillis()
            if (!isSameVideoStage || state.progress != prev.progress || nowMs - lastVideoStateLogMs >= 9_500L) {
                if (state.stage == "video") {
                    lastVideoStateLogMs = nowMs
                }
                DebugLogExporter.recordAppEvent(
                    "LiveState",
                    "running=${state.running} mode=${state.mode} stage=${state.stage} progress=${state.progress}% sub=${state.subtitle}",
                )
            }
        }
        val ctx = appContext ?: return
        val bannerStages = setOf("sign_success", "pending_submit", "submitted")
        if (StudyLiveUpdateService.isUserSessionActive() &&
            (state.running ||
                state.needsAttention ||
                state.stage in bannerStages ||
                prevStage in bannerStages ||
                state.stage.isEmpty())
        ) {
            StudyLiveUpdateService.postUpdate(ctx, stateJson)
        }
    }

    fun pauseCurrentTask() {
        scope.launch {
            runCatching { pyController?.callAttr("pause_solve") }
        }
    }

    fun resumeCurrentTask() {
        scope.launch {
            runCatching { pyController?.callAttr("resume_solve") }
        }
    }

    fun togglePauseCurrentTask() {
        scope.launch {
            runCatching { pyController?.callAttr("toggle_pause_solve") }
        }
    }

    fun stopCurrentTask() {
        scope.launch {
            runCatching { pyController?.callAttr("stop_solve") }
        }
    }

    fun triggerManualWebSubmit(onResult: (Boolean, String) -> Unit) {
        val ctrl = chaoxingController
        if (ctrl == null) {
            onResult(false, "学习通页面未就绪")
            return
        }
        ctrl.triggerWebSubmitAndFocusDialog(
            onSubmitResultDetected = {
                val cur = _liveState.value
                if (!cur.running && cur.stage == "pending_submit") {
                    _liveState.value = cur.copy(
                        stage = "submitted",
                        shortCriticalText = "已提交",
                        subtitle = "已提交完成",
                    )
                    scope.launch {
                        delay(4500L)
                        val latest = _liveState.value
                        if (!latest.running && latest.stage == "submitted") {
                            _liveState.value = latest.copy(stage = "", shortCriticalText = "待命中")
                        }
                    }
                }
            },
            onTriggerFinished = onResult,
        )
    }

    fun openExternalUrl(url: String) {
        val ctx = appContext ?: return
        if (url.isBlank()) return
        mainHandler.post {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
            }
        }
    }

    suspend fun fetchStudyCoursesJson(clearRateLimit: Boolean = false): String = withContext(Dispatchers.IO) {
        runCatching {
            val cookies = chaoxingController?.getChaoxingCookiesJson() ?: "[]"
            val py = Python.getInstance()
            val mod = py.getModule("android_study_data")
            if (clearRateLimit) {
                runCatching { mod.callAttr("clear_rate_limit_cooldown") }
            }
            mod.callAttr("fetch_study_courses_json", cookies).toString()
        }.getOrElse { err ->
            """{"ok":false,"error":"${err.message.orEmpty().replace("\"", "'")}","courses":[]}"""
        }
    }

    suspend fun fetchStudyCoursesProgressJson(coursesJson: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val cookies = chaoxingController?.getChaoxingCookiesJson() ?: "[]"
            val py = Python.getInstance()
            val mod = py.getModule("android_study_data")
            mod.callAttr("fetch_study_courses_progress_json", cookies, coursesJson).toString()
        }.getOrElse { err ->
            """{"ok":false,"error":"${err.message.orEmpty().replace("\"", "'")}","progress":[]}"""
        }
    }

    suspend fun fetchSingleCourseProgressJson(
        courseId: String,
        classId: String,
        cpi: String,
        courseUrl: String = "",
        forceRefresh: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        runCatching {
            val cookies = chaoxingController?.getChaoxingCookiesJson() ?: "[]"
            val py = Python.getInstance()
            val mod = py.getModule("android_study_data")
            mod.callAttr(
                "fetch_single_course_progress_json",
                cookies,
                courseId,
                classId,
                cpi,
                courseUrl,
                forceRefresh,
            ).toString()
        }.getOrElse { err ->
            """{"ok":false,"error":"${err.message.orEmpty().replace("\"", "'")}"}"""
        }
    }

    suspend fun fetchStudyCourseTabJson(
        courseId: String,
        classId: String,
        cpi: String,
        tabKey: String,
        courseName: String = "",
        courseUrl: String = "",
    ): String = withContext(Dispatchers.IO) {
        runCatching {
            val cookies = chaoxingController?.getChaoxingCookiesJson() ?: "[]"
            val py = Python.getInstance()
            val mod = py.getModule("android_study_data")
            mod.callAttr(
                "fetch_study_course_tab_json",
                cookies,
                courseId,
                classId,
                cpi,
                tabKey,
                courseName,
                courseUrl,
            ).toString()
        }.getOrElse { err ->
            """{"ok":false,"error":"${err.message.orEmpty().replace("\"", "'")}"}"""
        }
    }

    suspend fun fetchStudyHomeworksJson(coursesJson: String = ""): String = withContext(Dispatchers.IO) {
        runCatching {
            val cookies = chaoxingController?.getChaoxingCookiesJson() ?: "[]"
            val py = Python.getInstance()
            val mod = py.getModule("android_study_data")
            mod.callAttr("fetch_study_homeworks_json", cookies, coursesJson).toString()
        }.getOrElse { err ->
            """{"ok":false,"error":"${err.message.orEmpty().replace("\"", "'")}","homeworks":[]}"""
        }
    }

    suspend fun fetchStudyInboxJson(lastValue: String = ""): String = withContext(Dispatchers.IO) {
        runCatching {
            val cookies = chaoxingController?.getChaoxingCookiesJson() ?: "[]"
            val py = Python.getInstance()
            val mod = py.getModule("android_study_data")
            mod.callAttr("fetch_study_inbox_json", cookies, lastValue).toString()
        }.getOrElse { err ->
            """{"ok":false,"error":"${err.message.orEmpty().replace("\"", "'")}","messages":[]}"""
        }
    }

    suspend fun fetchStudyCourseDetailJson(
        courseId: String,
        classId: String,
        cpi: String,
        courseName: String = "",
        courseUrl: String = "",
    ): String = withContext(Dispatchers.IO) {
        runCatching {
            val cookies = chaoxingController?.getChaoxingCookiesJson() ?: "[]"
            val py = Python.getInstance()
            val mod = py.getModule("android_study_data")
            mod.callAttr(
                "fetch_study_course_detail_json",
                cookies,
                courseId,
                classId,
                cpi,
                courseName,
                courseUrl,
            ).toString()
        }.getOrElse { err ->
            """{"ok":false,"error":"${err.message.orEmpty().replace("\"", "'")}"}"""
        }
    }

    fun shutdown() {
        val ctx = appContext
        scope.launch {
            runCatching { pyRelay?.callAttr("stop") }
            runCatching { pyServer?.callAttr("stop") }
        }
        if (ctx != null) {
            StudyLiveUpdateService.shutdown(ctx)
        }
    }
}
