package com.xxtcracked.mobile.plugin.exam

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight rolling file logger stored in app-private filesDir/exam_diag.log
 * so shade-dismissal and solver diagnostics survive Android logcat buffer rotation.
 */
object ExamDiagLog {

    private const val FILE_NAME = "exam_diag.log"
    private const val MAX_BYTES = 48 * 1024
    private const val KEEP_BYTES = 24 * 1024

    private val lock = Any()
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun d(context: Context?, tag: String, msg: String) {
        Log.d(tag, msg)
        append(context, "D", tag, msg)
    }

    fun w(context: Context?, tag: String, msg: String) {
        Log.w(tag, msg)
        append(context, "W", tag, msg)
    }

    private fun append(context: Context?, level: String, tag: String, msg: String) {
        val dir = context?.applicationContext?.filesDir ?: return
        synchronized(lock) {
            runCatching {
                val file = File(dir, FILE_NAME)
                if (file.exists() && file.length() > MAX_BYTES) {
                    val bytes = file.readBytes()
                    val tailStart = (bytes.size - KEEP_BYTES).coerceAtLeast(0)
                    file.writeBytes(bytes.copyOfRange(tailStart, bytes.size))
                }
                val ts = timeFmt.format(Date())
                file.appendText("$ts $level/$tag: $msg\n")
            }
        }
    }
}
