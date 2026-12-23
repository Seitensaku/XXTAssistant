package com.xxtcracked.neo.runtime

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.xxtcracked.neo.BuildConfig
import com.xxtcracked.neo.service.StudyLiveUpdateService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

enum class UpdateDownloadStatus {
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
}

data class UpdateDownloadRecord(
    val id: String,
    val displayName: String,
    val version: String,
    val url: String,
    val status: UpdateDownloadStatus,
    val progress: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val filePath: String = "",
    val error: String = "",
    val speedBytesPerSec: Long = 0L,
)

/**
 * In-app concurrent downloader for main-app and standalone plugin APKs.
 * Downloads into cacheDir/plugin_apks and launches the system package installer
 * (with Android 8+ "install unknown apps" permission guidance).
 */
object AppUpdateDownloadManager {

    private const val DOWNLOAD_DIR_NAME = "plugin_apks"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val PROGRESS_THROTTLE_MS = 250L
    private const val MAX_REDIRECTS = 6
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    private val lock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()
    private val activeConnections = mutableMapOf<String, HttpURLConnection>()
    private val pendingInstallPaths = mutableListOf<String>()

    private val _records = MutableStateFlow<List<UpdateDownloadRecord>>(emptyList())
    val records: StateFlow<List<UpdateDownloadRecord>> = _records.asStateFlow()

    @Volatile
    private var liveUpdatePushed = false

    fun recordsToJson(): String {
        val array = JSONArray()
        for (r in _records.value) {
            array.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("displayName", r.displayName)
                    put("version", r.version)
                    put("url", r.url)
                    put("status", r.status.name)
                    put("progress", r.progress)
                    put("downloadedBytes", r.downloadedBytes)
                    put("totalBytes", r.totalBytes)
                    put("filePath", r.filePath)
                    put("error", r.error)
                    put("speedBytesPerSec", r.speedBytesPerSec)
                },
            )
        }
        return array.toString()
    }

    fun cleanupIncompleteOnStartup(context: Context) {
        val appCtx = context.applicationContext
        ioScope.launch {
            cancelActiveTransfers(appCtx)
            synchronized(lock) {
                _records.value = _records.value.filter { it.status == UpdateDownloadStatus.COMPLETED }
            }
            syncLiveUpdate(appCtx)
        }
    }

    fun cancelAllOnTaskRemoved(context: Context) {
        val appCtx = context.applicationContext
        cancelActiveTransfers(appCtx)
        synchronized(lock) {
            _records.value = _records.value.filter { it.status == UpdateDownloadStatus.COMPLETED }
        }
        syncLiveUpdate(appCtx)
    }

    fun enqueueDownload(context: Context, item: UpdateSummaryItem) {
        val appCtx = context.applicationContext
        val url = item.downloadUrl.trim().ifBlank { AppUpdateChecker.MAIN_APP_DOWNLOAD_URL }
        val normalizedItem = item.copy(downloadUrl = url)
        val record = UpdateDownloadRecord(
            id = normalizedItem.id,
            displayName = normalizedItem.displayName,
            version = normalizedItem.latestVersion,
            url = url,
            status = UpdateDownloadStatus.DOWNLOADING,
            progress = 0,
        )

        var jobToStart: Job? = null
        synchronized(lock) {
            val current = _records.value
            val existing = current.firstOrNull { it.id == normalizedItem.id }
            if (existing?.status == UpdateDownloadStatus.DOWNLOADING) return
            jobs[normalizedItem.id]?.cancel()

            _records.value = replaceOrAppend(current, record)
            val job = ioScope.launch(start = CoroutineStart.LAZY) {
                performDownload(appCtx, normalizedItem, record)
            }
            jobs[normalizedItem.id] = job
            jobToStart = job
        }
        syncLiveUpdate(appCtx)
        jobToStart?.start()
    }

    fun retryDownload(context: Context, id: String) {
        val appCtx = context.applicationContext
        val record = _records.value.firstOrNull { it.id == id } ?: return
        when (record.status) {
            UpdateDownloadStatus.DOWNLOADING -> return
            UpdateDownloadStatus.COMPLETED -> {
                installById(appCtx, id)
                return
            }
            UpdateDownloadStatus.PAUSED -> {
                resumeDownload(appCtx, id)
                return
            }
            UpdateDownloadStatus.FAILED -> Unit
        }
        enqueueDownload(
            appCtx,
            UpdateSummaryItem(
                id = record.id,
                displayName = record.displayName,
                currentVersion = "",
                latestVersion = record.version,
                downloadUrl = record.url,
                signatureToken = "",
            ),
        )
    }

    fun pauseDownload(context: Context, id: String) {
        val appCtx = context.applicationContext
        var jobToCancel: Job? = null
        var connectionToDisconnect: HttpURLConnection? = null
        synchronized(lock) {
            val current = _records.value
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return
            val record = current[index]
            if (record.status != UpdateDownloadStatus.DOWNLOADING) return
            val mutable = current.toMutableList()
            mutable[index] = record.copy(
                status = UpdateDownloadStatus.PAUSED,
                speedBytesPerSec = 0L,
                error = "",
            )
            _records.value = mutable
            jobToCancel = jobs[id]
            connectionToDisconnect = activeConnections[id]
        }
        jobToCancel?.cancel()
        runCatching { connectionToDisconnect?.disconnect() }
        syncLiveUpdate(appCtx)
    }

    fun resumeDownload(context: Context, id: String) {
        val appCtx = context.applicationContext
        var jobToStart: Job? = null
        synchronized(lock) {
            val current = _records.value
            val record = current.firstOrNull { it.id == id } ?: return
            if (record.status != UpdateDownloadStatus.PAUSED &&
                record.status != UpdateDownloadStatus.FAILED
            ) {
                return
            }
            val updated = record.copy(
                status = UpdateDownloadStatus.DOWNLOADING,
                error = "",
                speedBytesPerSec = 0L,
            )
            _records.value = replaceOrAppend(current, updated)
            val item = UpdateSummaryItem(
                id = updated.id,
                displayName = updated.displayName,
                currentVersion = "",
                latestVersion = updated.version,
                downloadUrl = updated.url,
                signatureToken = "",
            )
            jobs[id]?.cancel()
            val job = ioScope.launch(start = CoroutineStart.LAZY) {
                performDownload(appCtx, item, updated, resumeFromPart = true)
            }
            jobs[id] = job
            jobToStart = job
        }
        syncLiveUpdate(appCtx)
        jobToStart?.start()
    }

    fun deleteById(context: Context, id: String) {
        val appCtx = context.applicationContext
        val job: Job?
        val connection: HttpURLConnection?
        val record: UpdateDownloadRecord?
        synchronized(lock) {
            record = _records.value.firstOrNull { it.id == id }
            job = jobs.remove(id)
            connection = activeConnections.remove(id)
            _records.value = _records.value.filter { it.id != id }
        }
        job?.cancel()
        runCatching { connection?.disconnect() }
        if (record != null) {
            val (apkFile, partFile) = resolveDownloadFiles(appCtx, record.id, record.version)
            runCatching { if (partFile.exists()) partFile.delete() }
            runCatching { if (apkFile.exists()) apkFile.delete() }
            if (record.filePath.isNotBlank()) {
                runCatching { File(record.filePath).delete() }
            }
            synchronized(lock) {
                pendingInstallPaths.remove(record.filePath)
                pendingInstallPaths.remove(apkFile.absolutePath)
            }
        }
        syncLiveUpdate(appCtx)
    }

    fun installById(context: Context, id: String) {
        val appCtx = context.applicationContext
        val record = _records.value.firstOrNull { it.id == id } ?: return
        if (record.status != UpdateDownloadStatus.COMPLETED) return
        val apkFile = File(record.filePath)
        if (record.filePath.isBlank() || !apkFile.exists()) {
            updateRecord(id) {
                it.copy(
                    status = UpdateDownloadStatus.FAILED,
                    progress = 0,
                    error = "安装包已不存在",
                )
            }
            syncLiveUpdate(appCtx)
            AppUpdateChecker.emitWebToast("安装包已不存在，请点击重试重新下载")
            return
        }
        installApkOrRequestPermission(appCtx, apkFile, record.displayName)
    }

    fun installApkOrRequestPermission(context: Context, apkFile: File, displayName: String) {
        val appCtx = context.applicationContext
        if (!apkFile.exists()) {
            AppUpdateChecker.emitWebToast("安装包不存在：${displayName.ifBlank { apkFile.name }}")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            synchronized(lock) {
                if (!pendingInstallPaths.contains(apkFile.absolutePath)) {
                    pendingInstallPaths.add(apkFile.absolutePath)
                }
            }
            AppUpdateChecker.emitWebToast("请先开启「安装未知应用」权限，返回后将自动安装")
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.onFailure { err ->
                AppUpdateChecker.emitWebToast("无法打开安装权限设置：${err.message}")
            }
            return
        }
        synchronized(lock) {
            pendingInstallPaths.remove(apkFile.absolutePath)
        }
        launchSystemInstaller(appCtx, apkFile, displayName)
    }

    fun resumePendingInstallIfPermitted(context: Context) {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            return
        }
        val paths = synchronized(lock) {
            if (pendingInstallPaths.isEmpty()) return
            val copy = pendingInstallPaths.toList()
            pendingInstallPaths.clear()
            copy
        }
        for (path in paths) {
            val file = File(path)
            if (file.exists()) {
                launchSystemInstaller(appCtx, file, file.name)
            }
        }
    }

    private fun launchSystemInstaller(context: Context, apkFile: File, displayName: String) {
        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure { err ->
            AppUpdateChecker.emitWebToast("无法拉起系统安装器（${displayName}）：${err.message}")
        }
    }

    private suspend fun performDownload(
        appCtx: Context,
        item: UpdateSummaryItem,
        initialRecord: UpdateDownloadRecord,
        resumeFromPart: Boolean = false,
    ) {
        val currentJob = coroutineContext[Job]
        File(appCtx.cacheDir, DOWNLOAD_DIR_NAME).mkdirs()
        val (apkFile, partFile) = resolveDownloadFiles(appCtx, item.id, item.latestVersion)
        var connection: HttpURLConnection? = null

        fun shouldPreservePart(): Boolean = synchronized(lock) {
            val record = _records.value.firstOrNull { it.id == item.id }
            val jobInMap = jobs[item.id]
            val paused = record?.status == UpdateDownloadStatus.PAUSED
            val stale = jobInMap != null && currentJob != null && jobInMap !== currentJob
            paused || stale
        }

        try {
            if (!resumeFromPart) {
                runCatching { if (partFile.exists()) partFile.delete() }
            }
            val existingBytes = if (resumeFromPart && partFile.exists()) {
                partFile.length().coerceAtLeast(0L)
            } else {
                0L
            }
            val opened = openFollowingRedirects(initialRecord.url, item.id, existingBytes)
            connection = opened.connection
            val totalBytes = opened.totalBytes
            val appendMode = opened.resumed && existingBytes > 0L
            val startBytes = if (appendMode) existingBytes else 0L

            updateRecord(item.id) {
                it.copy(
                    downloadedBytes = startBytes,
                    totalBytes = totalBytes,
                    progress = computeProgress(startBytes, totalBytes),
                    speedBytesPerSec = 0L,
                    error = "",
                )
            }

            var downloadedBytes = startBytes
            var lastProgressAt = 0L
            var lastSpeedAt = System.currentTimeMillis()
            var bytesAtLastSpeed = startBytes
            var lastSpeedBytesPerSec = 0L
            connection.inputStream.use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (!currentCoroutineContext().isActive) throw CancellationException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        if (!currentCoroutineContext().isActive) throw CancellationException()
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        val now = System.currentTimeMillis()
                        if (now - lastProgressAt >= PROGRESS_THROTTLE_MS) {
                            if (!currentCoroutineContext().isActive) throw CancellationException()
                            lastProgressAt = now
                            val elapsed = now - lastSpeedAt
                            val delta = downloadedBytes - bytesAtLastSpeed
                            val speed = if (elapsed > 0L) {
                                ((delta * 1000L) / elapsed).coerceAtLeast(0L)
                            } else {
                                lastSpeedBytesPerSec
                            }
                            if (elapsed > 0L) {
                                lastSpeedAt = now
                                bytesAtLastSpeed = downloadedBytes
                                lastSpeedBytesPerSec = speed
                            }
                            val progress = computeProgress(downloadedBytes, totalBytes)
                            updateRecord(item.id) {
                                it.copy(
                                    downloadedBytes = downloadedBytes,
                                    totalBytes = totalBytes,
                                    progress = progress,
                                    speedBytesPerSec = if (it.status == UpdateDownloadStatus.PAUSED) {
                                        0L
                                    } else {
                                        speed
                                    },
                                )
                            }
                            syncLiveUpdate(appCtx)
                        }
                    }
                    output.flush()
                }
            }

            if (!currentCoroutineContext().isActive) throw CancellationException()
            runCatching { if (apkFile.exists()) apkFile.delete() }
            if (!partFile.renameTo(apkFile)) {
                partFile.copyTo(apkFile, overwrite = true)
                runCatching { partFile.delete() }
            }

            updateRecord(item.id) {
                it.copy(
                    status = UpdateDownloadStatus.COMPLETED,
                    progress = 100,
                    downloadedBytes = downloadedBytes,
                    totalBytes = if (totalBytes > 0L) totalBytes else downloadedBytes,
                    filePath = apkFile.absolutePath,
                    error = "",
                    speedBytesPerSec = 0L,
                )
            }
            syncLiveUpdate(appCtx)
            installApkOrRequestPermission(appCtx, apkFile, item.displayName)
        } catch (ce: CancellationException) {
            if (!shouldPreservePart()) {
                runCatching { if (partFile.exists()) partFile.delete() }
            }
            throw ce
        } catch (err: Throwable) {
            if (!currentCoroutineContext().isActive || shouldPreservePart()) {
                throw CancellationException()
            }
            runCatching { if (partFile.exists()) partFile.delete() }
            val message = shortError(err)
            updateRecord(item.id) {
                it.copy(
                    status = UpdateDownloadStatus.FAILED,
                    error = message,
                    speedBytesPerSec = 0L,
                )
            }
            syncLiveUpdate(appCtx)
        } finally {
            runCatching { connection?.disconnect() }
            synchronized(lock) {
                if (connection != null && activeConnections[item.id] === connection) {
                    activeConnections.remove(item.id)
                }
                if (currentJob != null && jobs[item.id] === currentJob) {
                    jobs.remove(item.id)
                }
            }
        }
    }

    private data class OpenedDownload(
        val connection: HttpURLConnection,
        val totalBytes: Long,
        val resumed: Boolean,
    )

    private fun openFollowingRedirects(
        initialUrl: String,
        id: String,
        rangeStart: Long = 0L,
    ): OpenedDownload {
        var currentUrl = initialUrl
        var redirectCount = 0
        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", "XxtAssistant-Android/${BuildConfig.VERSION_NAME}")
                if (rangeStart > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                }
            }
            synchronized(lock) {
                activeConnections[id] = conn
            }
            try {
                conn.connect()
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    runCatching { conn.disconnect() }
                    synchronized(lock) {
                        if (activeConnections[id] === conn) activeConnections.remove(id)
                    }
                    if (location.isNullOrBlank()) throw IOException("重定向地址为空")
                    redirectCount += 1
                    if (redirectCount > MAX_REDIRECTS) throw IOException("重定向次数过多")
                    currentUrl = if (
                        location.startsWith("http://", ignoreCase = true) ||
                        location.startsWith("https://", ignoreCase = true)
                    ) {
                        location
                    } else {
                        URL(URL(currentUrl), location).toString()
                    }
                    continue
                }
                if (code !in 200..299) {
                    throw IOException("HTTP $code")
                }
                val resumed = code == 206 && rangeStart > 0L
                val totalBytes = if (resumed) {
                    val contentRangeTotal = parseContentRangeTotal(conn.getHeaderField("Content-Range"))
                    when {
                        contentRangeTotal > 0L -> contentRangeTotal
                        conn.contentLengthLong > 0L -> rangeStart + conn.contentLengthLong
                        else -> -1L
                    }
                } else {
                    conn.contentLengthLong.takeIf { it > 0L } ?: -1L
                }
                return OpenedDownload(conn, totalBytes, resumed)
            } catch (err: Throwable) {
                runCatching { conn.disconnect() }
                synchronized(lock) {
                    if (activeConnections[id] === conn) activeConnections.remove(id)
                }
                throw err
            }
        }
    }

    private fun parseContentRangeTotal(header: String?): Long {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return -1L
        val slash = raw.lastIndexOf('/')
        if (slash < 0 || slash == raw.lastIndex) return -1L
        return raw.substring(slash + 1).trim().toLongOrNull() ?: -1L
    }

    private fun cancelActiveTransfers(appCtx: Context) {
        val jobsSnapshot: List<Job>
        val connectionsSnapshot: List<HttpURLConnection>
        synchronized(lock) {
            jobsSnapshot = jobs.values.toList()
            connectionsSnapshot = activeConnections.values.toList()
            jobs.clear()
            activeConnections.clear()
        }
        jobsSnapshot.forEach { it.cancel() }
        connectionsSnapshot.forEach { runCatching { it.disconnect() } }
        deleteAllPartFiles(appCtx)
    }

    private fun deleteAllPartFiles(appCtx: Context) {
        runCatching {
            val dir = File(appCtx.cacheDir, DOWNLOAD_DIR_NAME)
            if (!dir.exists() || !dir.isDirectory) return
            dir.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".part") }
                .forEach { runCatching { it.delete() } }
        }
    }

    private fun updateRecord(id: String, transform: (UpdateDownloadRecord) -> UpdateDownloadRecord) {
        synchronized(lock) {
            val current = _records.value
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return
            val mutable = current.toMutableList()
            mutable[index] = transform(mutable[index])
            _records.value = mutable
        }
    }

    private fun replaceOrAppend(
        current: List<UpdateDownloadRecord>,
        record: UpdateDownloadRecord,
    ): List<UpdateDownloadRecord> {
        val index = current.indexOfFirst { it.id == record.id }
        return if (index >= 0) {
            current.toMutableList().also { it[index] = record }
        } else {
            current + record
        }
    }

    private fun syncLiveUpdate(appCtx: Context) {
        val sessionActive = StudyLiveUpdateService.isUserSessionActive()
        if (!sessionActive) {
            liveUpdatePushed = false
            return
        }
        val liveState = PythonBackendManager.liveState.value
        if (liveState.running || liveState.needsAttention) {
            liveUpdatePushed = false
            return
        }
        val active = _records.value.filter { it.status == UpdateDownloadStatus.DOWNLOADING }
        if (active.isNotEmpty()) {
            val avgProgress = active
                .map { it.progress.coerceIn(0, 100) }
                .average()
                .roundToInt()
                .coerceIn(0, 100)
            val json = JSONObject().apply {
                put("running", true)
                put("mode", "update")
                put("stage", "downloading")
                put("title", "正在下载更新")
                put("subtitle", "正在下载 ${active.size} 项更新 · ${avgProgress}%")
                put("progress", avgProgress)
                put("short_critical_text", "更新 ${avgProgress}%")
            }.toString()
            StudyLiveUpdateService.postUpdate(appCtx, json)
            liveUpdatePushed = true
        } else if (liveUpdatePushed) {
            StudyLiveUpdateService.postUpdate(appCtx)
            liveUpdatePushed = false
        }
    }

    private fun computeProgress(downloadedBytes: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L) return 0
        return ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
    }

    private fun resolveDownloadFiles(appCtx: Context, id: String, version: String): Pair<File, File> {
        val dir = File(appCtx.cacheDir, DOWNLOAD_DIR_NAME)
        val safeId = sanitizeFilePart(id)
        val safeVer = sanitizeFilePart(version)
        val apkFileName = "${safeId}_${safeVer}.apk"
        val apkFile = File(dir, apkFileName)
        val partFile = File(dir, "$apkFileName.part")
        return apkFile to partFile
    }

    private fun sanitizeFilePart(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_', '.')
        return cleaned.ifBlank { "unknown" }
    }

    private fun shortError(err: Throwable): String {
        val raw = err.message?.trim().orEmpty()
            .ifBlank { err.javaClass.simpleName.ifBlank { "下载失败" } }
        return raw.lineSequence().firstOrNull()?.take(120) ?: "下载失败"
    }
}
