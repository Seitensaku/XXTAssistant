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
    val threads: Int = 0,
    val boosted: Boolean = false,
)

/**
 * In-app multi-threaded downloader for main-app and standalone plugin APKs.
 * Downloads into cacheDir/plugin_apks using [MultiThreadHttpDownloader] and launches
 * the system package installer (with Android 8+ "install unknown apps" permission guidance).
 */
object AppUpdateDownloadManager {

    private const val DOWNLOAD_DIR_NAME = "plugin_apks"

    private val lock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()
    private val activeHandles = mutableMapOf<String, MultiThreadHttpDownloader.CancelHandle>()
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
                    put("threads", r.threads)
                    put("boosted", r.boosted)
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
            activeHandles.remove(normalizedItem.id)?.cancel()
            val prevJob = jobs[normalizedItem.id]
            prevJob?.cancel()

            _records.value = replaceOrAppend(current, record)
            val handle = MultiThreadHttpDownloader.CancelHandle()
            activeHandles[normalizedItem.id] = handle
            val job = ioScope.launch(start = CoroutineStart.LAZY) {
                performDownload(appCtx, normalizedItem, record, handle, resumeFromPart = false, previousJob = prevJob)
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
        var handleToCancel: MultiThreadHttpDownloader.CancelHandle? = null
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
            handleToCancel = activeHandles[id]
        }
        handleToCancel?.cancel()
        jobToCancel?.cancel()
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
            activeHandles.remove(id)?.cancel()
            val prevJob = jobs[id]
            prevJob?.cancel()
            val handle = MultiThreadHttpDownloader.CancelHandle()
            activeHandles[id] = handle
            val job = ioScope.launch(start = CoroutineStart.LAZY) {
                performDownload(appCtx, item, updated, handle, resumeFromPart = true, previousJob = prevJob)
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
        val handle: MultiThreadHttpDownloader.CancelHandle?
        val record: UpdateDownloadRecord?
        synchronized(lock) {
            record = _records.value.firstOrNull { it.id == id }
            job = jobs.remove(id)
            handle = activeHandles.remove(id)
            _records.value = _records.value.filter { it.id != id }
        }
        handle?.cancel()
        job?.cancel()
        if (record != null) {
            val (apkFile, partFile) = resolveDownloadFiles(appCtx, record.id, record.version)
            val metaFile = MultiThreadHttpDownloader.metaFileFor(partFile)
            runCatching { if (partFile.exists()) partFile.delete() }
            runCatching { if (metaFile.exists()) metaFile.delete() }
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
        handle: MultiThreadHttpDownloader.CancelHandle,
        resumeFromPart: Boolean = false,
        previousJob: Job? = null,
    ) {
        val currentJob = coroutineContext[Job]
        if (previousJob != null && previousJob !== currentJob) {
            runCatching { previousJob.join() }
        }
        if (!currentCoroutineContext().isActive || handle.isCancelled) {
            return
        }
        File(appCtx.cacheDir, DOWNLOAD_DIR_NAME).mkdirs()
        val (apkFile, partFile) = resolveDownloadFiles(appCtx, item.id, item.latestVersion)
        val metaFile = MultiThreadHttpDownloader.metaFileFor(partFile)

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
                runCatching { if (metaFile.exists()) metaFile.delete() }
            }

            val result = MultiThreadHttpDownloader.download(
                url = initialRecord.url,
                partFile = partFile,
                resume = resumeFromPart,
                config = MultiThreadHttpDownloader.Config(
                    userAgent = "XxtAssistant-Android/${BuildConfig.VERSION_NAME}",
                ),
                handle = handle,
                onProgress = { prog ->
                    if (!handle.isCancelled) {
                        val progressPct = computeProgress(prog.downloadedBytes, prog.totalBytes)
                        updateRecord(item.id) {
                            if (it.status != UpdateDownloadStatus.DOWNLOADING) {
                                it
                            } else {
                                it.copy(
                                    downloadedBytes = prog.downloadedBytes,
                                    totalBytes = prog.totalBytes,
                                    progress = progressPct,
                                    speedBytesPerSec = prog.speedBytesPerSec,
                                    threads = prog.activeThreads,
                                    boosted = prog.boosted,
                                    error = "",
                                )
                            }
                        }
                        syncLiveUpdate(appCtx)
                    }
                },
            )

            if (!currentCoroutineContext().isActive || handle.isCancelled) {
                throw CancellationException()
            }

            runCatching { if (apkFile.exists()) apkFile.delete() }
            if (!partFile.renameTo(apkFile)) {
                partFile.copyTo(apkFile, overwrite = true)
                runCatching { partFile.delete() }
            }
            runCatching { if (metaFile.exists()) metaFile.delete() }

            updateRecord(item.id) {
                it.copy(
                    status = UpdateDownloadStatus.COMPLETED,
                    progress = 100,
                    downloadedBytes = result.downloadedBytes,
                    totalBytes = if (result.totalBytes > 0L) result.totalBytes else result.downloadedBytes,
                    filePath = apkFile.absolutePath,
                    error = "",
                    speedBytesPerSec = 0L,
                    threads = result.peakThreads,
                    boosted = result.boosted,
                )
            }
            syncLiveUpdate(appCtx)
            installApkOrRequestPermission(appCtx, apkFile, item.displayName)
        } catch (ce: CancellationException) {
            if (!shouldPreservePart()) {
                runCatching { if (partFile.exists()) partFile.delete() }
                runCatching { if (metaFile.exists()) metaFile.delete() }
            }
            throw ce
        } catch (err: Throwable) {
            if (!currentCoroutineContext().isActive || handle.isCancelled || shouldPreservePart()) {
                throw CancellationException()
            }
            runCatching { if (partFile.exists()) partFile.delete() }
            runCatching { if (metaFile.exists()) metaFile.delete() }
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
            handle.disconnectAll()
            synchronized(lock) {
                if (activeHandles[item.id] === handle) {
                    activeHandles.remove(item.id)
                }
                if (currentJob != null && jobs[item.id] === currentJob) {
                    jobs.remove(item.id)
                }
            }
        }
    }

    private fun cancelActiveTransfers(appCtx: Context) {
        val jobsSnapshot: List<Job>
        val handlesSnapshot: List<MultiThreadHttpDownloader.CancelHandle>
        synchronized(lock) {
            jobsSnapshot = jobs.values.toList()
            handlesSnapshot = activeHandles.values.toList()
            jobs.clear()
            activeHandles.clear()
        }
        handlesSnapshot.forEach { it.cancel() }
        jobsSnapshot.forEach { it.cancel() }
        deleteAllPartFiles(appCtx)
    }

    private fun deleteAllPartFiles(appCtx: Context) {
        runCatching {
            val dir = File(appCtx.cacheDir, DOWNLOAD_DIR_NAME)
            if (!dir.exists() || !dir.isDirectory) return
            dir.walkTopDown()
                .filter {
                    it.isFile && (
                        it.name.endsWith(".part") ||
                            it.name.endsWith(".part.meta") ||
                            it.name.endsWith(".part.meta.tmp") ||
                            it.name.endsWith(".part.meta.json") ||
                            it.name.endsWith(".part.meta.json.tmp")
                        )
                }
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
