package com.this_way_up.rabbit.ui.components

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.this_way_up.rabbit.events.EventType
import com.this_way_up.rabbit.events.Mood
import com.this_way_up.rabbit.events.TimelineEvent
import com.this_way_up.rabbit.events.TimelineKind
import com.this_way_up.rabbit.food.MealCategory
import com.this_way_up.rabbit.ui.theme.Icons
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve

val TimelineKind.icon: ImageVector
    @Composable get() = when (this) {
        TimelineKind.MEAL -> Icons.Meal
        TimelineKind.INSULIN -> Icons.Insulin
        TimelineKind.WATER -> Icons.WaterBottle
        TimelineKind.ACTIVITY -> Icons.Exercise
        TimelineKind.MEDICATION -> Icons.Medication
        TimelineKind.KETONES -> Icons.Ketones
        TimelineKind.MOOD -> Icons.MoodNeutral
        TimelineKind.ILLNESS -> Icons.Illness
        TimelineKind.NOTE -> Icons.Notes
        TimelineKind.SLEEP -> Icons.Sleep
    }

/** Each type's icon in the Log Event sheet's list: the same ones its timeline rows use. */
val EventType.icon: ImageVector
    @Composable get() = when (this) {
        EventType.MEAL -> Icons.Meal
        EventType.INSULIN -> Icons.Insulin
        EventType.WATER -> Icons.WaterBottle
        EventType.ACTIVITY -> Icons.Exercise
        EventType.MEDICATION -> Icons.Medication
        EventType.KETONES -> Icons.Ketones
        EventType.MOOD -> Icons.MoodNeutral
        EventType.ILLNESS -> Icons.Illness
        EventType.NOTE -> Icons.Notes
    }

/** A meal's icon by the category it was logged as; uncategorised meals keep the general meal icon. */
val MealCategory.icon: ImageVector
    @Composable get() = when (this) {
        MealCategory.MEAL -> Icons.Meal
        MealCategory.BREAKFAST -> Icons.Breakfast
        MealCategory.LUNCH -> Icons.Lunch
        MealCategory.DINNER -> Icons.Dinner
        MealCategory.SNACK -> Icons.Snack
    }

/** An event's own icon: its mood or meal category when it has one, otherwise its kind's. */
val TimelineEvent.icon: ImageVector
    @Composable get() = mood?.icon ?: mealCategory?.icon ?: kind.icon

val Mood.icon: ImageVector
    @Composable get() = when (this) {
        Mood.HAPPY -> Icons.MoodHappy
        Mood.CONTENT -> Icons.MoodContent
        Mood.CALM -> Icons.MoodCalm
        Mood.NEUTRAL -> Icons.MoodNeutral
        Mood.TIRED -> Icons.MoodTired
        Mood.SAD -> Icons.MoodSad
        Mood.FRUSTRATED -> Icons.MoodFrustrated
        Mood.ANGRY -> Icons.MoodAngry
    }

/** An event row as in Recent Events and Timeline: "Lunch • 45g carbs", "Manual meal entry.", "12:32". */
@Composable
fun TimelineRow(event: TimelineEvent, showDay: Boolean = false, onClick: (() -> Unit)? = null) {
    ListRow(
        event.icon,
        event.title.resolve(),
        event.subtitle.resolve(),
        modifier = if (onClick == null) Modifier
            else Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.action_open_item, event.title.resolve()), onClick = onClick),
        detail = event.detail?.resolve(),
        trailing = { RowValue(eventTime(event.time, showDay)) },
    )
}

/** "1:40", as in the design; with [showDay], "Wed 1:40" for days other than today. */
fun eventTime(time: Instant, showDay: Boolean, zone: ZoneId = ZoneId.systemDefault()): String {
    val local = time.atZone(zone)
    val pattern = if (showDay && local.toLocalDate() != LocalDate.now(zone)) "EEE h:mm" else "h:mm"
    return DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(local)
}
