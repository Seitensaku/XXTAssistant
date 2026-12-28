package com.xxtcracked.mobile.plugin.exam

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ExamSetupActivity : Activity() {

    companion object {
        private const val REQ_MEDIA_PROJECTION = 1002
        private const val REQ_POST_NOTIFICATIONS_CAPTURE = 1003
        private const val REQ_POST_NOTIFICATIONS_LIVE = 1004
        private const val CHAOXING_PKG = "com.chaoxing.mobile"
        private const val PREFS_SETUP = "exam_setup_prefs"
        private const val KEY_HAS_LAUNCHED_ONCE = "has_launched_live_once"
        private val HOST_PACKAGES = listOf("com.XxtAssistant.mobile")
    }

    private data class SetupPalette(
        val isDark: Boolean,
        val background: Int,
        val cardBg: Int,
        val cardStroke: Int,
        val titleColor: Int,
        val bodyColor: Int,
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val okContainer: Int,
        val okText: Int,
        val errorText: Int,
        val pendingContainer: Int,
        val pendingText: Int,
        val warnBg: Int,
        val warnStroke: Int,
        val warnText: Int,
        val readyCtaBg: Int,
        val readyCtaText: Int,
    )

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var bridgeAndThemeJob: Job? = null

    private lateinit var scrollView: ScrollView
    private lateinit var rootContainer: LinearLayout
    private lateinit var bridgeCardView: LinearLayout
    private lateinit var headerTitleView: TextView
    private lateinit var headerSubtitleView: TextView

    private lateinit var bridgeStatusText: TextView
    private lateinit var aiStatusDivider: View
    private lateinit var aiEngineSummaryText: TextView
    private lateinit var aiEngineStateText: TextView
    private lateinit var openHostBtn: TextView

    private lateinit var step1Badge: TextView
    private lateinit var step1Btn: TextView
    private var step1WarnBox: LinearLayout? = null
    private var step1WarnText: TextView? = null
    private var step1GuideText: TextView? = null

    private lateinit var step2Badge: TextView
    private lateinit var step2Btn: TextView

    private lateinit var step3BatteryBadge: TextView
    private lateinit var step3BatteryBtn: TextView

    private lateinit var step5CaptureBadge: TextView
    private lateinit var step5CaptureBtn: TextView

    private lateinit var launchBtn: TextView
    private lateinit var liveOnlyBtn: TextView

    private var warnBox: LinearLayout? = null
    private var warnHeaderTitleView: TextView? = null
    private var warnChevronView: TextView? = null
    private var warnDetailsContainer: LinearLayout? = null
    private var warnTextView: TextView? = null
    private var warnExpanded = false
    private var warnAnimator: ValueAnimator? = null
    private var pendingA11yReturnCheck = false

    private val densityButtons = LinkedHashMap<ExamLiveUpdatePrefs.DensityPreset, TextView>()

    private val themedCards = mutableListOf<LinearLayout>()
    private val themedTitles = mutableListOf<TextView>()
    private val themedDescs = mutableListOf<TextView>()
    private val themedStepNums = mutableListOf<TextView>()
    private val themedStepBtns = mutableListOf<TextView>()
    private val themedSecondaryBtns = mutableListOf<TextView>()

    private var currentPalette: SetupPalette = buildPalette(
        ExamBackendClient.HostThemeSpec(mode = "light"),
    )
    private var lastNotifBasicOk = false
    private var lastLivePromotedOk = false
    private var lastA11yOk = false
    private var lastA11ySystemOnly = false
    private var lastHostBatteryOk = false
    private var lastCaptureOk = false
    private var lastBridgeOk: Boolean? = null
    private var lastAiEngineOk: Boolean? = null

    private val captureStateListener: (Boolean) -> Unit = {
        refreshPermissionStates()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(buildContentView())
        applyThemeSpec(ExamBackendClient.resolveCachedOrSystemThemeSpec(this))
        refreshPermissionStates()
    }

    override fun onStart() {
        super.onStart()
        ExamScreenCaptureHolder.addStateListener(captureStateListener)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStates()
        refreshDensityCardUi()
        val shouldCheckReturn = pendingA11yReturnCheck
        if (shouldCheckReturn) {
            pendingA11yReturnCheck = false
        }
        if (lastA11ySystemOnly) {
            uiScope.launch {
                ExamAccessibilityService.awaitConnected(this@ExamSetupActivity, 1200L)
                refreshPermissionStates()
                if (shouldCheckReturn) {
                    setWarnExpanded(!lastA11yOk, animate = true)
                }
            }
        } else if (shouldCheckReturn) {
            setWarnExpanded(!lastA11yOk, animate = true)
        }
        refreshHostBridgeAndTheme()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyThemeSpec(ExamBackendClient.resolveCachedOrSystemThemeSpec(this))
        refreshDensityCardUi()
        refreshHostBridgeAndTheme()
    }

    override fun onStop() {
        ExamScreenCaptureHolder.removeStateListener(captureStateListener)
        super.onStop()
    }

    override fun onDestroy() {
        warnAnimator?.cancel()
        warnAnimator = null
        bridgeAndThemeJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                val serviceIntent = Intent(this, ExamScreenCaptureService::class.java).apply {
                    action = ExamScreenCaptureService.ACTION_START
                    putExtra(ExamScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ExamScreenCaptureService.EXTRA_RESULT_DATA, data)
                }
                ContextCompat.startForegroundService(this, serviceIntent)
                Toast.makeText(this, "屏幕采集服务启动中...", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "未授予屏幕截图权限，将回退到纯节点识别模式", Toast.LENGTH_SHORT).show()
            }
            refreshPermissionStates()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_POST_NOTIFICATIONS_CAPTURE -> requestMediaProjection()
            REQ_POST_NOTIFICATIONS_LIVE -> {
                refreshPermissionStates()
                if (ExamLiveUpdateBrandHelper.isNativeLiveUpdateSupported(this) &&
                    !ExamLiveUpdateBrandHelper.canPostPromotedNotifications(this)
                ) {
                    ExamLiveUpdateBrandHelper.openNotificationSettings(this)
                }
            }
        }
    }

    private fun buildContentView(): View {
        val isApi30Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val brandInfo = ExamLiveUpdateBrandHelper.detectBrandInfo(this)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        scrollView = scroll

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(24))
        }
        rootContainer = root

        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }

        headerTitleView = TextView(this).apply {
            text = "XXT考试助手"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(headerTitleView)

        headerSubtitleView = TextView(this).apply {
            text = "通过系统实时窗识题与填入，不自动交卷"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(dpF(2), 1.12f)
        }
        root.addView(headerSubtitleView, lpMarginTop(6))

        // Host Bridge Status Card
        val bridgeCard = makeCard().apply {
            val row = LinearLayout(this@ExamSetupActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            bridgeStatusText = TextView(this@ExamSetupActivity).apply {
                text = "主程序桥接状态：检测中..."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            }
            row.addView(bridgeStatusText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            openHostBtn = makeSecondaryButton("打开主程序") {
                launchHostApp()
            }.apply {
                visibility = View.GONE
            }
            row.addView(openHostBtn)
            addView(row)

            aiStatusDivider = View(this@ExamSetupActivity).apply {
                setBackgroundColor(currentPalette.cardStroke)
            }
            addView(
                aiStatusDivider,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(8)
                },
            )

            aiEngineSummaryText = TextView(this@ExamSetupActivity).apply {
                text = "AI 引擎：检测中...\n思考深度：检测中..."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setLineSpacing(dpF(2), 1.15f)
            }
            addView(aiEngineSummaryText)

            aiEngineStateText = TextView(this@ExamSetupActivity).apply {
                text = "引擎状态：等待主程序连接"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
            }
            addView(aiEngineStateText, lpMarginTop(4))
        }
        bridgeCardView = bridgeCard
        root.addView(bridgeCard, lpMarginTop(14))

        // Step 1: Notification & Android 16+ Live Updates permission
        val step1Card = makeStepCard(
            stepNum = "1",
            title = "通知与实时窗权限",
            desc = "用于在顶部胶囊和实时窗中显示识题结果与操作按钮。",
            btnText = "去开启",
            onClick = { onRequestLiveUpdatePermission() },
        ) { badge, btn ->
            step1Badge = badge
            step1Btn = btn
        }
        val s1WarnBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dpF(12)
            }
        }
        val s1WarnTv = TextView(this).apply {
            text = "⚠ 切勿上滑收起实时窗！\n收起卡片请再点一次顶部胶囊，上滑会触发系统冷却，60 秒内无法常驻。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(dpF(2), 1.15f)
        }
        s1WarnBox.addView(s1WarnTv)
        step1WarnBox = s1WarnBox
        step1WarnText = s1WarnTv
        step1Card.addView(s1WarnBox, lpMarginTop(10))

        if (brandInfo.brandKey in setOf("samsung", "honor", "oppo", "xiaomi", "vivo")) {
            val guideTv = TextView(this).apply {
                text = brandInfo.shortHint
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setLineSpacing(dpF(2), 1.14f)
            }
            themedDescs.add(guideTv)
            step1GuideText = guideTv
            step1Card.addView(guideTv, lpMarginTop(8))
        }
        root.addView(step1Card, lpMarginTop(12))

        // Step 2: Accessibility + Android 13+ Restricted Settings Hint
        val step2Card = makeStepCard(
            stepNum = "2",
            title = "无障碍权限",
            desc = "用于读取当前题目并代点选项。",
            btnText = "去开启",
            onClick = { openAccessibilitySettings() },
        ) { badge, btn ->
            step2Badge = badge
            step2Btn = btn
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val wBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dpF(12)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    setWarnExpanded(!warnExpanded, animate = true)
                }
            }
            val wHeader = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val wTitle = TextView(this@ExamSetupActivity).apply {
                text = "开关灰显无法开启？"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
            }
            val wChevron = TextView(this@ExamSetupActivity).apply {
                text = "▸"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), 0, dp(2), 0)
            }
            wHeader.addView(wTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            wHeader.addView(wChevron)
            wBox.addView(wHeader)

            val wDetails = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, 0)
                visibility = View.GONE
            }
            val wTv = TextView(this@ExamSetupActivity).apply {
                text = buildRestrictedSettingsGuideText()
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setLineSpacing(dpF(2), 1.18f)
            }
            wDetails.addView(wTv)
            wDetails.addView(
                makeSecondaryButton("打开应用信息") {
                    openAppDetailsSettings()
                },
                lpMarginTop(8),
            )
            wBox.addView(
                wDetails,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            warnBox = wBox
            warnHeaderTitleView = wTitle
            warnChevronView = wChevron
            warnDetailsContainer = wDetails
            warnTextView = wTv
            setWarnExpanded(warnExpanded, animate = false)
            step2Card.addView(wBox, lpMarginTop(10))
        }
        root.addView(step2Card, lpMarginTop(12))

        // Step 3: Main app unrestricted battery policy
        val step3BatteryCard = makeStepCard(
            stepNum = "3",
            title = "主程序后台保活",
            desc = "将「XXT助手」电池设为无限制，防止识题时被杀后台。",
            btnText = "去设置",
            onClick = { openHostBatterySettings() },
        ) { badge, btn ->
            step3BatteryBadge = badge
            step3BatteryBtn = btn
        }
        root.addView(step3BatteryCard, lpMarginTop(12))

        // Step 4: Live Update pagination density & test preview
        val step4DensityCard = makeDensitySettingsCard()
        root.addView(step4DensityCard, lpMarginTop(12))

        // Step 5: MediaProjection fallback (API < 30 only)
        val step5CaptureCard = makeStepCard(
            stepNum = "5",
            title = "屏幕截图权限",
            desc = "用于截取当前题目画面。",
            btnText = "去授权",
            onClick = { startCapturePermissionFlow() },
        ) { badge, btn ->
            step5CaptureBadge = badge
            step5CaptureBtn = btn
        }.apply {
            visibility = if (isApi30Plus) View.GONE else View.VISIBLE
        }
        root.addView(step5CaptureCard, lpMarginTop(12))

        // Primary Launch Button
        launchBtn = TextView(this).apply {
            text = "启动实时窗并打开学习通"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dpF(24)
            }
            setOnClickListener { onLaunchClicked(openChaoxing = true) }
        }
        root.addView(launchBtn, lpMarginTop(18))

        liveOnlyBtn = TextView(this).apply {
            text = "仅启动实时窗"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dpF(20)
            }
            setOnClickListener { onLaunchClicked(openChaoxing = false) }
        }
        root.addView(liveOnlyBtn, lpMarginTop(10))

        val hasLaunchedOnce = getSharedPreferences(PREFS_SETUP, MODE_PRIVATE)
            .getBoolean(KEY_HAS_LAUNCHED_ONCE, false)
        updateLaunchButtonPlacement(hasLaunchedOnce)

        scroll.addView(root)
        return scroll
    }

    private fun makeDensitySettingsCard(): LinearLayout {
        val card = makeCard()
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val numView = TextView(this).apply {
            text = "4"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
            }
        }
        themedStepNums.add(numView)
        headerRow.addView(
            numView,
            LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginEnd = dp(8)
            },
        )

        val titleView = TextView(this).apply {
            text = "每页显示行数"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        themedTitles.add(titleView)
        headerRow.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(headerRow)

        val descView = TextView(this).apply {
            text = "实时窗文字显示不全时可调小一档。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dpF(2), 1.12f)
        }
        themedDescs.add(descView)
        card.addView(descView, lpMarginTop(6))

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        densityButtons.clear()
        val presets = ExamLiveUpdatePrefs.DensityPreset.entries
        presets.forEachIndexed { idx, preset ->
            val btn = TextView(this).apply {
                text = preset.label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), dp(9), dp(8), dp(9))
                background = GradientDrawable().apply {
                    cornerRadius = dpF(12)
                }
                setOnClickListener {
                    ExamLiveUpdatePrefs.setDensityPreset(this@ExamSetupActivity, preset)
                    refreshDensityCardUi()
                    ExamLiveUpdateService.refreshLayoutIfRunning(this@ExamSetupActivity)
                }
            }
            densityButtons[preset] = btn
            presetRow.addView(
                btn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < presets.lastIndex) marginEnd = dp(8)
                },
            )
        }
        card.addView(presetRow, lpMarginTop(10))

        val previewBtn = makeSecondaryButton("发送测试实时窗") {
            if (!ExamLiveUpdateBrandHelper.areBasicNotificationsEnabled(this)) {
                onRequestLiveUpdatePermission()
                Toast.makeText(this, "请先允许通知权限", Toast.LENGTH_SHORT).show()
                return@makeSecondaryButton
            }
            ExamLiveUpdateService.postPreview(applicationContext)
            Toast.makeText(this, "已发送测试实时窗", Toast.LENGTH_SHORT).show()
        }
        card.addView(previewBtn, lpMarginTop(10))

        refreshDensityCardUi()
        return card
    }

    private fun refreshDensityCardUi() {
        val current = ExamLiveUpdatePrefs.getDensityPreset(this)
        val p = currentPalette
        for ((preset, btn) in densityButtons) {
            val selected = preset == current
            btn.setTextColor(if (selected) p.onPrimary else p.onPrimaryContainer)
            (btn.background as? GradientDrawable)?.apply {
                setColor(if (selected) p.primary else p.primaryContainer)
                if (selected) {
                    setStroke(0, Color.TRANSPARENT)
                } else {
                    setStroke(dp(1), p.cardStroke)
                }
            }
        }
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dpF(16)
        }
    }.also { themedCards.add(it) }

    private fun makeStepCard(
        stepNum: String,
        title: String,
        desc: String,
        btnText: String,
        onClick: () -> Unit,
        bindViews: (badge: TextView, btn: TextView) -> Unit,
    ): LinearLayout {
        val card = makeCard()
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val numView = TextView(this).apply {
            text = stepNum
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
            }
        }
        themedStepNums.add(numView)
        headerRow.addView(
            numView,
            LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginEnd = dp(8)
            },
        )

        val titleView = TextView(this).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        themedTitles.add(titleView)
        headerRow.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val badge = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        headerRow.addView(badge)
        card.addView(headerRow)

        val descView = TextView(this).apply {
            text = desc
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dpF(2), 1.12f)
        }
        themedDescs.add(descView)
        card.addView(descView, lpMarginTop(6))

        val btn = TextView(this).apply {
            text = btnText
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dpF(20)
            }
            setOnClickListener { onClick() }
        }
        themedStepBtns.add(btn)
        card.addView(btn, lpMarginTop(10))

        bindViews(badge, btn)
        return card
    }

    private fun makeSecondaryButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dpF(12)
            }
            setOnClickListener { onClick() }
        }.also { themedSecondaryBtns.add(it) }

    private fun buildPalette(spec: ExamBackendClient.HostThemeSpec): SetupPalette {
        val dynamicSystemAccent = readSystemDynamicAccent(spec.mode != "light")
        return when (spec.mode) {
            "oled" -> {
                val primary = spec.primaryColor ?: dynamicSystemAccent ?: 0xFF6EA8FE.toInt()
                val onPrimary = spec.onPrimaryColor ?: 0xFF001C3B.toInt()
                SetupPalette(
                    isDark = true,
                    background = 0xFF000000.toInt(),
                    cardBg = 0xFF0D0D10.toInt(),
                    cardStroke = 0xFF2E2E36.toInt(),
                    titleColor = 0xFFF4F4F6.toInt(),
                    bodyColor = 0xFF9A9AA6.toInt(),
                    primary = primary,
                    onPrimary = onPrimary,
                    primaryContainer = 0xFF0E2342.toInt(),
                    onPrimaryContainer = 0xFFD6E6FF.toInt(),
                    okContainer = 0xFF0C2E1B.toInt(),
                    okText = 0xFF4ADE80.toInt(),
                    errorText = 0xFFF87171.toInt(),
                    pendingContainer = 0xFF291D06.toInt(),
                    pendingText = 0xFFFBBF24.toInt(),
                    warnBg = 0xFF1A1407.toInt(),
                    warnStroke = 0xFF4A370D.toInt(),
                    warnText = 0xFFFCD34D.toInt(),
                    readyCtaBg = 0xFF4ADE80.toInt(),
                    readyCtaText = 0xFF052E16.toInt(),
                )
            }

            "dark" -> {
                val isMiuix = spec.uiStyle == "miuix"
                val defaultPrimary = if (isMiuix) 0xFF3482FF.toInt() else 0xFFA8C7FA.toInt()
                val defaultOnPrimary = if (isMiuix) Color.WHITE else 0xFF062E6F.toInt()
                val primary = spec.primaryColor ?: dynamicSystemAccent ?: defaultPrimary
                val onPrimary = spec.onPrimaryColor ?: defaultOnPrimary
                SetupPalette(
                    isDark = true,
                    background = if (isMiuix) 0xFF000000.toInt() else 0xFF121318.toInt(),
                    cardBg = if (isMiuix) 0xFF1C1C1E.toInt() else 0xFF1D1F27.toInt(),
                    cardStroke = if (isMiuix) 0xFF2C2C2E.toInt() else 0xFF333642.toInt(),
                    titleColor = 0xFFF2F2F7.toInt(),
                    bodyColor = 0xFF9E9FA8.toInt(),
                    primary = primary,
                    onPrimary = onPrimary,
                    primaryContainer = 0xFF15315B.toInt(),
                    onPrimaryContainer = 0xFFC8E0FF.toInt(),
                    okContainer = 0xFF123B2B.toInt(),
                    okText = 0xFF34C789.toInt(),
                    errorText = 0xFFF87171.toInt(),
                    pendingContainer = 0xFF2E2109.toInt(),
                    pendingText = 0xFFFBBF24.toInt(),
                    warnBg = 0xFF241B0A.toInt(),
                    warnStroke = 0xFF543E14.toInt(),
                    warnText = 0xFFFDE68A.toInt(),
                    readyCtaBg = 0xFF34C789.toInt(),
                    readyCtaText = 0xFF062E1D.toInt(),
                )
            }

            else -> {
                val isMiuix = spec.uiStyle == "miuix"
                val defaultPrimary = if (isMiuix) 0xFF3482FF.toInt() else 0xFF2563EB.toInt()
                val primary = spec.primaryColor ?: dynamicSystemAccent ?: defaultPrimary
                val onPrimary = spec.onPrimaryColor ?: Color.WHITE
                SetupPalette(
                    isDark = false,
                    background = if (isMiuix) 0xFFF7F7F7.toInt() else 0xFFF6F8FC.toInt(),
                    cardBg = Color.WHITE,
                    cardStroke = 0xFFE6E8EC.toInt(),
                    titleColor = 0xFF1A1A1A.toInt(),
                    bodyColor = 0xFF5F6368.toInt(),
                    primary = primary,
                    onPrimary = onPrimary,
                    primaryContainer = 0xFFE5F0FF.toInt(),
                    onPrimaryContainer = 0xFF0E4AB8.toInt(),
                    okContainer = 0xFFD1FAE5.toInt(),
                    okText = 0xFF047857.toInt(),
                    errorText = 0xFFDC2626.toInt(),
                    pendingContainer = 0xFFFEF3C7.toInt(),
                    pendingText = 0xFFB45309.toInt(),
                    warnBg = 0xFFFFFBEB.toInt(),
                    warnStroke = 0xFFFDE68A.toInt(),
                    warnText = 0xFF92400E.toInt(),
                    readyCtaBg = 0xFF059669.toInt(),
                    readyCtaText = Color.WHITE,
                )
            }
        }
    }

    private fun readSystemDynamicAccent(dark: Boolean): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val overlay = runCatching {
            Settings.Secure.getString(contentResolver, "theme_customization_overlay_packages")
        }.getOrNull()?.trim().orEmpty()
        if (overlay.isBlank() || overlay == "{}") return null
        val hasMonet = overlay.contains("system_palette", ignoreCase = true) ||
            overlay.contains("accent_color", ignoreCase = true) ||
            overlay.contains("color_source", ignoreCase = true) ||
            overlay.contains("monet", ignoreCase = true)
        if (!hasMonet) return null
        val resId = if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
        return runCatching { ContextCompat.getColor(this, resId) }.getOrNull()
    }

    private fun applyThemeSpec(spec: ExamBackendClient.HostThemeSpec) {
        val p = buildPalette(spec)
        currentPalette = p

        scrollView.setBackgroundColor(p.background)
        headerTitleView.setTextColor(p.titleColor)
        headerSubtitleView.setTextColor(p.bodyColor)

        for (card in themedCards) {
            (card.background as? GradientDrawable)?.apply {
                setColor(p.cardBg)
                setStroke(dp(1), p.cardStroke)
            }
        }
        for (tv in themedTitles) {
            tv.setTextColor(p.titleColor)
        }
        for (tv in themedDescs) {
            tv.setTextColor(p.bodyColor)
        }
        for (tv in themedStepNums) {
            tv.setTextColor(p.onPrimaryContainer)
            (tv.background as? GradientDrawable)?.setColor(p.primaryContainer)
        }
        for (btn in themedStepBtns) {
            btn.setTextColor(p.onPrimary)
            (btn.background as? GradientDrawable)?.setColor(p.primary)
        }
        for (btn in themedSecondaryBtns) {
            btn.setTextColor(p.onPrimaryContainer)
            (btn.background as? GradientDrawable)?.setColor(p.primaryContainer)
        }

        step1WarnBox?.let { box ->
            (box.background as? GradientDrawable)?.apply {
                setColor(p.warnBg)
                setStroke(dp(1), p.warnStroke)
            }
        }
        step1WarnText?.setTextColor(p.warnText)

        warnBox?.let { box ->
            (box.background as? GradientDrawable)?.apply {
                setColor(p.warnBg)
                setStroke(dp(1), p.warnStroke)
            }
        }
        warnHeaderTitleView?.setTextColor(p.warnText)
        warnChevronView?.setTextColor(p.warnText)
        warnTextView?.setTextColor(p.warnText)

        liveOnlyBtn.setTextColor(p.onPrimaryContainer)
        (liveOnlyBtn.background as? GradientDrawable)?.setColor(p.primaryContainer)

        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !p.isDark
            isAppearanceLightNavigationBars = !p.isDark
        }

        refreshDensityCardUi()
        reapplyDynamicBadgesAndStatus()
    }

    private fun refreshPermissionStates() {
        lastNotifBasicOk = ExamLiveUpdateBrandHelper.areBasicNotificationsEnabled(this)
        lastLivePromotedOk = ExamLiveUpdateBrandHelper.canPostPromotedNotifications(this)
        lastA11yOk = ExamAccessibilityService.isConnected()
        lastA11ySystemOnly = !lastA11yOk && ExamAccessibilityService.isEnabledInSystemSettings(this)
        val isApi30Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val hostPkg = HOST_PACKAGES.first()
        lastHostBatteryOk = runCatching {
            val pm = getSystemService(PowerManager::class.java)
            pm?.isIgnoringBatteryOptimizations(hostPkg) == true
        }.getOrDefault(false)
        lastCaptureOk = isApi30Plus || ExamScreenCaptureHolder.isReady()

        val nativeLiveSupported = ExamLiveUpdateBrandHelper.isNativeLiveUpdateSupported(this)
        step1Btn.text = when {
            lastLivePromotedOk -> "已就绪（查看设置）"
            lastNotifBasicOk && !nativeLiveSupported -> "已就绪（通知栏）"
            lastNotifBasicOk && ExamLiveUpdateBrandHelper.isAndroid16Plus() -> "去开启实时更新"
            else -> "去开启"
        }
        step2Btn.text = when {
            lastA11yOk -> "已连接（查看设置）"
            lastA11ySystemOnly -> "连接断开，重新开启"
            else -> "去开启"
        }
        step3BatteryBtn.text = if (lastHostBatteryOk) "已设置（查看设置）" else "去设置"
        if (!isApi30Plus) {
            step5CaptureBtn.text = if (lastCaptureOk) "已授权（重新授权）" else "去授权"
        }

        reapplyDynamicBadgesAndStatus()
    }

    private fun reapplyDynamicBadgesAndStatus() {
        val p = currentPalette
        val nativeLiveSupported = ExamLiveUpdateBrandHelper.isNativeLiveUpdateSupported(this)
        val step1Ok = lastLivePromotedOk || (lastNotifBasicOk && !nativeLiveSupported)
        val step1OkLabel = if (lastLivePromotedOk) "已就绪" else "通知栏就绪"
        val step1PendingLabel = if (lastNotifBasicOk && nativeLiveSupported) {
            "需开实时窗"
        } else {
            "待开启"
        }
        applyBadgeStyle(step1Badge, step1Ok, step1OkLabel, step1PendingLabel, p)
        applyBadgeStyle(
            step2Badge,
            lastA11yOk,
            "已连接",
            if (lastA11ySystemOnly) "需重开" else "待开启",
            p,
        )
        applyBadgeStyle(step3BatteryBadge, lastHostBatteryOk, "已无限制", "建议设置", p)
        val step5OkLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "已自动就绪" else "已就绪"
        applyBadgeStyle(step5CaptureBadge, lastCaptureOk, step5OkLabel, "待授权", p)

        val allCoreReady = lastNotifBasicOk && lastA11yOk
        (launchBtn.background as? GradientDrawable)?.setColor(
            if (allCoreReady) p.readyCtaBg else p.primary,
        )
        launchBtn.setTextColor(
            if (allCoreReady) p.readyCtaText else p.onPrimary,
        )

        when (lastBridgeOk) {
            true -> bridgeStatusText.setTextColor(p.okText)
            false -> bridgeStatusText.setTextColor(p.pendingText)
            null -> bridgeStatusText.setTextColor(p.bodyColor)
        }

        aiStatusDivider.setBackgroundColor(p.cardStroke)
        aiEngineSummaryText.setTextColor(p.bodyColor)
        when (lastAiEngineOk) {
            true -> aiEngineStateText.setTextColor(p.okText)
            false -> aiEngineStateText.setTextColor(p.errorText)
            null -> aiEngineStateText.setTextColor(p.bodyColor)
        }
    }

    private fun applyBadgeStyle(
        badge: TextView,
        ok: Boolean,
        okText: String,
        pendingText: String,
        p: SetupPalette,
    ) {
        badge.text = if (ok) "✓ $okText" else pendingText
        badge.setTextColor(if (ok) p.okText else p.pendingText)
        badge.background = GradientDrawable().apply {
            cornerRadius = dpF(12)
            setColor(if (ok) p.okContainer else p.pendingContainer)
        }
    }

    private fun refreshHostBridgeAndTheme() {
        bridgeAndThemeJob?.cancel()
        bridgeAndThemeJob = uiScope.launch {
            val res = ExamBackendClient.checkBridgeHandshake(this@ExamSetupActivity)
            val themeSpec = ExamBackendClient.resolveCachedOrSystemThemeSpec(this@ExamSetupActivity)
            applyThemeSpec(themeSpec)

            if (res.ok) {
                lastBridgeOk = true
                bridgeStatusText.text = "主程序桥接状态：已连接（后端就绪）"
                openHostBtn.visibility = View.GONE
                lastAiEngineOk = null
                aiEngineSummaryText.text = "AI 引擎：检测中...\n思考深度：检测中..."
                aiEngineStateText.text = "引擎状态：检测中..."
                reapplyDynamicBadgesAndStatus()

                val aiRes = ExamBackendClient.fetchAiEngineStatus(this@ExamSetupActivity)
                if (aiRes.ok) {
                    val prov = aiRes.provider.ifBlank { "未选择" }
                    val modelPart = if (aiRes.model.isNotBlank()) "（${aiRes.model}）" else ""
                    val effortPart = aiRes.effortLabel.ifBlank { "未获取" }
                    aiEngineSummaryText.text = "AI 引擎：$prov$modelPart\n思考深度：$effortPart"
                    aiEngineStateText.text = "引擎状态：${aiRes.statusText.ifBlank { if (aiRes.engineOk) "正常" else "异常" }}"
                    lastAiEngineOk = aiRes.engineOk
                } else {
                    aiEngineSummaryText.text = "AI 引擎：未获取\n思考深度：未获取"
                    aiEngineStateText.text = "引擎状态：${aiRes.statusText.ifBlank { "异常" }}"
                    lastAiEngineOk = false
                }
            } else {
                lastBridgeOk = false
                bridgeStatusText.text = "主程序桥接：${res.error}"
                openHostBtn.visibility = View.VISIBLE
                lastAiEngineOk = false
                aiEngineSummaryText.text = "AI 引擎：未获取\n思考深度：未获取"
                aiEngineStateText.text = "引擎状态：异常（主程序未连接）"
            }
            reapplyDynamicBadgesAndStatus()
        }
    }

    private fun onRequestLiveUpdatePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS_LIVE)
            return
        }
        val info = ExamLiveUpdateBrandHelper.detectBrandInfo(this)
        if (info.brandKey == "samsung" && ExamLiveUpdateBrandHelper.areBasicNotificationsEnabled(this)) {
            val dialogTheme = if (currentPalette.isDark) {
                android.R.style.Theme_DeviceDefault_Dialog_Alert
            } else {
                android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
            }
            AlertDialog.Builder(this, dialogTheme)
                .setTitle("三星实时窗开启步骤")
                .setMessage(info.shortHint)
                .setPositiveButton("打开通知设置") { _, _ ->
                    ExamLiveUpdateBrandHelper.openNotificationSettings(this)
                }
                .setNegativeButton("知道了", null)
                .show()
            return
        }
        ExamLiveUpdateBrandHelper.openNotificationSettings(this)
    }

    private fun setWarnExpanded(expanded: Boolean, animate: Boolean) {
        warnAnimator?.cancel()
        warnAnimator = null
        warnChevronView?.animate()?.cancel()
        warnExpanded = expanded

        val box = warnBox
        val details = warnDetailsContainer
        val chevron = warnChevronView
        if (!animate || box == null || details == null) {
            details?.let { d ->
                val lp = d.layoutParams
                if (lp != null) {
                    lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
                    d.layoutParams = lp
                }
                d.alpha = 1f
                d.visibility = if (expanded) View.VISIBLE else View.GONE
                d.requestLayout()
            }
            chevron?.rotation = if (expanded) 90f else 0f
            return
        }

        chevron?.animate()
            ?.rotation(if (expanded) 90f else 0f)
            ?.setDuration(200L)
            ?.start()

        if (expanded) {
            val availWidth = (box.width - box.paddingLeft - box.paddingRight).coerceAtLeast(0)
            details.measure(
                View.MeasureSpec.makeMeasureSpec(availWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val targetH = details.measuredHeight
            val startH = if (details.visibility == View.VISIBLE && details.height > 0) details.height else 0
            val startAlpha = if (startH > 0) details.alpha else 0f
            if (targetH <= startH) {
                val lp = details.layoutParams
                if (lp != null) {
                    lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
                    details.layoutParams = lp
                }
                details.alpha = 1f
                details.visibility = View.VISIBLE
                details.requestLayout()
                return
            }
            details.visibility = View.VISIBLE
            details.layoutParams?.let { lp ->
                lp.height = startH
                details.layoutParams = lp
            }
            details.alpha = startAlpha
            var cancelled = false
            warnAnimator = ValueAnimator.ofInt(startH, targetH).apply {
                duration = 220L
                interpolator = DecelerateInterpolator()
                addUpdateListener { va ->
                    val lp = details.layoutParams ?: return@addUpdateListener
                    lp.height = va.animatedValue as Int
                    details.layoutParams = lp
                    details.alpha = startAlpha + (1f - startAlpha) * va.animatedFraction
                    details.requestLayout()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (warnAnimator === animation) warnAnimator = null
                        if (!cancelled && warnExpanded) {
                            details.layoutParams?.let { lp ->
                                lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
                                details.layoutParams = lp
                            }
                            details.alpha = 1f
                            details.requestLayout()
                        }
                    }
                })
                start()
            }
        } else {
            if (details.visibility != View.VISIBLE || details.height <= 0) {
                details.visibility = View.GONE
                details.layoutParams?.let { lp ->
                    lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
                    details.layoutParams = lp
                }
                details.alpha = 1f
                return
            }
            val startH = details.height
            val startAlpha = details.alpha
            var cancelled = false
            warnAnimator = ValueAnimator.ofInt(startH, 0).apply {
                duration = 180L
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { va ->
                    val lp = details.layoutParams ?: return@addUpdateListener
                    lp.height = va.animatedValue as Int
                    details.layoutParams = lp
                    details.alpha = startAlpha * (1f - va.animatedFraction)
                    details.requestLayout()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (warnAnimator === animation) warnAnimator = null
                        if (!cancelled && !warnExpanded) {
                            details.visibility = View.GONE
                            details.layoutParams?.let { lp ->
                                lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
                                details.layoutParams = lp
                            }
                            details.alpha = 1f
                            details.requestLayout()
                        }
                    }
                })
                start()
            }
        }
    }

    private fun buildRestrictedSettingsGuideText(): CharSequence {
        val sb = SpannableStringBuilder("先点上方尝试开启一次，再按机型解除受限：\n\n")
        val groups = listOf(
            "小米 / OPPO：" to "应用信息 → 权限管理 → 右上角「⋮」→ 允许受限制的设置",
            "三星 / vivo / 原生 / Pixel：" to "应用信息 → 右上角「⋮」→ 允许受限制的设置",
            "荣耀：" to "开启无障碍时，点页面上方红字解除受限",
        )
        groups.forEachIndexed { idx, (brand, steps) ->
            val start = sb.length
            sb.append(brand)
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append('\n')
            sb.append(steps)
            if (idx < groups.lastIndex) {
                sb.append("\n\n")
            }
        }
        return sb
    }

    private fun openAccessibilitySettings() {
        pendingA11yReturnCheck = true
        runCatching {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }.onFailure {
            pendingA11yReturnCheck = false
            Toast.makeText(this, "无法打开无障碍设置，请手动前往系统设置", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAppDetailsSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            )
        }
    }

    private fun openHostBatterySettings() {
        val hostPkg = HOST_PACKAGES.firstOrNull { pkg ->
            runCatching {
                packageManager.getPackageInfo(pkg, 0)
                true
            }.getOrDefault(false)
        } ?: HOST_PACKAGES.first()
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$hostPkg")),
            )
            Toast.makeText(this, "请在电池/耗电管理中将 XXT助手 设为「无限制」", Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(this, "未检测到 XXT助手 主程序，请先安装并打开主程序", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startCapturePermissionFlow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS_CAPTURE)
            return
        }
        requestMediaProjection()
    }

    @Suppress("DEPRECATION")
    private fun requestMediaProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        if (mpm == null) {
            Toast.makeText(this, "当前系统不支持屏幕采集", Toast.LENGTH_SHORT).show()
            return
        }
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        runCatching {
            startActivityForResult(captureIntent, REQ_MEDIA_PROJECTION)
        }.onFailure { err ->
            Toast.makeText(this, "无法发起截图授权：${err.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateLaunchButtonPlacement(promotedToTop: Boolean) {
        if (!::rootContainer.isInitialized || !::launchBtn.isInitialized || !::bridgeCardView.isInitialized) return
        (launchBtn.parent as? android.view.ViewGroup)?.removeView(launchBtn)
        if (promotedToTop) {
            val bridgeIdx = rootContainer.indexOfChild(bridgeCardView)
            val insertIdx = if (bridgeIdx >= 0) bridgeIdx + 1 else 0
            rootContainer.addView(launchBtn, insertIdx, lpMarginTop(12))
        } else {
            val liveIdx = rootContainer.indexOfChild(liveOnlyBtn)
            val insertIdx = if (liveIdx >= 0) liveIdx else rootContainer.childCount
            rootContainer.addView(launchBtn, insertIdx, lpMarginTop(18))
        }
    }

    private fun onLaunchClicked(openChaoxing: Boolean) {
        refreshPermissionStates()
        val issues = mutableListOf<String>()
        if (lastBridgeOk != true) {
            issues.add("• 主程序桥接状态异常（未连接或后端未就绪）")
        }
        if (lastBridgeOk == true && lastAiEngineOk != true) {
            issues.add(
                if (lastAiEngineOk == false) {
                    "• AI 引擎状态异常"
                } else {
                    "• AI 引擎状态仍在检测中，请稍候"
                },
            )
        }
        if (!lastNotifBasicOk) {
            issues.add("• 通知权限未开启（未开启将无法显示实时窗）")
        } else if (ExamLiveUpdateBrandHelper.isAndroid16Plus() && !lastLivePromotedOk) {
            issues.add("• 实时更新（Live Updates）开关未开启，状态栏胶囊可能不会置顶显示")
        }
        if (!lastA11yOk) {
            issues.add(
                if (lastA11ySystemOnly) {
                    "• 无障碍服务开关已开但连接已断开"
                } else {
                    "• 无障碍服务未开启"
                },
            )
        }
        if (!lastHostBatteryOk) {
            issues.add("• 主程序电池策略未设为「无限制」")
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !lastCaptureOk) {
            issues.add("• 旧版安卓屏幕截图未授权")
        }

        if (issues.isNotEmpty()) {
            val dialogTheme = if (currentPalette.isDark) {
                android.R.style.Theme_DeviceDefault_Dialog_Alert
            } else {
                android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
            }
            AlertDialog.Builder(this, dialogTheme)
                .setTitle("存在未就绪项")
                .setMessage(
                    "以下项目尚未就绪：\n" +
                        issues.joinToString("\n") +
                        "\n\n确定要继续启动实时窗吗？",
                )
                .setNegativeButton("取消", null)
                .setPositiveButton("继续启动") { _, _ ->
                    proceedLaunchLiveUpdate(openChaoxing)
                }
                .show()
            return
        }

        proceedLaunchLiveUpdate(openChaoxing)
    }

    private fun proceedLaunchLiveUpdate(openChaoxing: Boolean) {
        if (!ExamLiveUpdateBrandHelper.areBasicNotificationsEnabled(this)) {
            Toast.makeText(this, "通知权限未开启，请先允许通知", Toast.LENGTH_LONG).show()
            onRequestLiveUpdatePermission()
            return
        }

        ExamLiveUpdateService.start(applicationContext)
        getSharedPreferences(PREFS_SETUP, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HAS_LAUNCHED_ONCE, true)
            .apply()
        updateLaunchButtonPlacement(promotedToTop = true)

        if (openChaoxing) {
            val launchIntent = packageManager.getLaunchIntentForPackage(CHAOXING_PKG)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchIntent != null) {
                startActivity(launchIntent)
            } else {
                Toast.makeText(
                    this,
                    "实时窗已启动，未检测到学习通（$CHAOXING_PKG），请手动打开",
                    Toast.LENGTH_LONG,
                ).show()
            }
        } else {
            Toast.makeText(this, "实时窗已启动", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchHostApp() {
        for (pkg in HOST_PACKAGES) {
            val intent = packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent != null) {
                startActivity(intent)
                return
            }
        }
        Toast.makeText(this, "未检测到 XXT助手 主程序", Toast.LENGTH_SHORT).show()
    }

    private fun lpMarginTop(topDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(topDp)
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    private fun dpF(value: Int): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        )
}
