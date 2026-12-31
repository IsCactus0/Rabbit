package com.this_way_up.rabbit.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.this_way_up.rabbit.R

/**
 * Every icon the app uses, in one place: the design's Material Symbols, converted from the SVGs in the project's
 * icons folder into res/drawable (white; tint them in Compose).
 */
object Icons {
    val AppVersion: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.app_version_icon)
    val Archive: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.archive_icon)
    val Automatic: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.automatic_icon)
    val Barcode: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.barcode_icon)
    val Battery: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.battery_icon)
    val Blood: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.blood_icon)
    /** Breakfast meals. */
    val Breakfast: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.breakfast_icon)
    val Carrot: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.carrot_icon)
    val CheckboxSelected: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.checkbox_selected_icon)
    val CheckboxUnselected: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.checkbox_unselected_icon)
    val Database: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.database_icon)
    val Delete: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.delete_icon)
    /** Dinner meals. */
    val Dinner: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.dinner_icon)
    val Exercise: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.exercise_icon)
    val ExerciseCycling: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.exercise_cycling_icon)
    val ExerciseSwimming: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.exercise_swimming_icon)
    val Export: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.export_icon)
    val Fingerprint: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.fingerprint_icon)
    val Heart: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.heart_icon)
    /** Older history (not the History tab; see HistoryTab). */
    val History: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.history_icon)
    /** The History tab. */
    val HistoryTab: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.history_footer_icon)
    val Illness: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.illness_icon)
    /** The Insights tab. */
    val Insights: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.insights_icon)
    val Insulin: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.insulin_icon)
    val Intelligence: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.intelligence_icon)
    /** Medications and supplements. */
    val Medication: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.medication)
    val Ketones: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.ketones_icon)
    /** Lunch meals. */
    val Lunch: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.lunch_icon)
    val Vitals: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.vitals_icon)
    val Link: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.link_icon)
    /** Meals with no category, and meals in general. */
    val Meal: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.meal_icon)
    val MoodAngry: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.mood_angry_icon)
    val MoodCalm: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.mood_calm_icon)
    val MoodContent: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.mood_content_icon)
    val MoodFrustrated: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.mood_frustrated_icon)
    val MoodHappy: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.mood_happy_icon)
    val MoodNeutral: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.mood_neutral_icon)
    val MoodSad: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.mood_sad_icon)
    val MoodTired: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.mood_tired_icon)
    /** Previous day. */
    val NavigateLeft: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.navigate_left_icon)
    /** Next day. */
    val NavigateRight: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.navigate_right_icon)
    val Notes: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.notes_icon)
    /** Medical disclaimer. */
    val Notice: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.notice_icon)
    val Notifications: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.notifications_icon)
    /** The arrow on a card header that opens its full screen. */
    val OpenDetails: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.goto_icon)
    val Pinned: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.pinned_icon)
    val Privacy: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.privacy_icon)
    val RabbitApi: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.rabbit_api_icon)
    val Range: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.range_icon)
    /** The gear beside the date that opens Settings. */
    val Settings: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.settings_icon)
    val Scan: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.scan_icon)
    val Sleep: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.sleep_icon)
    /** Snacks, and foods in general (the Snacks tab, the Ingredients list). */
    val Snack: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.snack_icon)
    /** The Sources tab. */
    val Sources: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.sources_icon)
    val Steps: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.steps_icon)
    /** High glucose alert. */
    val SugarHigh: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.sugar_high_icon)
    /** Low glucose alert. */
    val SugarLow: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.sugar_low_icon)
    val Sync: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.sync_icon)
    /** The Today tab. */
    val Today: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.home_icon)
    val TrendingDown: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.trending_down_icon)
    val TrendingFlat: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.trending_flat_icon)
    val TrendingUp: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.trending_up_icon)
    val Units: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.units_icon)
    /** Back to top. */
    val Up: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.up_icon)
    /** Urgent low alert. */
    val Urgent: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.urgent_icon)
    val Water: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.water_icon)
    val WaterBottle: ImageVector
        @Composable get() = ImageVector.vectorResource(R.drawable.water_bottle_icon)
}
