package com.this_way_up.rabbit.settings

import com.this_way_up.rabbit.notifications.CheckIns
import com.this_way_up.rabbit.data.remote.ServerUploadScheduler
import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import com.this_way_up.rabbit.notifications.Reminders
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.annotation.StringRes
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.food.SugarAlcoholAdjustment
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.text
import java.time.LocalTime
import java.util.Locale

/** mg/dL in one mmol/L of glucose. */
const val MGDL_PER_MMOL = 18.0182

/** How glucose is shown. Readings and targets are always stored in mmol/L and converted for display. */
enum class GlucoseUnit(@StringRes val label: Int) {
    MMOL(R.string.glucose_unit_mmol),
    MGDL(R.string.glucose_unit_mgdl),
    ;

    fun fromMmol(mmol: Double): Double = if (this == MMOL) mmol else mmol * MGDL_PER_MMOL
    fun toMmol(value: Double): Double = if (this == MMOL) value else value / MGDL_PER_MMOL

    /** "7.5" in mmol/L (one decimal place), "135" in mg/dL (whole numbers). */
    fun format(mmol: Double): String =
        if (this == MMOL) String.format(Locale.getDefault(), "%.1f", mmol)
        else String.format(Locale.getDefault(), "%.0f", fromMmol(mmol))

    /** "7.5 mmol/L". */
    fun withUnit(mmol: Double): UiText = text(R.string.glucose_value_with_unit, format(mmol), text(label))
}

/**
 * Everything on the Settings screen that Rabbit remembers. Glucose values are in mmol/L.
 * Quiet hours and the water and meal reminder times are fixed for now (see [QUIET_START] and [Reminders]).
 */
data class AppSettings(
    val targetLow: Double = DEFAULT_TARGET_LOW,
    val targetHigh: Double = DEFAULT_TARGET_HIGH,
    val stepGoal: Long = DEFAULT_STEP_GOAL,
    /** Daily water intake target, in millilitres. */
    val waterGoal: Long = DEFAULT_WATER_GOAL,
    val glucoseUnit: GlucoseUnit = GlucoseUnit.MMOL,
    val highAlert: Boolean = false,
    val lowAlert: Boolean = false,
    val rapidChangeAlert: Boolean = false,
    val quietHours: Boolean = false,
    val moodReminder: Boolean = false,
    val moodReminderTime: LocalTime = LocalTime.of(19, 0),
    val waterReminder: Boolean = false,
    val mealReminder: Boolean = false,
    /** A check-in a while after a meal with no insulin logged around it (CheckIns). */
    val insulinCheckIn: Boolean = false,
    /** A check-in a while after insulin with no meal logged around it. */
    val mealCheckIn: Boolean = false,
    /** The Rabbit server (Settings → Rabbit Server), e.g. https://rabbit.tailnet.ts.net. Empty until set. */
    val serverUrl: String = "",
    /** Sent as X-Rabbit-Key. Kept in Rabbit's private storage, which isn't backed up. */
    val serverKey: String = "",
    /** Upload in the background (after each sync, soon after logging, and hourly) once the server is set up. */
    val autoUpload: Boolean = true,
    /** Settings → Food: an adjusted carbohydrate shown beside the recorded one for foods with sugar alcohols. */
    val sugarAlcoholAdjustment: SugarAlcoholAdjustment = SugarAlcoholAdjustment.OFF,
) {
    val serverConfigured: Boolean get() = serverUrl.isNotBlank() && serverKey.isNotBlank()

    val targetRange: ClosedFloatingPointRange<Double> get() = targetLow..targetHigh

    val anyNotifications: Boolean
        get() = highAlert || lowAlert || rapidChangeAlert || moodReminder || waterReminder || mealReminder ||
            insulinCheckIn || mealCheckIn

    /** Whether [time] falls in quiet hours (when they're on), which silence every alert except urgent lows. */
    fun isQuiet(time: LocalTime): Boolean = quietHours && (time >= QUIET_START || time < QUIET_END)

    companion object {
        const val DEFAULT_TARGET_LOW = 3.9
        const val DEFAULT_TARGET_HIGH = 10.0
        const val DEFAULT_STEP_GOAL = 10_000L
        const val DEFAULT_WATER_GOAL = 2_000L
        const val WATER_GOAL_MIN = 250L
        const val WATER_GOAL_MAX = 6_000L
        /** Below this an alert always goes off, even in quiet hours or with Low Glucose turned off. */
        const val URGENT_LOW = 3.0
        val QUIET_START: LocalTime = LocalTime.of(22, 0)
        val QUIET_END: LocalTime = LocalTime.of(7, 0)

        /** Limits for the target range editor, in mmol/L. */
        const val TARGET_MIN = 3.0
        const val TARGET_MAX = 20.0
        const val STEP_GOAL_MIN = 500L
        const val STEP_GOAL_MAX = 100_000L
    }
}

/**
 * Saved settings, kept in SharedPreferences ("settings") and shared as a [StateFlow]. One instance per process.
 * Saving a change also reschedules the reminders it affects.
 */
class AppSettingsStore private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = state.asStateFlow()

    fun update(transform: (AppSettings) -> AppSettings) {
        val old: AppSettings
        val new: AppSettings
        synchronized(this) {
            old = state.value
            new = transform(old)
            if (new == old) return
            save(new)
            state.value = new
        }
        if (old.moodReminder != new.moodReminder || old.moodReminderTime != new.moodReminderTime ||
            old.waterReminder != new.waterReminder || old.mealReminder != new.mealReminder
        ) Reminders.schedule(context, new, replace = true)
        if (old.insulinCheckIn != new.insulinCheckIn || old.mealCheckIn != new.mealCheckIn) CheckIns.cancelDisabled(context, new)
        if (old.serverUrl != new.serverUrl || old.serverKey != new.serverKey || old.autoUpload != new.autoUpload) {
            ServerUploadScheduler.restore(context, new)
            ServerUploadScheduler.uploadSoon(context) // Catch up straight away with the new server or setting.
        }
    }

    private fun load(): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            targetLow = prefs.getFloat(TARGET_LOW, defaults.targetLow.toFloat()).toDouble().round1(),
            targetHigh = prefs.getFloat(TARGET_HIGH, defaults.targetHigh.toFloat()).toDouble().round1(),
            stepGoal = prefs.getLong(STEP_GOAL, defaults.stepGoal),
            waterGoal = prefs.getLong(WATER_GOAL, defaults.waterGoal),
            glucoseUnit = GlucoseUnit.entries.firstOrNull { it.name == prefs.getString(GLUCOSE_UNIT, null) } ?: defaults.glucoseUnit,
            highAlert = prefs.getBoolean(HIGH_ALERT, defaults.highAlert),
            lowAlert = prefs.getBoolean(LOW_ALERT, defaults.lowAlert),
            rapidChangeAlert = prefs.getBoolean(RAPID_ALERT, defaults.rapidChangeAlert),
            quietHours = prefs.getBoolean(QUIET_HOURS, defaults.quietHours),
            moodReminder = prefs.getBoolean(MOOD_REMINDER, defaults.moodReminder),
            moodReminderTime = LocalTime.ofSecondOfDay(
                prefs.getInt(MOOD_REMINDER_TIME, defaults.moodReminderTime.toSecondOfDay()).toLong().coerceIn(0, 86_399),
            ),
            waterReminder = prefs.getBoolean(WATER_REMINDER, defaults.waterReminder),
            mealReminder = prefs.getBoolean(MEAL_REMINDER, defaults.mealReminder),
            insulinCheckIn = prefs.getBoolean(INSULIN_CHECK_IN, defaults.insulinCheckIn),
            mealCheckIn = prefs.getBoolean(MEAL_CHECK_IN, defaults.mealCheckIn),
            serverUrl = prefs.getString(SERVER_URL, null) ?: defaults.serverUrl,
            serverKey = prefs.getString(SERVER_KEY, null) ?: defaults.serverKey,
            autoUpload = prefs.getBoolean(AUTO_UPLOAD, defaults.autoUpload),
            sugarAlcoholAdjustment = SugarAlcoholAdjustment.entries.firstOrNull { it.name == prefs.getString(SUGAR_ALCOHOLS, null) }
                ?: defaults.sugarAlcoholAdjustment,
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit()
            .putFloat(TARGET_LOW, s.targetLow.toFloat())
            .putFloat(TARGET_HIGH, s.targetHigh.toFloat())
            .putLong(STEP_GOAL, s.stepGoal)
            .putLong(WATER_GOAL, s.waterGoal)
            .putString(GLUCOSE_UNIT, s.glucoseUnit.name)
            .putBoolean(HIGH_ALERT, s.highAlert)
            .putBoolean(LOW_ALERT, s.lowAlert)
            .putBoolean(RAPID_ALERT, s.rapidChangeAlert)
            .putBoolean(QUIET_HOURS, s.quietHours)
            .putBoolean(MOOD_REMINDER, s.moodReminder)
            .putInt(MOOD_REMINDER_TIME, s.moodReminderTime.toSecondOfDay())
            .putBoolean(WATER_REMINDER, s.waterReminder)
            .putBoolean(MEAL_REMINDER, s.mealReminder)
            .putBoolean(INSULIN_CHECK_IN, s.insulinCheckIn)
            .putBoolean(MEAL_CHECK_IN, s.mealCheckIn)
            .putString(SERVER_URL, s.serverUrl)
            .putString(SERVER_KEY, s.serverKey)
            .putBoolean(AUTO_UPLOAD, s.autoUpload)
            .putString(SUGAR_ALCOHOLS, s.sugarAlcoholAdjustment.name)
            .apply()
    }

    companion object {
        private const val TARGET_LOW = "targetLow"
        private const val TARGET_HIGH = "targetHigh"
        private const val STEP_GOAL = "stepGoal"
        private const val WATER_GOAL = "waterGoal"
        private const val GLUCOSE_UNIT = "glucoseUnit"
        private const val HIGH_ALERT = "highAlert"
        private const val LOW_ALERT = "lowAlert"
        private const val RAPID_ALERT = "rapidChangeAlert"
        private const val QUIET_HOURS = "quietHours"
        private const val MOOD_REMINDER = "moodReminder"
        private const val MOOD_REMINDER_TIME = "moodReminderTime"
        private const val WATER_REMINDER = "waterReminder"
        private const val MEAL_REMINDER = "mealReminder"
        private const val INSULIN_CHECK_IN = "insulinCheckIn"
        private const val MEAL_CHECK_IN = "mealCheckIn"
        private const val SERVER_URL = "serverUrl"
        private const val SERVER_KEY = "serverKey"
        private const val AUTO_UPLOAD = "autoUpload"
        private const val SUGAR_ALCOHOLS = "sugarAlcoholAdjustment"

        @Volatile private var instance: AppSettingsStore? = null

        fun getInstance(context: Context): AppSettingsStore =
            instance ?: synchronized(this) {
                instance ?: AppSettingsStore(context.applicationContext).also { instance = it }
            }
    }
}

/** Floats don't hold 3.9 exactly; round back to the one decimal place the editor allows. */
private fun Double.round1(): Double = Math.round(this * 10.0) / 10.0

/** The saved settings, for screens that format glucose or draw the target range. Provided by MainActivity. */
val LocalAppSettings = compositionLocalOf { AppSettings() }
