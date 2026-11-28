package com.this_way_up.rabbit.health

import androidx.annotation.StringRes
import androidx.health.connect.client.records.ExerciseSessionRecord
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.raw
import com.this_way_up.rabbit.text.text

/**
 * A readable name for a Health Connect exercise type ("Running", "Pool swim"). Types without a name here fall back
 * to the session's own title, then "Workout".
 */
fun exerciseLabel(exerciseType: Int, title: String? = null): UiText = when (exerciseType) {
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING -> text(R.string.exercise_running)
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> text(R.string.exercise_treadmill)
    ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> text(R.string.exercise_walking)
    ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> text(R.string.exercise_hiking)
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING -> text(R.string.exercise_cycling)
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> text(R.string.exercise_indoor_cycling)
    ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> text(R.string.exercise_pool_swim)
    ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> text(R.string.exercise_open_water_swim)
    ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING -> text(R.string.exercise_strength_training)
    ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> text(R.string.exercise_weightlifting)
    ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS -> text(R.string.exercise_calisthenics)
    ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> text(R.string.exercise_hiit)
    ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL -> text(R.string.exercise_elliptical)
    ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> text(R.string.exercise_rowing_machine)
    ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING -> text(R.string.exercise_stair_climbing)
    ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> text(R.string.exercise_yoga)
    ExerciseSessionRecord.EXERCISE_TYPE_PILATES -> text(R.string.exercise_pilates)
    ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING -> text(R.string.exercise_stretching)
    ExerciseSessionRecord.EXERCISE_TYPE_DANCING -> text(R.string.exercise_dancing)
    ExerciseSessionRecord.EXERCISE_TYPE_BOXING -> text(R.string.exercise_boxing)
    ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS -> text(R.string.exercise_martial_arts)
    ExerciseSessionRecord.EXERCISE_TYPE_TENNIS -> text(R.string.exercise_tennis)
    ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON -> text(R.string.exercise_badminton)
    ExerciseSessionRecord.EXERCISE_TYPE_SOCCER -> text(R.string.exercise_football)
    ExerciseSessionRecord.EXERCISE_TYPE_BASKETBALL -> text(R.string.exercise_basketball)
    ExerciseSessionRecord.EXERCISE_TYPE_GOLF -> text(R.string.exercise_golf)
    else -> title?.takeIf { it.isNotBlank() }?.let(::raw) ?: text(R.string.exercise_workout)
}

/** The Exercise card's groups (the v6 prototype's, with walking and running apart and swimming added), each with its own bar colour. */
enum class ExerciseCategory(
    @StringRes val label: Int,
    /** The Log Event sheet's short label. */
    @StringRes val shortLabel: Int,
) {
    /** Walks and hikes. */
    WALKING(R.string.exercise_group_walking, R.string.exercise_group_walking_short),
    /** Outdoor and treadmill runs. */
    RUNNING(R.string.exercise_group_running, R.string.exercise_group_running_short),
    CYCLING(R.string.exercise_group_cycling, R.string.exercise_group_cycling_short),
    /** Pool and open-water swims, both built-in workouts on the Galaxy Watch. */
    SWIMMING(R.string.exercise_group_swimming, R.string.exercise_group_swimming_short),
    STRENGTH(R.string.exercise_group_strength, R.string.exercise_group_strength_short),
    OTHER(R.string.exercise_group_other, R.string.exercise_group_other_short),
}

/**
 * The Health Connect exercise type an activity logged in Rabbit is saved as, so it lands in the same group on the
 * Exercise card. Swims are saved as pool swims.
 */
val ExerciseCategory.loggedExerciseType: Int
    get() = when (this) {
        ExerciseCategory.WALKING -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
        ExerciseCategory.RUNNING -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
        ExerciseCategory.CYCLING -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
        ExerciseCategory.SWIMMING -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
        ExerciseCategory.STRENGTH -> ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
        ExerciseCategory.OTHER -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
    }

fun exerciseCategory(exerciseType: Int): ExerciseCategory = when (exerciseType) {
    ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
    ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> ExerciseCategory.WALKING
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> ExerciseCategory.RUNNING
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> ExerciseCategory.CYCLING
    ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL,
    ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> ExerciseCategory.SWIMMING
    ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
    ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING,
    ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS -> ExerciseCategory.STRENGTH
    else -> ExerciseCategory.OTHER
}
