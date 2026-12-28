package com.xxtcracked.neo.runtime

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

data class BrandLiveUpdateInfo(
    val brandKey: String,
    val brandLabel: String,
    val featureName: String,
    val guideMessage: String,
)

/**
 * Brand-aware detection and settings deep-link helper for standard Android 16+ Live Updates
 * (Promoted Ongoing Notifications) across Samsung One UI, OPPO ColorOS, Honor MagicOS 10+,
 * and AOSP/Pixel devices.
 */
object LiveUpdateBrandHelper {

    private const val PREFS_NAME = "live_update_guide_prefs"
    private const val KEY_AUTO_PROMPT_DISMISSED = "auto_prompt_dismissed_v1"
    private const val ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS =
        "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"

    private val _manualGuideDialogVisible = MutableStateFlow(false)
    val manualGuideDialogVisible: StateFlow<Boolean> = _manualGuideDialogVisible.asStateFlow()

    fun requestManualGuideDialog() {
        _manualGuideDialogVisible.value = true
    }

    fun dismissManualGuideDialog() {
        _manualGuideDialogVisible.value = false
    }

    fun hasSystemPromotionSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        val promoIntent = Intent(ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        return runCatching {
            context.packageManager.resolveActivity(promoIntent, 0) != null
        }.getOrDefault(false)
    }

    fun isSupportedBrand(brandKey: String, context: Context? = null): Boolean {
        if (brandKey == "samsung" || brandKey == "oppo" || brandKey == "aosp") return true
        if (brandKey == "honor" && context != null) {
            return isLiveUpdateEnabled(context) || hasSystemPromotionSettings(context)
        }
        return false
    }

    fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0,
            ) == 1
        }.getOrDefault(false)
    }

    fun detectBrandInfo(context: Context? = null): BrandLiveUpdateInfo {
        val m = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        val display = "${Build.DISPLAY} ${Build.FINGERPRINT}".lowercase()
        val isAospLike = "lineage" in display ||
            "aosp" in display ||
            "pixel" in m ||
            "google" in m ||
            (("xiaomi" in m || "redmi" in m || "poco" in m) &&
                runCatching {
                    val miui = Class.forName("android.os.SystemProperties")
                        .getMethod("get", String::class.java)
                        .invoke(null, "ro.miui.ui.version.name") as? String
                    miui.isNullOrBlank()
                }.getOrDefault(false))

        return when {
            isAospLike -> BrandLiveUpdateInfo(
                brandKey = "aosp",
                brandLabel = "Android 原生",
                featureName = "实时更新",
                guideMessage = "开启通知与「实时更新」开关，即可在顶部胶囊查看刷课与答题进度。",
            )
            "honor" in m -> BrandLiveUpdateInfo(
                brandKey = "honor",
                brandLabel = "荣耀",
                featureName = "通知进度",
                guideMessage = "国行 MagicOS 暂未开放第三方原生实时窗上岛，开启通知后可在下拉通知栏查看实时进度。",
            )
            "oppo" in m || "oneplus" in m || "realme" in m -> BrandLiveUpdateInfo(
                brandKey = "oppo",
                brandLabel = "OPPO / 一加 / 真我",
                featureName = "流体云",
                guideMessage = "请在跳转后的通知设置页开启「流体云 / 实时更新」开关，即可在状态栏实时查看进度。",
            )
            "samsung" in m -> {
                val devStep = if (context?.let { isDeveloperOptionsEnabled(it) } == true) {
                    "1. 开发者选项已开启（可跳过）"
                } else {
                    "1. 设置 → 关于手机 → 软件信息 → 连续点击「编译编号」7 次开启开发者选项"
                }
                val msg = "三星 One UI 8 请按以下步骤开启实时窗：\n\n" +
                    "$devStep\n" +
                    "2. 开发者选项 → 底部「更多设置」→ 开启「所有应用的实时通知」"
                BrandLiveUpdateInfo(
                    brandKey = "samsung",
                    brandLabel = "三星",
                    featureName = "实时窗 (Now Bar)",
                    guideMessage = msg,
                )
            }
            "xiaomi" in m || "redmi" in m || "poco" in m -> BrandLiveUpdateInfo(
                brandKey = "xiaomi",
                brandLabel = "小米 / 红米",
                featureName = "通知进度",
                guideMessage = "国行澎湃 OS 限制第三方原生实时窗上岛，开启通知后可在下拉通知栏查看实时进度。",
            )
            "vivo" in m || "iqoo" in m -> BrandLiveUpdateInfo(
                brandKey = "vivo",
                brandLabel = "vivo / iQOO",
                featureName = "通知进度",
                guideMessage = "国行 OriginOS 限制第三方原生实时窗上岛，开启通知后可在下拉通知栏查看实时进度。",
            )
            else -> BrandLiveUpdateInfo(
                brandKey = "other",
                brandLabel = Build.MANUFACTURER.ifBlank { "Android" },
                featureName = "实时更新",
                guideMessage = "请在通知设置页开启「允许通知」与「实时更新」开关。",
            )
        }
    }

    fun areBasicNotificationsEnabled(context: Context): Boolean {
        return runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
    }

    fun isLiveUpdateEnabled(context: Context): Boolean {
        if (!areBasicNotificationsEnabled(context)) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            return runCatching {
                val nm = context.getSystemService(NotificationManager::class.java)
                nm != null && nm.canPostPromotedNotifications()
            }.getOrDefault(false)
        }
        return true
    }

    fun shouldAutoPromptOnce(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_AUTO_PROMPT_DISMISSED, false)) return false
        if (!areBasicNotificationsEnabled(context)) return true
        val info = detectBrandInfo(context)
        if (!isSupportedBrand(info.brandKey, context)) return false
        return !isLiveUpdateEnabled(context)
    }

    fun markAutoPromptDismissed(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_PROMPT_DISMISSED, true)
            .apply()
    }

    fun buildStatusJson(context: Context): String {
        val info = detectBrandInfo(context)
        val enabled = isLiveUpdateEnabled(context)
        return JSONObject().apply {
            put("enabled", enabled)
            put("supported", isSupportedBrand(info.brandKey, context))
            put("brandKey", info.brandKey)
            put("brandLabel", info.brandLabel)
            put("featureName", info.featureName)
            put("isAndroid16Plus", Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA)
            put("devOptionsEnabled", isDeveloperOptionsEnabled(context))
        }.toString()
    }

    fun openBrandLiveUpdateSettings(context: Context) {
        val pkg = context.packageName
        val uid = context.applicationInfo.uid
        val info = detectBrandInfo(context)

        // 0. Samsung One UI 8: show manual text guide dialog directly (unless basic notifications are off)
        if (info.brandKey == "samsung") {
            if (!areBasicNotificationsEnabled(context)) {
                val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                    putExtra("app_package", pkg)
                    putExtra("app_uid", uid)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(notifIntent) }.isSuccess) return
            } else {
                requestManualGuideDialog()
                return
            }
        }

        // 1. Android 16+ official Live Updates promotion toggle page (Honor MagicOS 10+, ColorOS 16+, AOSP/Pixel)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            areBasicNotificationsEnabled(context) &&
            !isLiveUpdateEnabled(context)
        ) {
            val promoIntent = Intent(ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(promoIntent) }.isSuccess) return
        }

        // 2. Fallback: App Notification Settings
        val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            putExtra("app_package", pkg)
            putExtra("app_uid", uid)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(notifIntent) }.isSuccess) return

        // 3. Final fallback: App Details page
        val appDetails = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$pkg"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(appDetails) }
    }
}
