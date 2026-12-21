package com.xxtcracked.neo.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.xxtcracked.neo.BuildConfig
import com.xxtcracked.neo.service.StudyLiveUpdateService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

data class ExamPluginStatus(
    val installed: Boolean = false,
    val versionName: String = "",
    val versionCode: Long = 0L,
)

/**
 * Checks install status of the standalone Exam Plugin (`com.XxtAssistant.mobile.plugin.exam`),
 * opens its GitHub Releases download page in the system browser (zero in-app installer permission),
 * launches its setup wizard (`ExamSetupActivity`) or quick-launch activity (`ExamQuickLaunchActivity`),
 * and triggers system uninstallation.
 */
object ExamPluginLauncher {
    const val PLUGIN_PACKAGE = "com.XxtAssistant.mobile.plugin.exam"
    const val SETUP_ACTIVITY_CLASS = "com.xxtcracked.mobile.plugin.exam.ExamSetupActivity"
    const val QUICK_LAUNCH_ACTIVITY_CLASS = "com.xxtcracked.mobile.plugin.exam.ExamQuickLaunchActivity"
    private const val BUNDLED_APK_FILE_NAME = "XxtAssistant-Plugin-exam.apk"

    // 固定指向自有域名 Cloudflare Pages 反代直链（自动同步 GitHub Releases 最新版）
    const val DEFAULT_EXAM_PLUGIN_URL = "https://xxt.reistone.top/download/files/XxtAssistant-Plugin-exam.apk"

    private val mainHandler = Handler(Looper.getMainLooper())

    private val _status = MutableStateFlow(ExamPluginStatus())
    val status: StateFlow<ExamPluginStatus> = _status.asStateFlow()

    fun refresh(context: Context): ExamPluginStatus {
        val appCtx = context.applicationContext
        val pkgInfo = runCatching {
            appCtx.packageManager.getPackageInfo(PLUGIN_PACKAGE, 0)
        }.getOrNull()
        val next = if (pkgInfo != null) {
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
            ExamPluginStatus(
                installed = true,
                versionName = pkgInfo.versionName.orEmpty(),
                versionCode = code,
            )
        } else {
            ExamPluginStatus(installed = false)
        }
        _status.value = next
        return next
    }

    fun getStatusJson(context: Context): String {
        val st = refresh(context)
        return JSONObject().apply {
            put("installed", st.installed)
            put("versionName", st.versionName)
            put("versionCode", st.versionCode)
        }.toString()
    }

    fun isInstalled(context: Context): Boolean = refresh(context).installed

    fun resolveDownloadUrl(): String {
        val direct = DEFAULT_EXAM_PLUGIN_URL.trim()
        if (direct.isNotBlank()) return direct
        val base = CliPluginManager.DEFAULT_PLUGIN_RELEASE_BASE_URL.trim().trimEnd('/')
        if (base.isNotBlank()) return "$base/$BUNDLED_APK_FILE_NAME"
        val buildBase = BuildConfig.PLUGIN_BASE_URL.trim().trimEnd('/')
        if (buildBase.isNotBlank()) return "$buildBase/$BUNDLED_APK_FILE_NAME"
        return ""
    }

    fun installBundledExamPlugin(context: Context) {
        val appCtx = context.applicationContext
        val url = resolveDownloadUrl()
        mainHandler.post {
            if (url.startsWith("http://", ignoreCase = true) ||
                url.startsWith("https://", ignoreCase = true)
            ) {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appCtx.startActivity(intent)
                    Toast.makeText(
                        appCtx,
                        "已在浏览器打开 XXT考试助手 下载页，下载完成后请点击安装",
                        Toast.LENGTH_LONG,
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        appCtx,
                        "无法打开系统浏览器：${err.message}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } else {
                Toast.makeText(
                    appCtx,
                    "尚未配置 XXT考试助手 GitHub 下载地址，请在配置 GitHub 仓库后使用",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    fun launchSetup(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (!isInstalled(appCtx)) {
            return false
        }
        runCatching {
            PythonBackendManager.ensureStarted(appCtx)
            StudyLiveUpdateService.postUpdate(appCtx)
        }
        return runCatching {
            val intent = Intent().apply {
                component = ComponentName(PLUGIN_PACKAGE, SETUP_ACTIVITY_CLASS)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appCtx.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun launchPluginConfig(context: Context): Boolean = launchSetup(context)

    fun launchQuickExamHelper(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (!isInstalled(appCtx)) {
            installBundledExamPlugin(appCtx)
            return false
        }
        runCatching {
            PythonBackendManager.ensureStarted(appCtx)
            StudyLiveUpdateService.postUpdate(appCtx)
        }
        val launchedQuick = runCatching {
            val intent = Intent().apply {
                component = ComponentName(PLUGIN_PACKAGE, QUICK_LAUNCH_ACTIVITY_CLASS)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appCtx.startActivity(intent)
            true
        }.getOrDefault(false)
        return if (launchedQuick) true else launchSetup(appCtx)
    }

    fun uninstall(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (!isInstalled(appCtx)) {
            return false
        }
        return runCatching {
            val intent = Intent(
                Intent.ACTION_DELETE,
                Uri.parse("package:$PLUGIN_PACKAGE"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appCtx.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
