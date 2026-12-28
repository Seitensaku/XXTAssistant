package com.xxtcracked.mobile.plugin.exam

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

data class ExamBrandLiveUpdateInfo(
    val brandKey: String,
    val brandLabel: String,
    val featureName: String,
    val shortHint: String,
)

/**
 * Brand-aware notification & Android 16+ Live Updates helper for the standalone Exam Plugin.
 * Uses only standard Android Live Updates APIs (no proprietary OEM SDKs).
 */
object ExamLiveUpdateBrandHelper {

    private const val ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS =
        "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"

    fun isAndroid16Plus(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

    fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0,
            ) == 1
        }.getOrDefault(false)
    }

    fun detectBrandInfo(context: Context? = null): ExamBrandLiveUpdateInfo {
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
            isAospLike -> ExamBrandLiveUpdateInfo(
                brandKey = "aosp",
                brandLabel = "Android 原生",
                featureName = "实时窗",
                shortHint = "开启通知与「实时更新」开关即可在顶部胶囊使用。",
            )
            "honor" in m -> ExamBrandLiveUpdateInfo(
                brandKey = "honor",
                brandLabel = "荣耀",
                featureName = "实时窗",
                shortHint = "国行 MagicOS 暂未开放第三方原生实时窗，未显示胶囊时直接在下拉通知栏使用即可。",
            )
            "oppo" in m || "oneplus" in m || "realme" in m -> ExamBrandLiveUpdateInfo(
                brandKey = "oppo",
                brandLabel = "OPPO / 一加 / 真我",
                featureName = "流体云",
                shortHint = "在通知管理页开启「流体云 / 实时更新」开关即可。",
            )
            "samsung" in m -> {
                val devTip = if (context?.let { isDeveloperOptionsEnabled(it) } == true) {
                    "开发者选项 → 底部「更多设置」→ 开启「所有应用的实时通知」。"
                } else {
                    "先开启开发者选项，再进入「更多设置」开启「所有应用的实时通知」。"
                }
                ExamBrandLiveUpdateInfo(
                    brandKey = "samsung",
                    brandLabel = "三星",
                    featureName = "实时窗",
                    shortHint = devTip,
                )
            }
            "xiaomi" in m || "redmi" in m || "poco" in m -> ExamBrandLiveUpdateInfo(
                brandKey = "xiaomi",
                brandLabel = "小米 / 红米",
                featureName = "实时窗",
                shortHint = "国行澎湃 OS 限制第三方上岛，未显示胶囊时直接在下拉通知栏使用即可。",
            )
            "vivo" in m || "iqoo" in m -> ExamBrandLiveUpdateInfo(
                brandKey = "vivo",
                brandLabel = "vivo / iQOO",
                featureName = "实时窗",
                shortHint = "国行 OriginOS 限制第三方上岛，未显示胶囊时直接在下拉通知栏使用即可。",
            )
            else -> ExamBrandLiveUpdateInfo(
                brandKey = "other",
                brandLabel = Build.MANUFACTURER.ifBlank { "Android" },
                featureName = "实时窗",
                shortHint = "开启通知与「实时更新」开关即可使用。",
            )
        }
    }

    fun areBasicNotificationsEnabled(context: Context): Boolean {
        return runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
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

    /**
     * Whether this device actually exposes Android 16+ native Live Updates promotion
     * (either already granted, Samsung Developer Options, or a resolvable system promotion toggle).
     * Returns false on CN OEM ROMs (e.g., MagicOS 10 CN / HyperOS 3 CN / OriginOS 6 CN)
     * that omit native promotion UI and permission plumbing.
     */
    fun isNativeLiveUpdateSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        if (canPostPromotedNotifications(context)) return true
        val brandKey = detectBrandInfo(context).brandKey
        if (brandKey == "samsung") return true
        return hasSystemPromotionSettings(context)
    }

    fun canPostPromotedNotifications(context: Context): Boolean {
        if (!areBasicNotificationsEnabled(context)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            return runCatching {
                val nm = context.getSystemService(NotificationManager::class.java)
                nm != null && nm.canPostPromotedNotifications()
            }.getOrDefault(false)
        }
        return true
    }

    fun openNotificationSettings(context: Context) {
        val pkg = context.packageName
        val uid = context.applicationInfo.uid

        // On Android 16+, if basic notifications are already on but Live Updates promotion is off,
        // jump directly to the official Live Updates promotion toggle screen when supported.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            areBasicNotificationsEnabled(context) &&
            !canPostPromotedNotifications(context)
        ) {
            val promoIntent = Intent(ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(promoIntent) }.isSuccess) return
        }

        val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            putExtra("app_package", pkg)
            putExtra("app_uid", uid)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(notifIntent) }.isSuccess) return

        val appDetails = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$pkg"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(appDetails) }
    }
}
