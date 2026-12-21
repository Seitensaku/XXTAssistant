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

/**
 * Unified version check helper for the main Android app, the Exam Plugin, and all 3 CLI plugins.
 * Fetches metadata from Cloudflare Pages `/download/files/versions.json` and emits toasts
 * directly into the Web bottom toast bar.
 */
object AppUpdateChecker {

    const val VERSIONS_JSON_URL = "https://xxt.reistone.top/download/files/versions.json"
    const val MAIN_APP_APK_NAME = "XxtAssistant-Android.apk"
    const val MAIN_APP_DOWNLOAD_URL = "https://xxt.reistone.top/download/files/XxtAssistant-Android.apk"

    private const val TIMESTAMP_TOLERANCE_MS = 120_000L

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _mainAppState = MutableStateFlow(MainAppUpdateState())
    val mainAppState: StateFlow<MainAppUpdateState> = _mainAppState.asStateFlow()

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

    suspend fun checkAssetUpdate(
        assetFileName: String,
        localVersion: String,
        localLastUpdateTimeMs: Long,
        fallbackUrl: String,
    ): AssetUpdateCheckResult = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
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
                return@withContext AssetUpdateCheckResult(
                    ok = false,
                    downloadUrl = fallbackUrl,
                    error = "HTTP $code",
                )
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(body)
            val files = root.optJSONObject("files")
            val entry = files?.optJSONObject(assetFileName)
                ?: return@withContext AssetUpdateCheckResult(
                    ok = true,
                    updateAvailable = false,
                    latestVersion = root.optString("latest_version", ""),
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
            AssetUpdateCheckResult(
                ok = true,
                updateAvailable = newer,
                latestVersion = entryVersion,
                downloadUrl = entryUrl,
            )
        } catch (err: Throwable) {
            AssetUpdateCheckResult(
                ok = false,
                downloadUrl = fallbackUrl,
                error = err.message ?: err.javaClass.simpleName,
            )
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    fun getMainAppStateJson(): String {
        val st = _mainAppState.value
        return JSONObject().apply {
            put("checking", st.checking)
            put("updateAvailable", st.updateAvailable)
            put("latestVersion", st.latestVersion)
            put("currentVersion", BuildConfig.VERSION_NAME)
            put("downloadUrl", st.downloadUrl)
        }.toString()
    }

    fun checkMainAppUpdate(context: Context) {
        if (_mainAppState.value.checking) return
        val appCtx = context.applicationContext
        _mainAppState.value = _mainAppState.value.copy(checking = true)
        ioScope.launch {
            val pkgInfo = runCatching {
                appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
            }.getOrNull()
            val res = checkAssetUpdate(
                assetFileName = MAIN_APP_APK_NAME,
                localVersion = BuildConfig.VERSION_NAME,
                localLastUpdateTimeMs = pkgInfo?.lastUpdateTime ?: 0L,
                fallbackUrl = MAIN_APP_DOWNLOAD_URL,
            )
            when {
                !res.ok -> {
                    _mainAppState.value = _mainAppState.value.copy(
                        checking = false,
                        updateAvailable = false,
                    )
                    emitWebToast("检查更新失败，请稍后重试")
                }

                res.updateAvailable -> {
                    _mainAppState.value = MainAppUpdateState(
                        checking = false,
                        updateAvailable = true,
                        latestVersion = res.latestVersion,
                        downloadUrl = res.downloadUrl.ifBlank { MAIN_APP_DOWNLOAD_URL },
                    )
                    emitWebToast("检测到更新，请点击立即更新")
                }

                else -> {
                    _mainAppState.value = _mainAppState.value.copy(
                        checking = false,
                        updateAvailable = false,
                        latestVersion = res.latestVersion,
                    )
                    emitWebToast("当前已是最新版本")
                }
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
}
