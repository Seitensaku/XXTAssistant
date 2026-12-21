package com.xxtcracked.mobile.plugin.exam

import android.content.Context
import android.graphics.Color

/**
 * Persists user-customized colors for the collapsed exam floating bubble.
 * Both ring and checkmark default to Learning Blue (#0199FE).
 */
object ExamOverlayColorPrefs {

    const val DEFAULT_CHAOXING_BLUE: Int = 0xFF0199FE.toInt()
    const val DEFAULT_CHAOXING_BLUE_HEX: String = "#0199FE"

    private const val PREFS_NAME = "exam_overlay_appearance_prefs"
    private const val KEY_RING_COLOR = "bubble_ring_color"
    private const val KEY_CHECK_COLOR = "bubble_check_color"

    fun getRingColor(context: Context): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getInt(KEY_RING_COLOR, DEFAULT_CHAOXING_BLUE)
        return raw or 0xFF000000.toInt()
    }

    fun getCheckColor(context: Context): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getInt(KEY_CHECK_COLOR, DEFAULT_CHAOXING_BLUE)
        return raw or 0xFF000000.toInt()
    }

    fun setRingColor(context: Context, color: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_RING_COLOR, color or 0xFF000000.toInt()).apply()
    }

    fun setCheckColor(context: Context, color: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_CHECK_COLOR, color or 0xFF000000.toInt()).apply()
    }

    fun resetToDefault(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt(KEY_RING_COLOR, DEFAULT_CHAOXING_BLUE)
            .putInt(KEY_CHECK_COLOR, DEFAULT_CHAOXING_BLUE)
            .apply()
    }

    fun formatHexRgb(color: Int): String {
        val rgb = color and 0x00FFFFFF
        return String.format("#%06X", rgb)
    }

    fun parseHexRgbOrNull(raw: String): Int? {
        val clean = raw.trim().removePrefix("#")
        if (clean.length != 6) return null
        if (!clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return runCatching { Color.parseColor("#$clean") or 0xFF000000.toInt() }.getOrNull()
    }
}
