package com.xxtcracked.neo.runtime

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.xxtcracked.neo.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

data class CliPluginSpec(
    val target: String,
    val displayName: String,
    val packageName: String,
    val apkFileName: String,
    val primaryBinary: String,
)

data class CliPluginUiState(
    val target: String,
    val installed: Boolean = false,
    val bundled: Boolean = false,
    val versionName: String = "",
    val versionCode: Long = 0L,
    val downloading: Boolean = false,
    val checkingUpdate: Boolean = false,
    val updateAvailable: Boolean = false,
    val latestVersion: String = "",
    val downloadUrl: String = "",
    val percent: Int = 0,
    val message: String = "",
)

/**
 * Manages standalone headless Android CLI plugin APKs (agy / claude / codex).
 *
 * Pure mode (Option B): the main app holds zero nested APKs, zero local APK signers,
 * and zero REQUEST_INSTALL_PACKAGES permission. Clicking download/install opens the
 * configured GitHub Releases URL in the system browser so the user installs cleanly.
 */
object CliPluginManager {

    private const val PREFS_NAME = "cli_plugin_prefs"
    private const val KEY_BASE_URL = "plugin_base_url"

    // 固定指向自有域名 Cloudflare Pages 反代直链（自动同步 GitHub Releases 最新版）
    const val DEFAULT_PLUGIN_RELEASE_BASE_URL = "https://xxt.reistone.top/download/files"
    val DEFAULT_PLUGIN_URLS: Map<String, String> = mapOf(
        "agy" to "",
        "claude" to "",
        "codex" to "",
    )

    val specs: Map<String, CliPluginSpec> = linkedMapOf(
        "agy" to CliPluginSpec(
            target = "agy",
            displayName = "Antigravity (Gemini)",
            packageName = "com.XxtAssistant.mobile.plugin.agy",
            apkFileName = "XxtAssistant-Plugin-agy.apk",
            primaryBinary = "libagy_va39.so",
        ),
        "claude" to CliPluginSpec(
            target = "claude",
            displayName = "Claude Code (Claude)",
            packageName = "com.XxtAssistant.mobile.plugin.claude",
            apkFileName = "XxtAssistant-Plugin-claude.apk",
            primaryBinary = "libclaude.so",
        ),
        "codex" to CliPluginSpec(
            target = "codex",
            displayName = "Codex (ChatGPT)",
            packageName = "com.XxtAssistant.mobile.plugin.codex",
            apkFileName = "XxtAssistant-Plugin-codex.apk",
            primaryBinary = "libcodex.so",
        ),
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _states = MutableStateFlow<Map<String, CliPluginUiState>>(
        specs.keys.associateWith { CliPluginUiState(target = it) },
    )
    val states: StateFlow<Map<String, CliPluginUiState>> = _states.asStateFlow()

    private val _installDialogTarget = MutableStateFlow<String?>(null)
    val installDialogTarget: StateFlow<String?> = _installDialogTarget.asStateFlow()

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    fun dismissInstallDialog() {
        _installDialogTarget.value = null
    }

    fun openInstallDialog(target: String) {
        val key = target.trim().lowercase()
        if (specs.containsKey(key)) {
            _installDialogTarget.value = key
        }
    }

    fun getSavedUrlForTarget(context: Context, target: String): String {
        val key = target.trim().lowercase()
        val spec = specs[key] ?: return ""
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val perTarget = prefs.getString("url_$key", "")?.trim().orEmpty()
        if (perTarget.isNotBlank()) return perTarget
        val savedBase = prefs.getString(KEY_BASE_URL, "")?.trim()?.trimEnd('/').orEmpty()
        if (savedBase.isNotBlank()) return "$savedBase/${spec.apkFileName}"
        val defaultDirect = DEFAULT_PLUGIN_URLS[key]?.trim().orEmpty()
        if (defaultDirect.isNotBlank()) return defaultDirect
        val defaultBase = DEFAULT_PLUGIN_RELEASE_BASE_URL.trim().trimEnd('/')
        if (defaultBase.isNotBlank()) return "$defaultBase/${spec.apkFileName}"
        val buildBase = BuildConfig.PLUGIN_BASE_URL.trim().trimEnd('/')
        if (buildBase.isNotBlank()) return "$buildBase/${spec.apkFileName}"
        return ""
    }

    fun saveCustomUrl(context: Context, target: String, rawUrl: String) {
        val key = target.trim().lowercase()
        val clean = rawUrl.trim()
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (clean.endsWith(".apk", ignoreCase = true) || clean.contains(".apk?", ignoreCase = true)) {
                putString("url_$key", clean)
            } else {
                putString(KEY_BASE_URL, clean.trimEnd('/'))
                remove("url_$key")
            }
            apply()
        }
    }

    fun getPluginNativeLibDir(context: Context, target: String): String {
        val spec = specs[target.trim().lowercase()] ?: return ""
        return runCatching {
            val info = context.applicationContext.packageManager.getApplicationInfo(spec.packageName, 0)
            info.nativeLibraryDir.orEmpty()
        }.getOrDefault("")
    }

    fun getPluginAssetText(context: Context, target: String, assetName: String): String {
        val spec = specs[target.trim().lowercase()] ?: return ""
        return runCatching {
            val pkgCtx = context.applicationContext.createPackageContext(spec.packageName, 0)
            pkgCtx.assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    fun isPluginInstalled(context: Context, target: String): Boolean {
        val spec = specs[target.trim().lowercase()] ?: return false
        return runCatching {
            context.applicationContext.packageManager.getPackageInfo(spec.packageName, 0)
            true
        }.getOrDefault(false)
    }

    fun isBundledInMainApp(context: Context, target: String): Boolean {
        val spec = specs[target.trim().lowercase()] ?: return false
        val mainLibDir = context.applicationContext.applicationInfo.nativeLibraryDir ?: return false
        return File(mainLibDir, spec.primaryBinary).isFile
    }

    fun refreshAll(context: Context): Map<String, CliPluginUiState> {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val current = _states.value
        val updated = LinkedHashMap<String, CliPluginUiState>(specs.size)
        for ((key, spec) in specs) {
            val prev = current[key] ?: CliPluginUiState(target = key)
            val pkgInfo = runCatching { pm.getPackageInfo(spec.packageName, 0) }.getOrNull()
            val installed = pkgInfo != null
            val bundled = isBundledInMainApp(appCtx, key)
            val ver = pkgInfo?.versionName.orEmpty()
            val verCode = if (pkgInfo != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
            } else {
                0L
            }
            val upgraded = installed && prev.versionCode > 0L && verCode > prev.versionCode
            updated[key] = prev.copy(
                installed = installed,
                bundled = bundled,
                versionName = ver,
                versionCode = verCode,
                downloading = false,
                checkingUpdate = false,
                updateAvailable = if (!installed || upgraded) false else prev.updateAvailable,
                downloadUrl = if (!installed || upgraded) "" else prev.downloadUrl,
                message = when {
                    !installed && bundled -> "已内置在主包"
                    !installed -> ""
                    upgraded -> "插件已更新至最新版本"
                    else -> "插件已安装"
                },
            )
        }
        _states.value = updated
        return updated
    }

    fun getAllStatusesJson(context: Context): String {
        val map = refreshAll(context)
        val root = JSONObject()
        for ((key, st) in map) {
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

    fun checkForPluginUpdate(context: Context, target: String) {
        val key = target.trim().lowercase()
        val spec = specs[key] ?: return
        val appCtx = context.applicationContext
        val prev = _states.value[key] ?: return
        if (prev.checkingUpdate) return
        val updated = LinkedHashMap(_states.value)
        updated[key] = prev.copy(checkingUpdate = true)
        _states.value = updated

        ioScope.launch {
            val pkgInfo = runCatching {
                appCtx.packageManager.getPackageInfo(spec.packageName, 0)
            }.getOrNull()
            val res = AppUpdateChecker.checkAssetUpdate(
                assetFileName = spec.apkFileName,
                localVersion = pkgInfo?.versionName.orEmpty(),
                localLastUpdateTimeMs = pkgInfo?.lastUpdateTime ?: 0L,
                fallbackUrl = getSavedUrlForTarget(appCtx, key),
            )
            val nextMap = LinkedHashMap(_states.value)
            val cur = nextMap[key] ?: CliPluginUiState(target = key)
            when {
                !res.ok -> {
                    nextMap[key] = cur.copy(
                        checkingUpdate = false,
                        updateAvailable = false,
                    )
                    _states.value = nextMap
                    AppUpdateChecker.emitWebToast("检查更新失败，请稍后重试")
                }

                res.updateAvailable -> {
                    nextMap[key] = cur.copy(
                        checkingUpdate = false,
                        updateAvailable = true,
                        latestVersion = res.latestVersion,
                        downloadUrl = res.downloadUrl,
                    )
                    _states.value = nextMap
                    AppUpdateChecker.emitWebToast("检测到更新，请点击立即更新")
                }

                else -> {
                    nextMap[key] = cur.copy(
                        checkingUpdate = false,
                        updateAvailable = false,
                        latestVersion = res.latestVersion,
                    )
                    _states.value = nextMap
                    AppUpdateChecker.emitWebToast("当前已是最新版本")
                }
            }
        }
    }

    fun requestDownloadOrInstall(context: Context, target: String) {
        val key = target.trim().lowercase()
        val spec = specs[key] ?: return
        val resolvedUrl = _states.value[key]?.downloadUrl?.trim()?.takeIf { it.isNotBlank() }
            ?: getSavedUrlForTarget(context, key)
        if (resolvedUrl.startsWith("http://", ignoreCase = true) ||
            resolvedUrl.startsWith("https://", ignoreCase = true)
        ) {
            enqueueInAppDownload(context, key, resolvedUrl)
        } else {
            _toastEvents.tryEmit("尚未配置 ${spec.displayName} 插件 GitHub 下载地址")
            openInstallDialog(key)
        }
    }

    fun enqueueInAppDownload(context: Context, target: String, urlStr: String) {
        val key = target.trim().lowercase()
        val spec = specs[key] ?: return
        val appCtx = context.applicationContext
        val cleanUrl = urlStr.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            _toastEvents.tryEmit("插件下载地址无效：$cleanUrl")
            return
        }
        val st = _states.value[key]
        val latestVer = st?.latestVersion?.trim()?.ifBlank { "latest" } ?: "latest"
        AppUpdateDownloadManager.enqueueDownload(
            appCtx,
            UpdateSummaryItem(
                id = key,
                displayName = "${spec.displayName} 插件",
                currentVersion = st?.versionName.orEmpty(),
                latestVersion = latestVer,
                downloadUrl = cleanUrl,
                signatureToken = "$key:$latestVer",
            ),
        )
        AppUpdateChecker.emitWebToast("开始下载 ${spec.displayName} 插件，可在设置页底部查看进度")
    }

    fun openDownloadInBrowser(context: Context, target: String, urlStr: String) {
        val key = target.trim().lowercase()
        val spec = specs[key] ?: return
        val appCtx = context.applicationContext
        val cleanUrl = urlStr.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            _toastEvents.tryEmit("插件下载地址无效：$cleanUrl")
            return
        }
        mainHandler.post {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(intent)
                _toastEvents.tryEmit("已在浏览器打开 ${spec.displayName} 插件下载页，下载完成后请点击安装")
            }.onFailure { err ->
                _toastEvents.tryEmit("无法打开系统浏览器：${err.message}")
            }
        }
    }

    fun uninstallPlugin(context: Context, target: String) {
        val key = target.trim().lowercase()
        val spec = specs[key] ?: return
        val appCtx = context.applicationContext
        if (!isPluginInstalled(appCtx, key)) {
            if (isBundledInMainApp(appCtx, key)) {
                _toastEvents.tryEmit("${spec.displayName} 已内置在主包中，无法单独卸载")
            } else {
                _toastEvents.tryEmit("尚未安装 ${spec.displayName} 插件")
            }
            return
        }
        mainHandler.post {
            runCatching {
                val uninstallIntent = Intent(
                    Intent.ACTION_DELETE,
                    Uri.parse("package:${spec.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(uninstallIntent)
            }.onFailure { err ->
                _toastEvents.tryEmit("无法打开系统卸载界面：${err.message}")
            }
        }
    }
}
