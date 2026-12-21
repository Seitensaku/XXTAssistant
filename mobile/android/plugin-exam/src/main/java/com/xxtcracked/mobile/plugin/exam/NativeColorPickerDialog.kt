package com.xxtcracked.mobile.plugin.exam

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

/**
 * Pure Android SDK HSV color picker dialog (zero third-party dependencies).
 */
object NativeColorPickerDialog {

    data class PickerTheme(
        val isDark: Boolean,
        val bgColor: Int,
        val cardStroke: Int,
        val titleColor: Int,
        val bodyColor: Int,
        val accentColor: Int,
    )

    private val QUICK_PRESETS = intArrayOf(
        ExamOverlayColorPrefs.DEFAULT_CHAOXING_BLUE, // 学习通蓝 #0199FE
        0xFF22C55E.toInt(), // 翠绿
        0xFF8B5CF6.toInt(), // 紫罗兰
        0xFFF59E0B.toInt(), // 琥珀黄
        0xFFEC4899.toInt(), // 玫粉
        0xFFFFFFFF.toInt(), // 纯白
    )

    class BubblePreviewView(context: Context) : View(context) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val checkPath = Path()

        var ringColor: Int = ExamOverlayColorPrefs.DEFAULT_CHAOXING_BLUE
            set(value) {
                field = value or 0xFF000000.toInt()
                invalidate()
            }
        var checkColor: Int = ExamOverlayColorPrefs.DEFAULT_CHAOXING_BLUE
            set(value) {
                field = value or 0xFF000000.toInt()
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            val strokeW = dpF(context, 2.6f)
            val radius = min(cx, cy) - strokeW / 2f - dpF(context, 1.5f)
            if (radius <= 0f) return

            ringPaint.strokeWidth = strokeW
            ringPaint.color = ringColor
            canvas.drawCircle(cx, cy, radius, ringPaint)

            checkPaint.strokeWidth = dpF(context, 2.3f)
            checkPaint.color = checkColor
            checkPath.reset()
            checkPath.moveTo(cx - radius * 0.42f, cy + radius * 0.02f)
            checkPath.lineTo(cx - radius * 0.10f, cy + radius * 0.34f)
            checkPath.lineTo(cx + radius * 0.44f, cy - radius * 0.28f)
            canvas.drawPath(checkPath, checkPaint)
        }
    }

    private class SatValPickerView(
        context: Context,
        private val onSatValChanged: (sat: Float, value: Float) -> Unit,
    ) : View(context) {
        private val huePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1f)
            color = 0x44888888
        }
        private val thumbOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 2.4f)
            color = Color.WHITE
        }
        private val thumbInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.2f)
            color = 0xAA000000.toInt()
        }
        private val rect = RectF()
        private var hue = 204f
        private var sat = 0.99f
        private var value = 1f
        private var lastW = 0f
        private var lastH = 0f

        fun setHsv(h: Float, s: Float, v: Float) {
            hue = h.coerceIn(0f, 360f)
            sat = s.coerceIn(0f, 1f)
            value = v.coerceIn(0f, 1f)
            rebuildShaders()
            invalidate()
        }

        private fun rebuildShaders() {
            if (lastW <= 0f || lastH <= 0f) return
            val pureHue = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
            huePaint.shader = LinearGradient(
                0f, 0f, lastW, 0f,
                Color.WHITE, pureHue, Shader.TileMode.CLAMP,
            )
            valPaint.shader = LinearGradient(
                0f, 0f, 0f, lastH,
                Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP,
            )
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            lastW = w.toFloat()
            lastH = h.toFloat()
            rect.set(0f, 0f, lastW, lastH)
            rebuildShaders()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val r = dpF(context, 12f)
            canvas.drawRoundRect(rect, r, r, huePaint)
            canvas.drawRoundRect(rect, r, r, valPaint)
            canvas.drawRoundRect(rect, r, r, borderPaint)

            val tx = (sat * lastW).coerceIn(0f, lastW)
            val ty = ((1f - value) * lastH).coerceIn(0f, lastH)
            val tr = dpF(context, 8f)
            canvas.drawCircle(tx, ty, tr, thumbOuterPaint)
            canvas.drawCircle(tx, ty, tr + dpF(context, 1.2f), thumbInnerPaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (lastW <= 0f || lastH <= 0f) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    sat = (event.x / lastW).coerceIn(0f, 1f)
                    value = (1f - (event.y / lastH)).coerceIn(0f, 1f)
                    invalidate()
                    onSatValChanged(sat, value)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    private class HueBarView(
        context: Context,
        private val onHueChanged: (hue: Float) -> Unit,
    ) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1f)
            color = 0x44888888
        }
        private val thumbOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 2.5f)
            color = Color.WHITE
        }
        private val thumbInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.2f)
            color = 0xAA000000.toInt()
        }
        private val rect = RectF()
        private var hue = 204f
        private var lastW = 0f
        private var lastH = 0f

        fun setHue(h: Float) {
            hue = h.coerceIn(0f, 360f)
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            lastW = w.toFloat()
            lastH = h.toFloat()
            val vPad = dpF(context, 4f)
            rect.set(0f, vPad, lastW, (lastH - vPad).coerceAtLeast(vPad))
            val stops = intArrayOf(
                Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN,
                Color.BLUE, Color.MAGENTA, Color.RED,
            )
            barPaint.shader = LinearGradient(
                0f, 0f, lastW, 0f,
                stops, null, Shader.TileMode.CLAMP,
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val r = rect.height() / 2f
            canvas.drawRoundRect(rect, r, r, barPaint)
            canvas.drawRoundRect(rect, r, r, borderPaint)

            val tx = ((hue / 360f) * lastW).coerceIn(dpF(context, 6f), (lastW - dpF(context, 6f)).coerceAtLeast(dpF(context, 6f)))
            val ty = lastH / 2f
            val tr = dpF(context, 10f)
            canvas.drawCircle(tx, ty, tr, thumbOuterPaint)
            canvas.drawCircle(tx, ty, tr + dpF(context, 1.2f), thumbInnerPaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (lastW <= 0f) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    hue = ((event.x / lastW) * 360f).coerceIn(0f, 360f)
                    invalidate()
                    onHueChanged(hue)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    fun show(
        context: Context,
        title: String,
        initialColor: Int,
        otherRingOrCheckColor: Int,
        editingRing: Boolean,
        theme: PickerTheme,
        onColorSelected: (Int) -> Unit,
    ) {
        val hsv = FloatArray(3)
        Color.colorToHSV(initialColor or 0xFF000000.toInt(), hsv)
        var currentColor = Color.HSVToColor(hsv)
        var updatingFromCode = false

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 14), dp(context, 18), dp(context, 10))
        }

        // Top row: Color swatch + bubble preview + editable #RRGGBB hex input
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val swatchView = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(context, 10f)
                setColor(currentColor)
                setStroke(dp(context, 1), theme.cardStroke)
            }
        }
        topRow.addView(swatchView, LinearLayout.LayoutParams(dp(context, 38), dp(context, 38)).apply {
            marginEnd = dp(context, 10)
        })

        val bubblePreview = BubblePreviewView(context).apply {
            ringColor = if (editingRing) currentColor else otherRingOrCheckColor
            checkColor = if (editingRing) otherRingOrCheckColor else currentColor
        }
        topRow.addView(bubblePreview, LinearLayout.LayoutParams(dp(context, 36), dp(context, 36)).apply {
            marginEnd = dp(context, 12)
        })

        val hexInput = EditText(context).apply {
            setText(ExamOverlayColorPrefs.formatHexRgb(currentColor))
            setTextColor(theme.titleColor)
            setHintTextColor(theme.bodyColor)
            hint = "#0199FE"
            textSize = 14f
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(7))
            setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8))
            background = GradientDrawable().apply {
                cornerRadius = dpF(context, 10f)
                setColor(if (theme.isDark) 0xFF252833.toInt() else 0xFFF1F5F9.toInt())
                setStroke(dp(context, 1), theme.cardStroke)
            }
        }
        topRow.addView(hexInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(topRow)

        val satValView = SatValPickerView(context) { s, v ->
            hsv[1] = s
            hsv[2] = v
            currentColor = Color.HSVToColor(hsv)
            (swatchView.background as? GradientDrawable)?.setColor(currentColor)
            if (editingRing) bubblePreview.ringColor = currentColor else bubblePreview.checkColor = currentColor
            updatingFromCode = true
            hexInput.setText(ExamOverlayColorPrefs.formatHexRgb(currentColor))
            hexInput.setSelection(hexInput.text.length)
            updatingFromCode = false
        }.apply {
            setHsv(hsv[0], hsv[1], hsv[2])
        }
        container.addView(satValView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(context, 190),
        ).apply {
            topMargin = dp(context, 14)
        })

        val hueBar = HueBarView(context) { h ->
            hsv[0] = h
            currentColor = Color.HSVToColor(hsv)
            satValView.setHsv(hsv[0], hsv[1], hsv[2])
            (swatchView.background as? GradientDrawable)?.setColor(currentColor)
            if (editingRing) bubblePreview.ringColor = currentColor else bubblePreview.checkColor = currentColor
            updatingFromCode = true
            hexInput.setText(ExamOverlayColorPrefs.formatHexRgb(currentColor))
            hexInput.setSelection(hexInput.text.length)
            updatingFromCode = false
        }.apply {
            setHue(hsv[0])
        }
        container.addView(hueBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(context, 28),
        ).apply {
            topMargin = dp(context, 12)
        })

        fun applyColorExternally(color: Int, updateHex: Boolean) {
            val opaque = color or 0xFF000000.toInt()
            Color.colorToHSV(opaque, hsv)
            currentColor = opaque
            satValView.setHsv(hsv[0], hsv[1], hsv[2])
            hueBar.setHue(hsv[0])
            (swatchView.background as? GradientDrawable)?.setColor(opaque)
            if (editingRing) bubblePreview.ringColor = opaque else bubblePreview.checkColor = opaque
            if (updateHex) {
                updatingFromCode = true
                hexInput.setText(ExamOverlayColorPrefs.formatHexRgb(opaque))
                hexInput.setSelection(hexInput.text.length)
                updatingFromCode = false
            }
        }

        hexInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (updatingFromCode) return
                val parsed = ExamOverlayColorPrefs.parseHexRgbOrNull(s?.toString().orEmpty()) ?: return
                applyColorExternally(parsed, updateHex = false)
            }
        })

        val presetLabel = TextView(context).apply {
            text = "快捷色板（首个为学习通蓝 #0199FE）"
            setTextColor(theme.bodyColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        container.addView(presetLabel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(context, 12)
        })

        val presetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for ((idx, presetColor) in QUICK_PRESETS.withIndex()) {
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(presetColor)
                    setStroke(dp(context, 1), theme.cardStroke)
                }
                setOnClickListener {
                    applyColorExternally(presetColor, updateHex = true)
                }
            }
            presetRow.addView(dot, LinearLayout.LayoutParams(dp(context, 30), dp(context, 30)).apply {
                if (idx > 0) marginStart = dp(context, 10)
            })
        }
        container.addView(presetRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(context, 8)
        })

        val dialogTheme = if (theme.isDark) {
            android.R.style.Theme_DeviceDefault_Dialog_Alert
        } else {
            android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        }
        AlertDialog.Builder(context, dialogTheme)
            .setTitle(title)
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                onColorSelected(currentColor or 0xFF000000.toInt())
            }
            .show()
    }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics,
        ).toInt()

    private fun dpF(context: Context, value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics,
        )
}
