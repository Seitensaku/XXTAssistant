package com.xxtcracked.mobile.plugin.exam

import android.content.Context

/**
 * Persistent preferences for the pure Android Live Updates exam assistant UI.
 */
object ExamLiveUpdatePrefs {

    enum class DensityPreset(
        val key: String,
        val label: String,
        val maxLines: Int,
    ) {
        COMPACT("compact", "3行", 3),
        STANDARD("standard", "4行 (推荐)", 4),
        RELAXED("relaxed", "6行", 6),
        ;

        companion object {
            fun fromKey(key: String?): DensityPreset =
                entries.firstOrNull { it.key == key } ?: STANDARD
        }
    }

    private const val PREFS_NAME = "exam_live_update_prefs"
    private const val KEY_DENSITY_PRESET = "density_preset"

    fun getDensityPreset(context: Context): DensityPreset {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return DensityPreset.fromKey(prefs.getString(KEY_DENSITY_PRESET, DensityPreset.STANDARD.key))
    }

    fun setDensityPreset(context: Context, preset: DensityPreset) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DENSITY_PRESET, preset.key)
            .apply()
    }
}
