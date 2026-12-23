package com.xxtcracked.neo.runtime

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate

data class AssetUpdateCheckResult(
    val ok: Boolean,
    val updateAvailable: Boolean = false,
    val latestVersion: String = "",
    val downloadUrl: String = "",
    val error: String = "",
)

data class MainAppUpdateState(
    val checking: Boolean = false,
    val updateAvailable: Boolean = false,
    val latestVersion: String = "",
    val downloadUrl: String = AppUpdateChecker.MAIN_APP_DOWNLOAD_URL,
)

data class UpdateSummaryItem(
    val id: String,
    val displayName: String,
    val currentVersion: String,
    val latestVersion: String,
    val downloadUrl: String,
    val signatureToken: String,
)

data class UpdateDialogState(
    val visible: Boolean = false,
    val items: List<UpdateSummaryItem> = emptyList(),
    val batchFingerprint: String = "",
    val latestVersion: String = "",
    val latestSummary: String = "",
)

/**
 * Unified version check helper for the main Android app, the Exam Plugin, and all 3 CLI plugins.
 * Supports:
 * - Daily first-launch silent check across main app + all installed plugins
 * - Unified update summary dialog with per-item "立即更新" button
 * - "忽略本次更新" (per version batch fingerprint) and "暂时忽略本次更新" (current day only)
 * - Preserves individual plugin card "检查更新 -> 立即更新" flow via [checkAssetUpdate].
 */
object AppUpdateChecker {

    const val VERSIONS_JSON_URL = "https://xxt.reistone.top/download/files/versions.json"
    const val MAIN_APP_APK_NAME = "XxtAssistant-Android.apk"
    const val MAIN_APP_DOWNLOAD_URL = "https://xxt.reistone.top/download/files/XxtAssistant-Android.apk"

    private const val PREFS_NAME = "app_update_prompt_prefs"
    private const val KEY_LAST_AUTO_CHECK_DATE = "last_auto_check_date"
    private const val KEY_IGNORED_FINGERPRINT = "ignored_version_fingerprint"
    private const val KEY_TEMP_IGNORED_DATE = "temp_ignored_date"

    private const val TIMESTAMP_TOLERANCE_MS = 120_000L

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _mainAppState = MutableStateFlow(MainAppUpdateState())
    val mainAppState: StateFlow<MainAppUpdateState> = _mainAppState.asStateFlow()

    private val _updateDialogState = MutableStateFlow(UpdateDialogState())
    val updateDialogState: StateFlow<UpdateDialogState> = _updateDialogState.asStateFlow()

    private val _webToastEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val webToastEvents: SharedFlow<String> = _webToastEvents.asSharedFlow()

    fun emitWebToast(message: String) {
        if (message.isNotBlank()) {
            _webToastEvents.tryEmit(message)
        }
    }

    internal fun compareSemver(remote: String, local: String): Int {
        val rParts = parseVersionParts(remote)
        val lParts = parseVersionParts(local)
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val rv = rParts.getOrElse(i) { 0 }
            val lv = lParts.getOrElse(i) { 0 }
            if (rv != lv) return rv.compareTo(lv)
        }
        return 0
    }

    private fun parseVersionParts(raw: String): List<Int> {
        val clean = raw.trim().removePrefix("v").removePrefix("V")
        if (clean.isBlank()) return listOf(0)
        return clean.split(".").map { seg ->
            val digits = seg.takeWhile { it.isDigit() }
            digits.toIntOrNull() ?: 0
        }
    }

    internal fun parseIso8601UtcMillis(iso: String): Long {
        val clean = iso.trim()
        if (clean.isBlank()) return 0L
        return runCatching { Instant.parse(clean).toEpochMilli() }.getOrDefault(0L)
    }

    internal fun isRemoteAssetNewer(
        remoteVersion: String,
        remoteUpdatedAtIso: String,
        localVersion: String,
        localLastUpdateTimeMs: Long,
    ): Boolean {
        val remoteClean = remoteVersion.trim().removePrefix("v").removePrefix("V")
        val localClean = localVersion.trim().removePrefix("v").removePrefix("V")
        if (localClean == "1.0.0" || localClean.isBlank()) {
            val remoteMs = parseIso8601UtcMillis(remoteUpdatedAtIso)
            if (remoteMs > 0L && localLastUpdateTimeMs > 0L) {
                return remoteMs > localLastUpdateTimeMs + TIMESTAMP_TOLERANCE_MS
            }
            return compareSemver(remoteClean, localClean) > 0
        }
        return compareSemver(remoteClean, localClean) > 0
    }

    internal fun buildBatchFingerprint(items: List<UpdateSummaryItem>): String =
        items.sortedBy { it.id }.joinToString("|") { it.signatureToken }

    internal fun shouldSuppressAutoPrompt(
        today: String,
        batchFingerprint: String,
        ignoredFingerprint: String,
        tempIgnoredDate: String,
    ): Boolean {
        if (today.isNotBlank() && tempIgnoredDate == today) return true
        if (batchFingerprint.isNotBlank() && batchFingerprint == ignoredFingerprint) return true
        return false
    }

    private fun fetchVersionsRoot(): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(VERSIONS_JSON_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "XxtAssistant-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                null
            } else {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                JSONObject(body)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun evaluateEntry(
        files: JSONObject?,
        assetFileName: String,
        localVersion: String,
        localLastUpdateTimeMs: Long,
        fallbackUrl: String,
        rootLatestVersion: String,
    ): AssetUpdateCheckResult {
        val entry = files?.optJSONObject(assetFileName)
            ?: return AssetUpdateCheckResult(
                ok = true,
                updateAvailable = false,
                latestVersion = rootLatestVersion,
                downloadUrl = fallbackUrl,
            )
        val entryVersion = entry.optString("version", "").ifBlank {
            entry.optString("tag", "").removePrefix("v").removePrefix("V")
        }
        val entryUpdatedAt = entry.optString("updated_at", "")
        val entryUrl = entry.optString("url", "").trim().ifBlank { fallbackUrl }
        val newer = isRemoteAssetNewer(
            remoteVersion = entryVersion,
            remoteUpdatedAtIso = entryUpdatedAt,
            localVersion = localVersion,
            localLastUpdateTimeMs = localLastUpdateTimeMs,
        )
        return AssetUpdateCheckResult(
            ok = true,
            updateAvailable = newer,
            latestVersion = entryVersion,
            downloadUrl = entryUrl,
        )
    }

    suspend fun checkAssetUpdate(
        assetFileName: String,
        localVersion: String,
        localLastUpdateTimeMs: Long,
        fallbackUrl: String,
    ): AssetUpdateCheckResult = withContext(Dispatchers.IO) {
        val root = fetchVersionsRoot()
            ?: return@withContext AssetUpdateCheckResult(
                ok = false,
                downloadUrl = fallbackUrl,
                error = "network_error",
            )
        evaluateEntry(
            files = root.optJSONObject("files"),
            assetFileName = assetFileName,
            localVersion = localVersion,
            localLastUpdateTimeMs = localLastUpdateTimeMs,
            fallbackUrl = fallbackUrl,
            rootLatestVersion = root.optString("latest_version", ""),
        )
    }

    fun getMainAppStateJson(): String {
        val st = _mainAppState.value
        return JSONObject().apply {
            put("checking", st.checking)
            put("updateAvailable", false)
            put("latestVersion", st.latestVersion)
            put("currentVersion", BuildConfig.VERSION_NAME)
            put("downloadUrl", st.downloadUrl)
        }.toString()
    }

    fun checkAllInstalledUpdates(context: Context, isAutoDaily: Boolean) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val today = LocalDate.now().toString()

        if (isAutoDaily) {
            if (prefs.getString(KEY_LAST_AUTO_CHECK_DATE, "") == today) return
            if (prefs.getString(KEY_TEMP_IGNORED_DATE, "") == today) {
                prefs.edit().putString(KEY_LAST_AUTO_CHECK_DATE, today).apply()
                return
            }
        } else {
            if (_mainAppState.value.checking) return
            _mainAppState.value = _mainAppState.value.copy(checking = true, updateAvailable = false)
        }

        ioScope.launch {
            val root = fetchVersionsRoot()
            if (root == null) {
                if (!isAutoDaily) {
                    _mainAppState.value = _mainAppState.value.copy(
                        checking = false,
                        updateAvailable = false,
                    )
                    emitWebToast("检查更新失败，请稍后重试")
                }
                return@launch
            }

            val files = root.optJSONObject("files")
            val rootLatest = root.optString("latest_version", "")
            val rootLatestSummary = root.optString("latest_summary", "").trim()
            val pm = appCtx.packageManager
            val pending = mutableListOf<UpdateSummaryItem>()

            // 1. Main app
            val mainPkg = runCatching { pm.getPackageInfo(appCtx.packageName, 0) }.getOrNull()
            val mainRes = evaluateEntry(
                files = files,
                assetFileName = MAIN_APP_APK_NAME,
                localVersion = BuildConfig.VERSION_NAME,
                localLastUpdateTimeMs = mainPkg?.lastUpdateTime ?: 0L,
                fallbackUrl = MAIN_APP_DOWNLOAD_URL,
                rootLatestVersion = rootLatest,
            )
            if (mainRes.updateAvailable) {
                pending.add(
                    UpdateSummaryItem(
                        id = "main",
                        displayName = "XXT助手 主程序",
                        currentVersion = BuildConfig.VERSION_NAME,
                        latestVersion = mainRes.latestVersion,
                        downloadUrl = mainRes.downloadUrl.ifBlank { MAIN_APP_DOWNLOAD_URL },
                        signatureToken = "main:${mainRes.latestVersion}",
                    ),
                )
            }

            // 2. Exam plugin (only if installed)
            val examPkg = runCatching { pm.getPackageInfo(ExamPluginLauncher.PLUGIN_PACKAGE, 0) }.getOrNull()
            if (examPkg != null) {
                val examLocalVer = examPkg.versionName.orEmpty()
                val examRes = evaluateEntry(
                    files = files,
                    assetFileName = "XxtAssistant-Plugin-exam.apk",
                    localVersion = examLocalVer,
                    localLastUpdateTimeMs = examPkg.lastUpdateTime,
                    fallbackUrl = ExamPluginLauncher.resolveDownloadUrl(),
                    rootLatestVersion = rootLatest,
                )
                if (examRes.updateAvailable) {
                    pending.add(
                        UpdateSummaryItem(
                            id = "exam",
                            displayName = "XXT考试助手插件",
                            currentVersion = examLocalVer,
                            latestVersion = examRes.latestVersion,
                            downloadUrl = examRes.downloadUrl.ifBlank { ExamPluginLauncher.resolveDownloadUrl() },
                            signatureToken = "exam:${examRes.latestVersion}",
                        ),
                    )
                }
            }

            // 3. CLI plugins (only if installed)
            for (spec in CliPluginManager.specs.values) {
                val cliPkg = runCatching { pm.getPackageInfo(spec.packageName, 0) }.getOrNull() ?: continue
                val cliLocalVer = cliPkg.versionName.orEmpty()
                val cliRes = evaluateEntry(
                    files = files,
                    assetFileName = spec.apkFileName,
                    localVersion = cliLocalVer,
                    localLastUpdateTimeMs = cliPkg.lastUpdateTime,
                    fallbackUrl = CliPluginManager.getSavedUrlForTarget(appCtx, spec.target),
                    rootLatestVersion = rootLatest,
                )
                if (cliRes.updateAvailable) {
                    pending.add(
                        UpdateSummaryItem(
                            id = spec.target,
                            displayName = "${spec.displayName} 插件",
                            currentVersion = cliLocalVer,
                            latestVersion = cliRes.latestVersion,
                            downloadUrl = cliRes.downloadUrl.ifBlank {
                                CliPluginManager.getSavedUrlForTarget(appCtx, spec.target)
                            },
                            signatureToken = "${spec.target}:${cliRes.latestVersion}",
                        ),
                    )
                }
            }

            if (isAutoDaily) {
                prefs.edit().putString(KEY_LAST_AUTO_CHECK_DATE, today).apply()
            }
            _mainAppState.value = _mainAppState.value.copy(
                checking = false,
                updateAvailable = false,
                latestVersion = rootLatest,
            )

            if (pending.isEmpty()) {
                if (!isAutoDaily) {
                    emitWebToast("当前已是最新版本")
                }
                return@launch
            }

            val fp = buildBatchFingerprint(pending)
            val ignoredFp = prefs.getString(KEY_IGNORED_FINGERPRINT, "").orEmpty()
            val tempDate = prefs.getString(KEY_TEMP_IGNORED_DATE, "").orEmpty()
            if (!isAutoDaily || !shouldSuppressAutoPrompt(today, fp, ignoredFp, tempDate)) {
                _updateDialogState.value = UpdateDialogState(
                    visible = true,
                    items = pending,
                    batchFingerprint = fp,
                    latestVersion = rootLatest,
                    latestSummary = rootLatestSummary,
                )
            }
        }
    }

    fun checkMainAppUpdate(context: Context) {
        checkAllInstalledUpdates(context, isAutoDaily = false)
    }

    fun openUpdateItemDownload(context: Context, item: UpdateSummaryItem) {
        val appCtx = context.applicationContext
        val url = item.downloadUrl.trim().ifBlank { MAIN_APP_DOWNLOAD_URL }
        mainHandler.post {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(intent)
                emitWebToast("已在浏览器打开 ${item.displayName} 下载页，下载完成后请点击安装")
            }.onFailure { err ->
                emitWebToast("无法打开系统浏览器：${err.message}")
            }
        }
    }

    fun openMainAppDownload(context: Context) {
        val appCtx = context.applicationContext
        val url = _mainAppState.value.downloadUrl.trim().ifBlank { MAIN_APP_DOWNLOAD_URL }
        mainHandler.post {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(intent)
                emitWebToast("已在浏览器打开 XXT助手 下载页，下载完成后请点击安装")
            }.onFailure { err ->
                emitWebToast("无法打开系统浏览器：${err.message}")
            }
        }
    }

    fun ignoreCurrentUpdateVersion(context: Context) {
        val fp = _updateDialogState.value.batchFingerprint
        if (fp.isNotBlank()) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_IGNORED_FINGERPRINT, fp)
                .apply()
        }
        _updateDialogState.value = _updateDialogState.value.copy(visible = false)
    }

    fun temporarilyIgnoreToday(context: Context) {
        val today = LocalDate.now().toString()
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TEMP_IGNORED_DATE, today)
            .apply()
        _updateDialogState.value = _updateDialogState.value.copy(visible = false)
    }

    fun dismissUpdateDialog() {
        _updateDialogState.value = _updateDialogState.value.copy(visible = false)
    }
}
