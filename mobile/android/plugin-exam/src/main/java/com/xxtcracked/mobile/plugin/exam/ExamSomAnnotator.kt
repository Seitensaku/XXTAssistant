package com.xxtcracked.mobile.plugin.exam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object ExamSomAnnotator {

    private const val BOX_COLOR = 0xFFE53935.toInt()
    private const val LABEL_BG_COLOR = 0xFFE53935.toInt()
    private const val LABEL_TEXT_COLOR = Color.WHITE
    private const val JPEG_QUALITY = 82
    private const val MAX_ANNOTATED_SIDE = 1440

    fun annotateToJpegBase64(bitmap: Bitmap, nodes: List<UiNodeInfo>): String {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW <= 0 || srcH <= 0) return ""

        val downScale = min(1f, MAX_ANNOTATED_SIDE.toFloat() / max(srcW, srcH).toFloat())
        val annotated = if (downScale < 0.999f) {
            val targetW = (srcW * downScale).roundToInt().coerceAtLeast(1)
            val targetH = (srcH * downScale).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            if (scaled.config == Bitmap.Config.ARGB_8888 && scaled.isMutable) {
                scaled
            } else {
                scaled.copy(Bitmap.Config.ARGB_8888, true).also {
                    if (scaled !== bitmap) scaled.recycle()
                }
            }
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, true)
        } ?: return ""

        try {
            val canvas = Canvas(annotated)
            val widthF = annotated.width.toFloat()
            val heightF = annotated.height.toFloat()

            val geometry = ExamScreenCaptureHolder.lastGeometry
            val useMediaProjectionGeometry = geometry != null &&
                ExamScreenCaptureHolder.isReady() &&
                geometry.cropScreenWidth > 0f &&
                geometry.cropScreenHeight > 0f &&
                (srcW < geometry.screenWidth * 0.98f || srcH < geometry.screenHeight * 0.98f)

            val offsetX: Float
            val offsetY: Float
            val scaleX: Float
            val scaleY: Float
            if (useMediaProjectionGeometry && geometry != null) {
                offsetX = geometry.cropScreenLeft
                offsetY = geometry.cropScreenTop
                scaleX = widthF / geometry.cropScreenWidth
                scaleY = heightF / geometry.cropScreenHeight
            } else {
                // Full-screen AccessibilityService.takeScreenshot() aligns 1:1 with screen coordinates.
                offsetX = 0f
                offsetY = 0f
                scaleX = widthF / srcW.toFloat()
                scaleY = heightF / srcH.toFloat()
            }

            val strokeW = (widthF / 360f).coerceIn(2f, 5f)
            val textSizePx = (widthF / 34f).coerceIn(18f, 34f)
            val padH = textSizePx * 0.28f
            val padV = textSizePx * 0.16f

            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = BOX_COLOR
                strokeWidth = strokeW
            }

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = LABEL_BG_COLOR
            }

            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = LABEL_TEXT_COLOR
                textSize = textSizePx
                typeface = Typeface.DEFAULT_BOLD
            }

            val fontMetrics = textPaint.fontMetrics
            val textHeight = fontMetrics.descent - fontMetrics.ascent

            for (node in nodes) {
                val rawL = (node.left - offsetX) * scaleX
                val rawT = (node.top - offsetY) * scaleY
                val rawR = (node.right - offsetX) * scaleX
                val rawB = (node.bottom - offsetY) * scaleY

                if (rawR <= 0f || rawB <= 0f || rawL >= widthF || rawT >= heightF) {
                    continue
                }

                val l = rawL.coerceIn(0f, max(0f, widthF - 2f))
                val t = rawT.coerceIn(0f, max(0f, heightF - 2f))
                val r = rawR.coerceIn(min(widthF, l + 2f), widthF)
                val b = rawB.coerceIn(min(heightF, t + 2f), heightF)
                if (r - l < 4f || b - t < 4f) continue

                canvas.drawRect(l, t, r, b, boxPaint)

                val label = "[${node.id}]"
                val textWidth = textPaint.measureText(label)
                val badgeW = textWidth + padH * 2f
                val badgeH = textHeight + padV * 2f

                val badgeLeft = l.coerceIn(0f, max(0f, widthF - badgeW))
                val preferredTop = if (t >= badgeH + 2f) t - badgeH else t
                val badgeTop = preferredTop.coerceIn(0f, max(0f, heightF - badgeH))

                val badgeRect = RectF(
                    badgeLeft,
                    badgeTop,
                    badgeLeft + badgeW,
                    badgeTop + badgeH,
                )
                canvas.drawRoundRect(badgeRect, 4f, 4f, bgPaint)

                val textBaseline = badgeTop + padV - fontMetrics.ascent
                canvas.drawText(label, badgeLeft + padH, textBaseline, textPaint)
            }

            val baos = ByteArrayOutputStream(96 * 1024)
            annotated.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
            return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } finally {
            annotated.recycle()
        }
    }
}
