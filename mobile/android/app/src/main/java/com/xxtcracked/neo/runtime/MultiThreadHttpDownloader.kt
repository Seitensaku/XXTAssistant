package com.xxtcracked.neo.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure-JVM adaptive multi-threaded HTTP Range downloader.
 *
 * Mirrors desktop `core/downloader.py`:
 *  - Tiered initial concurrency: <2MB=1, <30MB=4, <=80MB=6, >80MB=8
 *  - Dynamic slow-speed boost: doubles active threads up to hard cap 16 via safe chunk splitting
 *  - Rate-limit protection: 429/503 disables boost and retries with exponential backoff
 *  - Resumable chunk metadata (`<part>.meta.json`) with ETag/size validation
 *  - Seamless fallback to single-thread streaming if server does not support 206 Range
 */
object MultiThreadHttpDownloader {

    const val MB = 1024L * 1024L
    const val SINGLE_THREAD_THRESHOLD_BYTES = 2L * MB
    const val TIER_4_MAX_BYTES = 30L * MB
    const val TIER_6_MAX_BYTES = 80L * MB
    const val MAX_BOOST_THREADS = 16

    const val DEFAULT_SLOW_BOOST_TOTAL_BPS = 1L * MB
    const val DEFAULT_SLOW_BOOST_PER_THREAD_BPS = 150L * 1024L
    const val DEFAULT_SLOW_BOOST_SUSTAINED_MS = 5_000L
    const val DEFAULT_SLOW_BOOST_MIN_REMAINING_BYTES = 4L * MB
    const val DEFAULT_MIN_SPLIT_CHUNK_BYTES = 1L * MB

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 8
    private const val MAX_CHUNK_RETRIES = 4
    private const val READ_BUFFER_SIZE = 64 * 1024
    private const val META_SAVE_INTERVAL_MS = 500L
    private const val PROGRESS_EMIT_INTERVAL_MS = 250L
    private const val SPEED_WINDOW_MS = 3_000L

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private val RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)
    private val RATE_LIMIT_HTTP_CODES = setOf(429, 503)

    data class Config(
        val userAgent: String = "XxtAssistant-Android/2.0",
        val connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        val readTimeoutMs: Int = READ_TIMEOUT_MS,
        val slowBoostEnabled: Boolean = true,
        val slowBoostSustainedMs: Long = DEFAULT_SLOW_BOOST_SUSTAINED_MS,
        val slowBoostTotalBps: Long = DEFAULT_SLOW_BOOST_TOTAL_BPS,
        val slowBoostPerThreadBps: Long = DEFAULT_SLOW_BOOST_PER_THREAD_BPS,
        val slowBoostMinRemainingBytes: Long = DEFAULT_SLOW_BOOST_MIN_REMAINING_BYTES,
        val minSplitChunkBytes: Long = DEFAULT_MIN_SPLIT_CHUNK_BYTES,
    )

    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val activeThreads: Int,
        val boosted: Boolean,
    )

    data class Result(
        val totalBytes: Long,
        val downloadedBytes: Long,
        val etag: String,
        val lastModified: String,
        val usedMultiThread: Boolean,
        val initialThreads: Int,
        val peakThreads: Int,
        val boosted: Boolean,
    )

    class CancelHandle {
        private val cancelled = AtomicBoolean(false)
        private val connections = Collections.newSetFromMap(ConcurrentHashMap<HttpURLConnection, Boolean>())

        val isCancelled: Boolean
            get() = cancelled.get()

        internal fun register(conn: HttpURLConnection) {
            if (cancelled.get()) {
                runCatching { conn.disconnect() }
                throw CancellationException("Download cancelled")
            }
            connections.add(conn)
        }

        internal fun unregister(conn: HttpURLConnection) {
            connections.remove(conn)
            runCatching { conn.disconnect() }
        }

        fun cancel() {
            cancelled.set(true)
            disconnectAll()
        }

        internal fun disconnectAll() {
            val snapshot = connections.toList()
            connections.clear()
            snapshot.forEach { runCatching { it.disconnect() } }
        }
    }

    internal data class ChunkState(
        val id: Int,
        val start: Long,
        var end: Long,
        var downloaded: Long = 0L,
        var reservedEnd: Long = start - 1L,
        var done: Boolean = false,
        var active: Boolean = false,
    )

    fun computeInitialThreads(totalBytes: Long): Int = when {
        totalBytes < SINGLE_THREAD_THRESHOLD_BYTES -> 1
        totalBytes < TIER_4_MAX_BYTES -> 4
        totalBytes <= TIER_6_MAX_BYTES -> 6
        else -> 8
    }

    fun computeBoostTargetThreads(initialThreads: Int): Int {
        if (initialThreads <= 1) return 1
        return minOf(initialThreads * 2, MAX_BOOST_THREADS)
    }

    fun metaFileFor(partFile: File): File = File("${partFile.absolutePath}.meta")

    internal fun parseContentRangeTotal(header: String?): Long {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return -1L
        val slash = raw.lastIndexOf('/')
        if (slash < 0 || slash == raw.lastIndex) return -1L
        return raw.substring(slash + 1).trim().toLongOrNull() ?: -1L
    }

    private data class OpenedConn(
        val connection: HttpURLConnection,
        val statusCode: Int,
        val finalUrl: String,
    )

    private fun openFollowingRedirects(
        initialUrl: String,
        rangeHeader: String?,
        config: Config,
        handle: CancelHandle,
    ): OpenedConn {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            if (handle.isCancelled) throw CancellationException("Download cancelled")
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = config.connectTimeoutMs
                readTimeout = config.readTimeoutMs
                useCaches = false
                setRequestProperty("User-Agent", config.userAgent)
                setRequestProperty("Accept-Encoding", "identity")
                if (!rangeHeader.isNullOrBlank()) {
                    setRequestProperty("Range", rangeHeader)
                }
            }
            handle.register(conn)
            try {
                conn.connect()
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    handle.unregister(conn)
                    if (location.isNullOrBlank()) throw IOException("重定向地址为空")
                    redirects += 1
                    if (redirects > MAX_REDIRECTS) throw IOException("重定向次数过多")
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
                return OpenedConn(conn, code, currentUrl)
            } catch (err: Throwable) {
                handle.unregister(conn)
                throw err
            }
        }
    }

    private data class ParsedMeta(
        val totalBytes: Long,
        val etag: String,
        val lastModified: String,
        val chunks: MutableList<ChunkState>,
    )

    private fun parseMetaFile(metaFile: File, expectedTotal: Long): ParsedMeta? {
        if (!metaFile.isFile || expectedTotal <= 0L) return null
        val lines = runCatching { metaFile.readLines(Charsets.UTF_8) }.getOrNull() ?: return null
        var metaTotal = -1L
        var metaEtag = ""
        var metaLm = ""
        val chunks = ArrayList<ChunkState>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq)
            val value = line.substring(eq + 1)
            when (key) {
                "total_bytes" -> metaTotal = value.toLongOrNull() ?: -1L
                "etag" -> metaEtag = value
                "last_modified" -> metaLm = value
                "chunk" -> {
                    val parts = value.split(',')
                    if (parts.size != 4) return null
                    val id = parts[0].toIntOrNull() ?: return null
                    val start = parts[1].toLongOrNull() ?: return null
                    val end = parts[2].toLongOrNull() ?: return null
                    val downloaded = parts[3].toLongOrNull() ?: return null
                    if (id < 0 || start < 0L || end < start || end >= expectedTotal) return null
                    val len = end - start + 1L
                    if (downloaded < 0L || downloaded > len) return null
                    chunks.add(
                        ChunkState(
                            id = id,
                            start = start,
                            end = end,
                            downloaded = downloaded,
                            reservedEnd = start + downloaded - 1L,
                            done = downloaded >= len,
                        ),
                    )
                }
            }
        }
        if (metaTotal != expectedTotal || chunks.isEmpty()) return null
        chunks.sortBy { it.start }
        var cursor = 0L
        for (c in chunks) {
            if (c.start != cursor) return null
            cursor = c.end + 1L
        }
        if (cursor != expectedTotal) return null
        return ParsedMeta(
            totalBytes = metaTotal,
            etag = metaEtag,
            lastModified = metaLm,
            chunks = chunks,
        )
    }

    private fun saveMetaAtomic(
        metaFile: File,
        totalBytes: Long,
        etag: String,
        lastModified: String,
        chunks: List<ChunkState>,
    ) {
        val sb = StringBuilder(256)
        sb.append("v=1\n")
        sb.append("total_bytes=").append(totalBytes).append('\n')
        sb.append("etag=").append(etag.replace("\r", "").replace("\n", "")).append('\n')
        sb.append("last_modified=").append(lastModified.replace("\r", "").replace("\n", "")).append('\n')
        for (c in chunks.sortedBy { it.start }) {
            sb.append("chunk=")
                .append(c.id).append(',')
                .append(c.start).append(',')
                .append(c.end).append(',')
                .append(c.downloaded).append('\n')
        }
        val tmp = File("${metaFile.absolutePath}.tmp")
        runCatching {
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(metaFile)) {
                tmp.copyTo(metaFile, overwrite = true)
                runCatching { tmp.delete() }
            }
        }.onFailure {
            runCatching { tmp.delete() }
        }
    }

    suspend fun download(
        url: String,
        partFile: File,
        resume: Boolean = false,
        config: Config = Config(),
        handle: CancelHandle = CancelHandle(),
        onProgress: ((Progress) -> Unit)? = null,
    ): Result {
        partFile.parentFile?.mkdirs()
        val metaFile = metaFileFor(partFile)

        // 1. Probe Range support, final URL, total size, ETag & Last-Modified
        var probeConn: HttpURLConnection? = null
        var supportsRange = false
        var totalBytes = -1L
        var finalUrl = url
        var etag = ""
        var lastModified = ""

        try {
            val opened = openFollowingRedirects(url, "bytes=0-0", config, handle)
            probeConn = opened.connection
            finalUrl = opened.finalUrl
            etag = probeConn.getHeaderField("ETag")?.trim().orEmpty()
            lastModified = probeConn.getHeaderField("Last-Modified")?.trim().orEmpty()

            when (opened.statusCode) {
                206 -> {
                    val crTotal = parseContentRangeTotal(probeConn.getHeaderField("Content-Range"))
                    if (crTotal > 0L) {
                        totalBytes = crTotal
                        supportsRange = true
                    }
                    handle.unregister(probeConn)
                    probeConn = null
                }
                200 -> {
                    val cl = probeConn.contentLengthLong
                    if (cl > 0L) totalBytes = cl
                    supportsRange = false
                    // Keep probeConn open for immediate single-thread streaming
                }
                416 -> {
                    handle.unregister(probeConn)
                    probeConn = null
                    supportsRange = false
                }
                else -> {
                    handle.unregister(probeConn)
                    probeConn = null
                    throw IOException("HTTP ${opened.statusCode}")
                }
            }
        } catch (ce: CancellationException) {
            probeConn?.let { handle.unregister(it) }
            throw ce
        } catch (err: Throwable) {
            probeConn?.let { handle.unregister(it) }
            if (handle.isCancelled || !currentCoroutineContext().isActive) {
                throw CancellationException("Download cancelled")
            }
            throw err
        }

        val initialThreads = if (supportsRange && totalBytes > 0L) {
            computeInitialThreads(totalBytes)
        } else {
            1
        }

        // 2. Single-thread fallback (no Range support or small file < 2 MB)
        if (!supportsRange || initialThreads <= 1 || totalBytes <= 0L) {
            return downloadSingleThread(
                url = finalUrl,
                partFile = partFile,
                metaFile = metaFile,
                initialConn = probeConn,
                knownTotal = totalBytes,
                supportsRange = supportsRange,
                etag = etag,
                lastModified = lastModified,
                resume = resume,
                config = config,
                handle = handle,
                onProgress = onProgress,
            )
        }

        probeConn?.let { handle.unregister(it) }

        // 3. Multi-threaded chunked download path
        var chunks: MutableList<ChunkState>? = null
        if (resume && partFile.isFile && metaFile.isFile && partFile.length() == totalBytes) {
            val parsed = parseMetaFile(metaFile, totalBytes)
            if (parsed != null) {
                val sameValidator = when {
                    etag.isNotEmpty() && parsed.etag.isNotEmpty() -> etag == parsed.etag
                    lastModified.isNotEmpty() && parsed.lastModified.isNotEmpty() -> lastModified == parsed.lastModified
                    else -> true
                }
                if (sameValidator) {
                    chunks = parsed.chunks
                }
            }
        }

        if (chunks == null) {
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.setLength(totalBytes)
            }
            chunks = ArrayList(initialThreads)
            val baseLen = totalBytes / initialThreads
            val rem = totalBytes % initialThreads
            var offset = 0L
            for (idx in 0 until initialThreads) {
                val cLen = baseLen + if (idx < rem) 1L else 0L
                if (cLen <= 0L) continue
                chunks.add(
                    ChunkState(
                        id = idx,
                        start = offset,
                        end = offset + cLen - 1L,
                        downloaded = 0L,
                        reservedEnd = offset - 1L,
                    ),
                )
                offset += cLen
            }
        }

        val stateLock = Any()
        var nextChunkId = (chunks.maxOfOrNull { it.id } ?: -1) + 1
        var boosted = false
        val boostTarget = computeBoostTargetThreads(initialThreads)
        var peakThreads = initialThreads
        var rateLimited = false
        val fatalError = AtomicReference<Throwable?>(null)
        val workerJobs = Collections.synchronizedList(mutableListOf<Job>())

        fun totalDownloadedLocked(): Long = chunks.sumOf { it.downloaded }
        fun activeCountLocked(): Int = chunks.count { it.active && !it.done }

        synchronized(stateLock) {
            saveMetaAtomic(metaFile, totalBytes, etag, lastModified, chunks)
        }

        val workerScope = CoroutineScope(currentCoroutineContext() + Dispatchers.IO)

        fun launchWorkerLocked(chunk: ChunkState) {
            chunk.active = true
            val activeNow = activeCountLocked()
            if (activeNow > peakThreads) peakThreads = activeNow
            val job = workerScope.launch(Dispatchers.IO) {
                var attempt = 0
                try {
                    RandomAccessFile(partFile, "rw").use { raf ->
                        while (!handle.isCancelled && isActive) {
                            val cursor: Long
                            val targetEnd: Long
                            synchronized(stateLock) {
                                if (fatalError.get() != null) return@use
                                cursor = chunk.start + chunk.downloaded
                                targetEnd = chunk.end
                                if (cursor > targetEnd) {
                                    chunk.done = true
                                    return@use
                                }
                                chunk.active = true
                            }

                            var conn: HttpURLConnection? = null
                            try {
                                val opened = openFollowingRedirects(
                                    finalUrl,
                                    "bytes=$cursor-$targetEnd",
                                    config,
                                    handle,
                                )
                                conn = opened.connection
                                val code = opened.statusCode
                                if (code != 206) {
                                    if (code in RATE_LIMIT_HTTP_CODES) {
                                        synchronized(stateLock) { rateLimited = true }
                                    }
                                    throw HttpStatusException(code)
                                }

                                attempt = 0
                                val buffer = ByteArray(READ_BUFFER_SIZE)
                                conn.inputStream.use { input ->
                                    while (!handle.isCancelled && isActive) {
                                        val remBeforeRead: Long
                                        synchronized(stateLock) {
                                            if (fatalError.get() != null) return@use
                                            val curPos = chunk.start + chunk.downloaded
                                            val curEnd = chunk.end
                                            remBeforeRead = curEnd - curPos + 1L
                                            if (remBeforeRead <= 0L) {
                                                chunk.done = true
                                                return@use
                                            }
                                        }
                                        val toRead = minOf(buffer.size.toLong(), remBeforeRead).toInt()
                                        val read = input.read(buffer, 0, toRead)
                                        if (read < 0) break
                                        if (read == 0) continue

                                        val writePos: Long
                                        val writeLen: Int
                                        synchronized(stateLock) {
                                            if (fatalError.get() != null || handle.isCancelled) return@use
                                            val curPos = chunk.start + chunk.downloaded
                                            val curEnd = chunk.end
                                            val rem = curEnd - curPos + 1L
                                            if (rem <= 0L) {
                                                chunk.done = true
                                                return@use
                                            }
                                            writePos = curPos
                                            writeLen = minOf(read.toLong(), rem).toInt()
                                            chunk.reservedEnd = writePos + writeLen - 1L
                                        }

                                        raf.seek(writePos)
                                        raf.write(buffer, 0, writeLen)

                                        synchronized(stateLock) {
                                            chunk.downloaded += writeLen.toLong()
                                            if (chunk.start + chunk.downloaded > chunk.end) {
                                                chunk.done = true
                                                return@use
                                            }
                                        }
                                    }
                                }

                                synchronized(stateLock) {
                                    if (chunk.start + chunk.downloaded > chunk.end) {
                                        chunk.done = true
                                        return@use
                                    }
                                }
                                throw IOException("分片连接提前断开")
                            } catch (ce: CancellationException) {
                                return@use
                            } catch (hse: HttpStatusException) {
                                if (hse.code in RATE_LIMIT_HTTP_CODES) {
                                    synchronized(stateLock) { rateLimited = true }
                                }
                                attempt += 1
                                val retryable = hse.code in RETRYABLE_HTTP_CODES
                                if (!retryable || attempt > MAX_CHUNK_RETRIES || handle.isCancelled || !isActive) {
                                    fatalError.compareAndSet(null, IOException("HTTP ${hse.code}"))
                                    handle.disconnectAll()
                                    return@use
                                }
                                val backoffMs = minOf(8_000L, 1_000L shl (attempt - 1))
                                delay(backoffMs)
                            } catch (err: Throwable) {
                                if (handle.isCancelled || !isActive) return@use
                                attempt += 1
                                if (attempt > MAX_CHUNK_RETRIES) {
                                    fatalError.compareAndSet(null, err)
                                    handle.disconnectAll()
                                    return@use
                                }
                                val backoffMs = minOf(6_000L, 800L shl (attempt - 1))
                                delay(backoffMs)
                            } finally {
                                conn?.let { handle.unregister(it) }
                            }
                        }
                    }
                } finally {
                    synchronized(stateLock) {
                        chunk.active = false
                    }
                }
            }
            workerJobs.add(job)
        }

        fun trySlowBoostLocked(): Int {
            val activeNow = activeCountLocked()
            val slots = boostTarget - activeNow
            if (slots <= 0) {
                boosted = true
                return 0
            }
            var spawned = 0
            repeat(slots) {
                var best: ChunkState? = null
                var bestRem = 0L
                var bestSafeCursor = 0L
                for (c in chunks) {
                    if (c.done) continue
                    val safeCursor = maxOf(c.start + c.downloaded, c.reservedEnd + 1L)
                    val rem = c.end - safeCursor + 1L
                    if (rem >= config.minSplitChunkBytes * 2L && rem > bestRem) {
                        best = c
                        bestRem = rem
                        bestSafeCursor = safeCursor
                    }
                }
                val target = best ?: return@repeat
                val newStart = bestSafeCursor + (bestRem / 2L)
                val oldEnd = target.end
                target.end = newStart - 1L
                val newChunk = ChunkState(
                    id = nextChunkId++,
                    start = newStart,
                    end = oldEnd,
                    downloaded = 0L,
                    reservedEnd = newStart - 1L,
                )
                chunks.add(newChunk)
                launchWorkerLocked(newChunk)
                spawned += 1
            }
            if (spawned > 0) {
                boosted = true
                saveMetaAtomic(metaFile, totalBytes, etag, lastModified, chunks)
            }
            return spawned
        }

        synchronized(stateLock) {
            for (c in chunks.toList()) {
                if (!c.done) launchWorkerLocked(c)
            }
        }

        val speedSamples = ArrayDeque<Pair<Long, Long>>()
        var lastMetaSave = System.currentTimeMillis()
        var lastEmit = 0L
        var slowSince = 0L

        try {
            while (true) {
                if (handle.isCancelled || !currentCoroutineContext().isActive) {
                    handle.disconnectAll()
                    break
                }
                val now = System.currentTimeMillis()
                val downloaded: Long
                val activeCnt: Int
                val allDone: Boolean
                val hasErr: Boolean
                val isBoosted: Boolean
                val isRl: Boolean
                synchronized(stateLock) {
                    downloaded = totalDownloadedLocked()
                    activeCnt = activeCountLocked()
                    allDone = chunks.all { it.done }
                    hasErr = fatalError.get() != null
                    isBoosted = boosted
                    isRl = rateLimited
                }

                speedSamples.addLast(now to downloaded)
                val cutoff = now - SPEED_WINDOW_MS
                while (speedSamples.size > 2 && speedSamples.first().first < cutoff) {
                    speedSamples.removeFirst()
                }
                val speedBps = if (speedSamples.size >= 2) {
                    val dt = speedSamples.last().first - speedSamples.first().first
                    val db = speedSamples.last().second - speedSamples.first().second
                    if (dt > 50L) ((db * 1000L) / dt).coerceAtLeast(0L) else 0L
                } else {
                    0L
                }

                if (now - lastMetaSave >= META_SAVE_INTERVAL_MS) {
                    lastMetaSave = now
                    synchronized(stateLock) {
                        saveMetaAtomic(metaFile, totalBytes, etag, lastModified, chunks)
                    }
                }

                if (config.slowBoostEnabled &&
                    !isBoosted &&
                    !isRl &&
                    !allDone &&
                    !hasErr &&
                    activeCnt > 0 &&
                    boostTarget > activeCnt
                ) {
                    val remainingTotal = (totalBytes - downloaded).coerceAtLeast(0L)
                    val perThreadBps = speedBps / activeCnt.coerceAtLeast(1)
                    val isSlow = speedBps > 0L &&
                        speedBps < config.slowBoostTotalBps &&
                        perThreadBps < config.slowBoostPerThreadBps &&
                        remainingTotal >= config.slowBoostMinRemainingBytes
                    if (isSlow) {
                        if (slowSince <= 0L) {
                            slowSince = now
                        } else if (now - slowSince >= config.slowBoostSustainedMs) {
                            synchronized(stateLock) {
                                if (!boosted && !rateLimited && fatalError.get() == null) {
                                    trySlowBoostLocked()
                                }
                            }
                            slowSince = 0L
                        }
                    } else {
                        slowSince = 0L
                    }
                }

                if (onProgress != null && (now - lastEmit >= PROGRESS_EMIT_INTERVAL_MS || allDone)) {
                    lastEmit = now
                    val (curActive, curBoosted) = synchronized(stateLock) {
                        activeCountLocked() to boosted
                    }
                    onProgress(
                        Progress(
                            downloadedBytes = downloaded,
                            totalBytes = totalBytes,
                            speedBytesPerSec = speedBps,
                            activeThreads = curActive.coerceAtLeast(1),
                            boosted = curBoosted,
                        ),
                    )
                }

                if (allDone || hasErr || activeCnt == 0) {
                    break
                }
                delay(150L)
            }

            val jobsSnapshot = synchronized(workerJobs) { workerJobs.toList() }
            jobsSnapshot.forEach { it.join() }
        } finally {
            handle.disconnectAll()
        }

        if (handle.isCancelled || !currentCoroutineContext().isActive) {
            synchronized(stateLock) {
                saveMetaAtomic(metaFile, totalBytes, etag, lastModified, chunks)
            }
            throw CancellationException("Download cancelled")
        }

        fatalError.get()?.let { err ->
            synchronized(stateLock) {
                saveMetaAtomic(metaFile, totalBytes, etag, lastModified, chunks)
            }
            throw err
        }

        // Strict integrity check: disjoint full coverage of [0, totalBytes - 1]
        synchronized(stateLock) {
            val sorted = chunks.sortedBy { it.start }
            var cursor = 0L
            for (c in sorted) {
                if (c.start != cursor || (c.start + c.downloaded) != (c.end + 1L)) {
                    saveMetaAtomic(metaFile, totalBytes, etag, lastModified, chunks)
                    throw IOException("分片完整性校验失败，请重试下载")
                }
                cursor = c.end + 1L
            }
            if (cursor != totalBytes) {
                saveMetaAtomic(metaFile, totalBytes, etag, lastModified, chunks)
                throw IOException("下载字节数不完整 ($cursor/$totalBytes)")
            }
        }

        val actualSize = partFile.length()
        if (actualSize != totalBytes) {
            throw IOException("临时文件大小不匹配 ($actualSize/$totalBytes)")
        }

        runCatching { if (metaFile.exists()) metaFile.delete() }

        onProgress?.invoke(
            Progress(
                downloadedBytes = totalBytes,
                totalBytes = totalBytes,
                speedBytesPerSec = 0L,
                activeThreads = peakThreads,
                boosted = boosted,
            ),
        )

        return Result(
            totalBytes = totalBytes,
            downloadedBytes = totalBytes,
            etag = etag,
            lastModified = lastModified,
            usedMultiThread = true,
            initialThreads = initialThreads,
            peakThreads = peakThreads,
            boosted = boosted,
        )
    }

    private suspend fun downloadSingleThread(
        url: String,
        partFile: File,
        metaFile: File,
        initialConn: HttpURLConnection?,
        knownTotal: Long,
        supportsRange: Boolean,
        etag: String,
        lastModified: String,
        resume: Boolean,
        config: Config,
        handle: CancelHandle,
        onProgress: ((Progress) -> Unit)?,
    ): Result {
        runCatching { if (metaFile.exists()) metaFile.delete() }
        var conn = initialConn
        val existing = if (resume && supportsRange && partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
        var appendMode = false
        var totalBytes = knownTotal

        try {
            if (existing > 0L && supportsRange) {
                conn?.let { handle.unregister(it) }
                val opened = openFollowingRedirects(url, "bytes=$existing-", config, handle)
                conn = opened.connection
                when (opened.statusCode) {
                    206 -> {
                        appendMode = true
                        val crTotal = parseContentRangeTotal(conn.getHeaderField("Content-Range"))
                        if (crTotal > 0L) totalBytes = crTotal
                    }
                    200 -> {
                        appendMode = false
                        val cl = conn.contentLengthLong
                        if (cl > 0L) totalBytes = cl
                    }
                    else -> throw IOException("HTTP ${opened.statusCode}")
                }
            } else if (conn == null) {
                val opened = openFollowingRedirects(url, null, config, handle)
                conn = opened.connection
                if (opened.statusCode !in 200..299) {
                    throw IOException("HTTP ${opened.statusCode}")
                }
                val cl = conn.contentLengthLong
                if (cl > 0L) totalBytes = cl
            }

            var downloaded = if (appendMode) existing else 0L
            val speedSamples = ArrayDeque<Pair<Long, Long>>()
            speedSamples.addLast(System.currentTimeMillis() to downloaded)
            var lastEmit = 0L

            conn.inputStream.use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                    val buffer = ByteArray(READ_BUFFER_SIZE)
                    while (true) {
                        if (handle.isCancelled || !currentCoroutineContext().isActive) {
                            throw CancellationException("Download cancelled")
                        }
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        downloaded += read.toLong()
                        val now = System.currentTimeMillis()
                        speedSamples.addLast(now to downloaded)
                        val cutoff = now - SPEED_WINDOW_MS
                        while (speedSamples.size > 2 && speedSamples.first().first < cutoff) {
                            speedSamples.removeFirst()
                        }
                        if (onProgress != null && now - lastEmit >= PROGRESS_EMIT_INTERVAL_MS) {
                            lastEmit = now
                            val dt = speedSamples.last().first - speedSamples.first().first
                            val db = speedSamples.last().second - speedSamples.first().second
                            val speed = if (dt > 50L) ((db * 1000L) / dt).coerceAtLeast(0L) else 0L
                            onProgress(
                                Progress(
                                    downloadedBytes = downloaded,
                                    totalBytes = totalBytes,
                                    speedBytesPerSec = speed,
                                    activeThreads = 1,
                                    boosted = false,
                                ),
                            )
                        }
                    }
                    output.flush()
                }
            }

            if (totalBytes > 0L && downloaded != totalBytes) {
                throw IOException("下载不完整 ($downloaded/$totalBytes)")
            }
            val finalTotal = if (totalBytes > 0L) totalBytes else downloaded
            onProgress?.invoke(
                Progress(
                    downloadedBytes = downloaded,
                    totalBytes = finalTotal,
                    speedBytesPerSec = 0L,
                    activeThreads = 1,
                    boosted = false,
                ),
            )
            return Result(
                totalBytes = finalTotal,
                downloadedBytes = downloaded,
                etag = etag,
                lastModified = lastModified,
                usedMultiThread = false,
                initialThreads = 1,
                peakThreads = 1,
                boosted = false,
            )
        } finally {
            conn?.let { handle.unregister(it) }
        }
    }

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")
}
