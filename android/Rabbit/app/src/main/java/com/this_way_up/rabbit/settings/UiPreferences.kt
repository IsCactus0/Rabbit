package com.this_way_up.rabbit.settings

import android.content.Context

/**
 * The views you last picked (timescales, ranges, Readings vs Ranges, History's filter, Foods vs Saved meals), saved
 * in SharedPreferences ("ui") so they survive restarts. Stored by enum name: a renamed or removed option falls back
 * to its default.
 */
class UiPreferences private constructor(context: Context) {
    @PublishedApi internal val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    inline fun <reified E : Enum<E>> get(key: String, default: E): E =
        prefs.getString(key, null)?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

    fun put(key: String, value: Enum<*>) {
        prefs.edit().putString(key, value.name).apply()
    }

    fun flag(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    fun put(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    companion object {
        const val GLUCOSE_WINDOW = "homeGlucoseWindow"
        const val INSIGHTS_RANGE = "insightsRange"
        const val HEART_RATE_WINDOW = "insightsHeartRateWindow"
        const val HEART_RATE_VIEW = "insightsHeartRateView"
        const val HISTORY_FILTER = "historyFilter"
        const val SAVE_SCANNED_FOODS = "mealSaveScannedFoods"

        @Volatile private var instance: UiPreferences? = null
        fun getInstance(context: Context): UiPreferences =
            instance ?: synchronized(this) {
                instance ?: UiPreferences(context.applicationContext).also { instance = it }
            }
    }
}
