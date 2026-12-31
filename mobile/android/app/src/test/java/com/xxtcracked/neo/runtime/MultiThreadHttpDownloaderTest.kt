package com.xxtcracked.neo.runtime

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MultiThreadHttpDownloaderTest {

    private class LocalRangeServer(
        @Volatile var payload: ByteArray,
        @Volatile var supportRange: Boolean = true,
        @Volatile var etag: String = "\"v1-etag\"",
        @Volatile var throttleBytesPerSec: Int = 0,
        inject429Count: Int = 0,
    ) : AutoCloseable {
        val rangeRequests = AtomicInteger(0)
        private val remaining429 = AtomicInteger(inject429Count)
        private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        private val executor = Executors.newCachedThreadPool()

        val url: String
            get() = "http://127.0.0.1:${server.address.port}/file.bin"

        init {
            server.executor = executor
            server.createContext("/file.bin") { exchange ->
                handle(exchange)
            }
            server.start()
        }

        private fun handle(ex: HttpExchange) {
            try {
                val data = payload
                val total = data.size
                val range = ex.requestHeaders.getFirst("Range")?.trim().orEmpty()
                if (supportRange && range.startsWith("bytes=", ignoreCase = true)) {
                    val spec = range.substring(6).split(",")[0].trim()
                    val dash = spec.indexOf('-')
                    if (dash < 0) {
                        ex.sendResponseHeaders(416, -1)
                        return
                    }
                    val start = spec.substring(0, dash).toIntOrNull() ?: 0
                    val endStr = spec.substring(dash + 1)
                    val end = minOf(if (endStr.isBlank()) total - 1 else (endStr.toIntOrNull() ?: (total - 1)), total - 1)
                    if (start >= total || end < start) {
                        ex.responseHeaders.set("Content-Range", "bytes */$total")
                        ex.sendResponseHeaders(416, -1)
                        return
                    }
                    val isProbe = start == 0 && end == 0
                    if (!isProbe) {
                        rangeRequests.incrementAndGet()
                        if (remaining429.getAndDecrement() > 0) {
                            ex.sendResponseHeaders(429, -1)
                            return
                        }
                    }
                    val len = end - start + 1
                    ex.responseHeaders.set("Accept-Ranges", "bytes")
                    ex.responseHeaders.set("ETag", etag)
                    ex.responseHeaders.set("Content-Range", "bytes $start-$end/$total")
                    ex.sendResponseHeaders(206, len.toLong())
                    ex.responseBody.use { out ->
                        writeStream(out, data, start, len, throttle = !isProbe)
                    }
                    return
                }
                ex.responseHeaders.set("ETag", etag)
                ex.sendResponseHeaders(200, total.toLong())
                ex.responseBody.use { out ->
                    writeStream(out, data, 0, total, throttle = true)
                }
            } catch (_: Throwable) {
                // Client disconnected during pause/cancel test
            } finally {
                ex.close()
            }
        }

        private fun writeStream(
            out: java.io.OutputStream,
            data: ByteArray,
            offset: Int,
            length: Int,
            throttle: Boolean,
        ) {
            if (!throttle || throttleBytesPerSec <= 0) {
                out.write(data, offset, length)
                out.flush()
                return
            }
            val step = 16 * 1024
            val sleepMs = ((step.toLong() * 1000L) / throttleBytesPerSec.toLong()).coerceAtLeast(1L)
            var pos = 0
            while (pos < length) {
                val n = minOf(step, length - pos)
                out.write(data, offset + pos, n)
                out.flush()
                pos += n
                Thread.sleep(sleepMs)
            }
        }

        override fun close() {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun randomBytes(size: Int, seed: Long = 42L): ByteArray {
        val out = ByteArray(size)
        Random(seed).nextBytes(out)
        return out
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun threadTiersAndBoostTarget_matchSpec() {
        val mb = MultiThreadHttpDownloader.MB
        assertEquals(1, MultiThreadHttpDownloader.computeInitialThreads(1L * mb))
        assertEquals(4, MultiThreadHttpDownloader.computeInitialThreads(2L * mb))
        assertEquals(4, MultiThreadHttpDownloader.computeInitialThreads(29L * mb))
        assertEquals(6, MultiThreadHttpDownloader.computeInitialThreads(30L * mb))
        assertEquals(6, MultiThreadHttpDownloader.computeInitialThreads(80L * mb))
        assertEquals(8, MultiThreadHttpDownloader.computeInitialThreads(81L * mb))

        assertEquals(1, MultiThreadHttpDownloader.computeBoostTargetThreads(1))
        assertEquals(8, MultiThreadHttpDownloader.computeBoostTargetThreads(4))
        assertEquals(12, MultiThreadHttpDownloader.computeBoostTargetThreads(6))
        assertEquals(16, MultiThreadHttpDownloader.computeBoostTargetThreads(8))
        assertEquals(16, MultiThreadHttpDownloader.computeBoostTargetThreads(12))
    }

    @Test
    fun multiThreadDownload_verifiesByteExactIntegrity() = runBlocking {
        val payload = randomBytes((3 * 1024 * 1024) + 5432, seed = 101L)
        val expected = sha256(payload)
        val dir = Files.createTempDirectory("xxt_mt_test").toFile()
        try {
            val part = File(dir, "app.apk.part")
            LocalRangeServer(payload).use { srv ->
                val res = MultiThreadHttpDownloader.download(srv.url, part)
                assertTrue(res.usedMultiThread)
                assertEquals(4, res.initialThreads)
                assertEquals(payload.size.toLong(), res.downloadedBytes)
                assertEquals(expected, sha256(part.readBytes()))
                assertFalse(MultiThreadHttpDownloader.metaFileFor(part).exists())
                assertTrue(srv.rangeRequests.get() >= 4)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun slowSpeedBoost_splitsChunksWithoutCorruption() = runBlocking {
        val payload = randomBytes((5 * 1024 * 1024) + 3333, seed = 202L)
        val expected = sha256(payload)
        val dir = Files.createTempDirectory("xxt_mt_boost").toFile()
        try {
            val part = File(dir, "boost.apk.part")
            LocalRangeServer(payload, throttleBytesPerSec = 110 * 1024).use { srv ->
                val res = MultiThreadHttpDownloader.download(
                    url = srv.url,
                    partFile = part,
                    config = MultiThreadHttpDownloader.Config(
                        slowBoostEnabled = true,
                        slowBoostSustainedMs = 350L,
                        slowBoostTotalBps = 1024L * 1024L,
                        slowBoostPerThreadBps = 160L * 1024L,
                        slowBoostMinRemainingBytes = 1024L * 1024L,
                        minSplitChunkBytes = 256L * 1024L,
                    ),
                )
                assertTrue(res.usedMultiThread)
                assertTrue(res.boosted)
                assertTrue(res.peakThreads > res.initialThreads)
                assertEquals(expected, sha256(part.readBytes()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rateLimit429_retriesCleanlyAndDisablesBoost() = runBlocking {
        val payload = randomBytes((3 * 1024 * 1024) + 123, seed = 303L)
        val expected = sha256(payload)
        val dir = Files.createTempDirectory("xxt_mt_429").toFile()
        try {
            val part = File(dir, "rl.apk.part")
            LocalRangeServer(payload, inject429Count = 2).use { srv ->
                val res = MultiThreadHttpDownloader.download(
                    url = srv.url,
                    partFile = part,
                    config = MultiThreadHttpDownloader.Config(
                        slowBoostEnabled = true,
                        slowBoostSustainedMs = 200L,
                    ),
                )
                assertTrue(res.usedMultiThread)
                assertFalse(res.boosted)
                assertEquals(expected, sha256(part.readBytes()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun singleThreadFallback_whenRangeUnsupported() = runBlocking {
        val payload = randomBytes((2 * 1024 * 1024) + 999, seed = 404L)
        val expected = sha256(payload)
        val dir = Files.createTempDirectory("xxt_mt_fb").toFile()
        try {
            val part = File(dir, "fb.apk.part")
            LocalRangeServer(payload, supportRange = false).use { srv ->
                val res = MultiThreadHttpDownloader.download(srv.url, part)
                assertFalse(res.usedMultiThread)
                assertEquals(1, res.initialThreads)
                assertEquals(expected, sha256(part.readBytes()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pauseResumeAndEtagChange_maintainsIntegrity() = runBlocking {
        val payloadV1 = randomBytes((4 * 1024 * 1024) + 888, seed = 505L)
        val shaV1 = sha256(payloadV1)
        val dir = Files.createTempDirectory("xxt_mt_resume").toFile()
        try {
            val part = File(dir, "resume.apk.part")
            LocalRangeServer(payloadV1, etag = "\"etag-1\"", throttleBytesPerSec = 220 * 1024).use { srv ->
                val handle = MultiThreadHttpDownloader.CancelHandle()
                try {
                    MultiThreadHttpDownloader.download(
                        url = srv.url,
                        partFile = part,
                        handle = handle,
                        onProgress = { p ->
                            if (p.downloadedBytes >= 512L * 1024L) {
                                handle.cancel()
                            }
                        },
                    )
                    fail("Expected CancellationException")
                } catch (_: CancellationException) {
                    // expected
                }
                assertTrue(part.isFile)
                assertTrue(MultiThreadHttpDownloader.metaFileFor(part).isFile)

                srv.throttleBytesPerSec = 0
                val res = MultiThreadHttpDownloader.download(srv.url, part, resume = true)
                assertEquals(shaV1, sha256(part.readBytes()))
                assertFalse(MultiThreadHttpDownloader.metaFileFor(part).exists())
                assertTrue(res.usedMultiThread)

                // Now test ETag change invalidation
                val part2 = File(dir, "etag2.apk.part")
                srv.throttleBytesPerSec = 220 * 1024
                val handle2 = MultiThreadHttpDownloader.CancelHandle()
                try {
                    MultiThreadHttpDownloader.download(
                        url = srv.url,
                        partFile = part2,
                        handle = handle2,
                        onProgress = { p ->
                            if (p.downloadedBytes >= 400L * 1024L) handle2.cancel()
                        },
                    )
                    fail("Expected CancellationException")
                } catch (_: CancellationException) {
                    // expected
                }
                val payloadV2 = randomBytes((4 * 1024 * 1024) + 888, seed = 606L)
                val shaV2 = sha256(payloadV2)
                srv.payload = payloadV2
                srv.etag = "\"etag-2\""
                srv.throttleBytesPerSec = 0
                MultiThreadHttpDownloader.download(srv.url, part2, resume = true)
                assertEquals(shaV2, sha256(part2.readBytes()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
