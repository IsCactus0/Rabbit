package com.this_way_up.rabbit.ui.insights

import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import com.this_way_up.rabbit.settings.UiPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.events.EventType
import com.this_way_up.rabbit.events.distanceText
import com.this_way_up.rabbit.events.energyText
import com.this_way_up.rabbit.health.ExerciseCategory
import com.this_way_up.rabbit.events.IllnessEpisode
import com.this_way_up.rabbit.events.Mood
import com.this_way_up.rabbit.events.durationText
import com.this_way_up.rabbit.events.ketoneText
import com.this_way_up.rabbit.events.spanText
import com.this_way_up.rabbit.pump.PumpState
import com.this_way_up.rabbit.pump.amount
import com.this_way_up.rabbit.pump.insulinInsights
import com.this_way_up.rabbit.pump.unitsText
import com.this_way_up.rabbit.pump.untilText
import com.this_way_up.rabbit.settings.LocalAppSettings
import com.this_way_up.rabbit.ui.components.*
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.amountText
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import androidx.compose.ui.res.pluralStringResource
import androidx.annotation.StringRes
import android.content.res.Resources
import com.this_way_up.rabbit.text.UiText

/** Explore a Metric's chips, in card order; each index is its card's position below. */
private val METRICS = listOf(
    R.string.metric_glucose, R.string.metric_food, R.string.metric_insulin, R.string.metric_heart_rate, R.string.metric_sleep, R.string.metric_activity,
    R.string.metric_exercise, R.string.metric_water, R.string.metric_ketones, R.string.metric_mood, R.string.metric_illness,
)

// Card positions (the order they're laid out in, and METRICS' order).
private const val GLUCOSE_CARD = 0
private const val FOOD_CARD = 1
private const val INSULIN_CARD = 2 // Only with pump data.
private const val HEART_CARD = 3
private const val SLEEP_CARD = 4
private const val ACTIVITY_CARD = 5
private const val EXERCISE_CARD = 6
private const val WATER_CARD = 7
private const val KETONES_CARD = 8
private const val MOOD_CARD = 9
private const val ILLNESS_CARD = 10

/**
 * The Insights tab from the Figma "Insights" frame: the range chips, six figures, Explore a Metric (each chip
 * scrolls to its card), then a card per metric. Back to Top appears once you've scrolled down.
 */
@Composable
fun InsightsScreen(
    state: InsightsState,
    onSelectRange: (InsightsRange) -> Unit,
    /** The Food card's After Meals, from the server. */
    mealResponses: MealResponsesState,
    /** The Insulin card, from the pump's records on the server. */
    pump: PumpState,
    sessionExplorer: SessionExplorerState,
    onSelectSession: (String) -> Unit,
    onRefreshSessions: () -> Unit,
    onSelectHeartRateWindow: (HeartRateWindow) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    glucoseTrendsRequest: Int = 0,
    /** Opens the Log Event sheet on a type, from a card's log button. */
    onLogEvent: (EventType) -> Unit = {},
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val topInset = WindowInsets.statusBars.getTop(density)
    val cards = remember { HashMap<Int, LayoutCoordinates>() }
    fun Modifier.tracked(index: Int) = onGloballyPositioned { cards[index] = it }
    fun scrollTo(index: Int) {
        val card = cards[index]?.takeIf { it.isAttached } ?: return
        val target = scroll.value + card.positionInRoot().y - topInset - with(density) { 20.dp.toPx() }
        scope.launch { scroll.smoothScrollTo(target.roundToInt().coerceAtLeast(0), density.density) }
    }

    // Opened from the Home glucose card: once the tab has slid in, travel to Glucose Trends.
    LaunchedEffect(glucoseTrendsRequest) {
        if (glucoseTrendsRequest > 0) {
            delay(RabbitMotion.NAV.toLong())
            scrollTo(GLUCOSE_CARD)
        }
    }

    Box(modifier.fillMaxSize()) {
        RabbitScreen(stringResource(R.string.screen_insights), state.today, onOpenSettings = onOpenSettings, scrollState = scroll) {
            ChoiceChips(InsightsRange.entries, state.range, { stringResource(it.label) }, onSelectRange)

            Tiles(state, onOpen = { scrollTo(it) })

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.insights_explore), style = RabbitType.SectionLabel, color = RabbitColors.ForegroundPrimary)
                val shown = METRICS.indices.filter { it != INSULIN_CARD || pump.dailyTotals.isNotEmpty() }
                LinkChips(shown.map { stringResource(METRICS[it]) }, onClick = { scrollTo(shown[it]) })
            }

            GlucoseTrendsCard(state, Modifier.tracked(GLUCOSE_CARD))
            FoodCard(state, mealResponses, onLog = { onLogEvent(EventType.MEAL) }, Modifier.tracked(FOOD_CARD))
            if (pump.dailyTotals.isNotEmpty()) InsulinCard(state, pump, Modifier.tracked(INSULIN_CARD))
            SessionExplorerCard(sessionExplorer, onSelectSession, onRefreshSessions)
            HeartRateCard(state, onSelectHeartRateWindow, Modifier.tracked(HEART_CARD))
            SleepCard(state, Modifier.tracked(SLEEP_CARD))
            ActivityCard(state, Modifier.tracked(ACTIVITY_CARD))
            ExerciseCard(state, onLog = { onLogEvent(EventType.ACTIVITY) }, Modifier.tracked(EXERCISE_CARD))
            WaterCard(state, onLog = { onLogEvent(EventType.WATER) }, Modifier.tracked(WATER_CARD))
            KetonesCard(state, onLog = { onLogEvent(EventType.KETONES) }, Modifier.tracked(KETONES_CARD))
            MoodCard(state, onLog = { onLogEvent(EventType.MOOD) }, Modifier.tracked(MOOD_CARD))
            IllnessCard(state, onLog = { onLogEvent(EventType.ILLNESS) }, Modifier.tracked(ILLNESS_CARD))
        }

        val showBackToTop by remember { derivedStateOf { scroll.value > 1_200 } }
        AnimatedVisibility(
            showBackToTop,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 20.dp, bottom = LocalFooterHeight.current + 20.dp),
        ) {
            BackToTop { scope.launch { scroll.smoothScrollTo(0, density.density) } }
        }
    }
}

/** A top tile: its figure, two-line caption, and the card it opens. */
private class Tile(val value: String, val caption: String, val card: Int)

/**
 * The six white tiles in two columns, 20 dp apart: the big figure and its two-line caption. Tapping one travels
 * to its card further down ([onOpen] with the card's position), like the Explore a Metric chips.
 */
@Composable
private fun Tiles(state: InsightsState, onOpen: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TileRow(
            Tile(state.glucose.inRange?.let(::percent) ?: "—", stringResource(R.string.insights_tile_in_range), GLUCOSE_CARD),
            Tile(state.averageSleep?.let { durationText(it).resolve() } ?: "—", stringResource(R.string.insights_tile_sleep), SLEEP_CARD),
            onOpen,
        )
        TileRow(
            Tile(state.averageSteps?.let { shortSteps(LocalResources.current, it) } ?: "—", stringResource(R.string.insights_tile_steps), ACTIVITY_CARD),
            Tile(state.glucose.average?.let(LocalAppSettings.current.glucoseUnit::format) ?: "—",
                stringResource(R.string.insights_tile_average_glucose, stringResource(LocalAppSettings.current.glucoseUnit.label)), GLUCOSE_CARD),
            onOpen,
        )
        TileRow(
            Tile(state.averageHeartRate?.toString() ?: "—", stringResource(R.string.insights_tile_heart_rate), HEART_CARD),
            Tile(state.events.latestKetone?.let { ketoneText(it.value) } ?: "—", stringResource(R.string.insights_tile_ketones), KETONES_CARD),
            onOpen,
        )
    }
}

@Composable
private fun TileRow(first: Tile, second: Tile, onOpen: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        for (tile in listOf(first, second)) {
            val value = tile.value
            val caption = tile.caption
            val interaction = remember { MutableInteractionSource() }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pressScale(interaction)
                    .clip(RabbitShapes.Card)
                    .background(RabbitColors.BackgroundSecondary)
                    .clickable(interactionSource = interaction, indication = null, role = Role.Button,
                        onClickLabel = stringResource(R.string.action_open_item, stringResource(METRICS[tile.card]))) { onOpen(tile.card) }
                    .padding(horizontal = 10.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(value, style = RabbitType.InsightValue, color = RabbitColors.ForegroundSecondary, maxLines = 1)
                Text(caption, style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey, textAlign = TextAlign.Center)
            }
        }
    }
}

/**
 * A metric card: 20 dp padding, 10 dp between items, and the header block (icon, title, grey subtitle). With
 * [onLog], a small black log button (the Home screen's sticky-notes icon) sits in the top right corner.
 */
@Composable
internal fun MetricCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onLog: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RabbitShapes.Card)
            .background(RabbitColors.BackgroundSecondary)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f).padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.height(30.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, contentDescription = null, tint = RabbitColors.ForegroundSecondary, modifier = Modifier.size(20.dp))
                    Text(title, style = RabbitType.CardLabel, color = RabbitColors.ForegroundSecondary)
                }
                Text(subtitle, style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey)
            }
            if (onLog != null) LogButton(title, onLog)
        }
        content()
    }
}

/**
 * The card's headline figure ("8.4k", "62bpm") and its caption. Figma's "Average" frames pad 10 dp at the sides
 * only; Glucose and Heart Rate wrap theirs in a row with 10 dp above and below.
 */
@Composable
private fun Figure(value: String, caption: String, unit: String? = null, small: Boolean = false, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 10.dp)) {
        Row {
            Text(value, style = if (small) RabbitType.InsightValueSmall else RabbitType.InsightValue,
                color = RabbitColors.ForegroundSecondary, modifier = Modifier.alignByBaseline())
            if (unit != null) {
                Text(unit, style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.alignByBaseline())
            }
        }
        Text(caption, style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey)
    }
}

/** A card's log button: 36 dp, black with the white sticky-notes icon, 10 dp corners. */
@Composable
private fun LogButton(card: String, onClick: () -> Unit) {
    val label = stringResource(R.string.insights_log_metric, card.lowercase())
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .padding(top = 6.dp)
            .size(36.dp)
            .pressScale(interaction)
            .clip(RabbitShapes.Small)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button,
                onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Notes, contentDescription = label, tint = RabbitColors.ForegroundLightGrey, modifier = Modifier.size(20.dp))
    }
}

/**
 * The grey summary under a chart: a day and its value, an optional note, [rows] (e.g. that day's workouts or
 * drinks), then up to three figures with labels.
 */
@Composable
private fun Summary(
    day: String,
    value: String,
    figures: List<Pair<String, String>> = emptyList(),
    note: String? = null,
    rows: List<Pair<String, String>> = emptyList(),
) {
    ChartPanel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(day, style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary, modifier = Modifier.weight(1f))
            Text(value, style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey, textAlign = TextAlign.End)
        }
        if (!note.isNullOrBlank()) {
            Text(stringResource(R.string.insights_quoted_note, note), style = RabbitType.CardCaption, color = RabbitColors.ForegroundDarkGrey)
        }
        if (rows.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, detail) in rows) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(label, style = RabbitType.CardCaption, color = RabbitColors.ForegroundDarkGrey, modifier = Modifier.weight(1f))
                        Text(detail, style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary, textAlign = TextAlign.End)
                    }
                }
            }
        }
        if (figures.isNotEmpty()) {
            Row(Modifier.fillMaxWidth()) {
                for ((figure, label) in figures) {
                    Column(Modifier.weight(1f)) {
                        Text(figure, style = RabbitType.SummaryValue, color = RabbitColors.ForegroundSecondary)
                        Text(label, style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey)
                    }
                }
            }
        }
    }
}

/** "82%": a 0–1 share as a whole percentage. */
private fun percent(share: Double): String = "${(share * 100).roundToInt()}%"

/**
 * Glucose Trends: the period's average and variability, each day's lowest-to-highest range with its average
 * (selecting a day shows its figures), and how the period's time splits below, within and above the target range.
 * Colours only tell the three apart; none of them means good or bad.
 */
@Composable
private fun GlucoseTrendsCard(state: InsightsState, modifier: Modifier) {
    val unit = LocalAppSettings.current.glucoseUnit
    val g = state.glucose
    var selected by remember(state.range, g.days.size) { mutableStateOf<Int?>(null) }
    val shown = selected ?: g.days.indexOfLast { it.average != null }.takeIf { it >= 0 }
    MetricCard(Icons.Vitals, stringResource(R.string.glucose_trends), stringResource(R.string.glucose_trends_subtitle), modifier) {
        Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
            Figure(g.average?.let(unit::format) ?: "—", stringResource(R.string.glucose_period_average), unit = stringResource(unit.label))
            Figure(g.variability?.let { "${it.roundToInt()}%" } ?: "—", stringResource(R.string.glucose_variability), small = true)
        }
        if (g.average == null) {
            EmptyChart(
                if (state.glucoseConfigured) stringResource(R.string.glucose_trends_empty)
                else stringResource(R.string.glucose_trends_set_up),
                176.dp)
        } else {
            val shownValues = g.days.flatMap { listOfNotNull(it.minimum, it.maximum) }
            val low = unit.fromMmol(minOf(shownValues.min(), state.targetLow)).toFloat()
            val high = unit.fromMmol(maxOf(shownValues.max(), state.targetHigh)).toFloat()
            ChartPanel {
                RangeBarChart(
                    g.days.map { d -> if (d.minimum != null && d.maximum != null) unit.fromMmol(d.minimum).toFloat() to unit.fromMmol(d.maximum).toFloat() else null },
                    g.days.map { d -> d.average?.let { unit.fromMmol(it).toFloat() } },
                    dayLabels(g.days.map { it.date }),
                    ChartAxis.nice(low, high),
                    { v -> unit.format(unit.toMmol(v.toDouble())) },
                    Modifier.height(176.dp),
                    selected = shown, onSelect = { selected = it },
                    revealKey = listOf(LocalPageEnterKey.current, state.range), revealDelay = 0,
                )
            }
        }
        val day = shown?.let { g.days.getOrNull(it) }
        Summary(
            day?.let { dayLabel(it.date) } ?: dayLabel(state.today),
            day?.average?.let { unit.withUnit(it).resolve() } ?: stringResource(R.string.glucose_value_with_unit, "—", stringResource(unit.label)),
            listOf(
                (day?.minimum?.let(unit::format) ?: "—") to stringResource(R.string.summary_lowest_period),
                (day?.maximum?.let(unit::format) ?: "—") to stringResource(R.string.summary_highest_period),
                (day?.inRange?.let(::percent) ?: "—") to stringResource(R.string.summary_in_range),
            ),
        )
        Text(stringResource(R.string.glucose_distribution), style = RabbitType.CardLabel, color = RabbitColors.ForegroundSecondary,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(vertical = 10.dp))
        val parts = listOfNotNull(
            g.below?.takeIf { it > 0 }?.let { it to RabbitColors.AccentSecondary },
            g.inRange?.takeIf { it > 0 }?.let { it to RabbitColors.BackgroundPrimary },
            g.above?.takeIf { it > 0 }?.let { it to RabbitColors.AccentPrimary },
        )
        val distribution = if (g.inRange == null) stringResource(R.string.glucose_distribution_empty)
            else stringResource(R.string.glucose_distribution_description, percent(g.below ?: 0.0), percent(g.inRange),
                percent(g.above ?: 0.0), unit.withUnit(state.targetLow).resolve(), unit.withUnit(state.targetHigh).resolve())
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
                .height(15.dp)
                .clip(RabbitShapes.Pill)
                .background(RabbitColors.ForegroundLightGrey)
                .semantics {
                    contentDescription = distribution
                },
        ) {
            for ((share, colour) in parts) Box(Modifier.weight(share.toFloat()).fillMaxHeight().background(colour))
        }
        Row(Modifier.fillMaxWidth().padding(10.dp)) {
            Text(stringResource(R.string.glucose_below, g.below?.let(::percent) ?: "—"), style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.glucose_in_range, g.inRange?.let(::percent) ?: "—"), style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.glucose_above, g.above?.let(::percent) ?: "—"), style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        Text(stringResource(R.string.glucose_target_from_settings, unit.format(state.targetLow), unit.withUnit(state.targetHigh).resolve()),
            style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey,
            modifier = Modifier.padding(horizontal = 10.dp))
    }
}

/**
 * Food: carbohydrate from logged meals by day (selecting a day lists its meals), from the phone so it works offline.
 * Then glucose after the day's meals, from the server's session analysis (foods logged close together count as one
 * meal): pick one to see its readings for 3 hours from its first food, the glucose before, the highest after and how
 * long that took. These are what the readings show, not the meal's effect on its own (insulin, activity and other
 * meals play a part), so nothing here is coloured as good or bad.
 */
@Composable
private fun FoodCard(state: InsightsState, mealResponses: MealResponsesState, onLog: () -> Unit, modifier: Modifier) {
    val unit = LocalAppSettings.current.glucoseUnit
    val zone = ZoneId.systemDefault()
    val time = remember { DateTimeFormatter.ofPattern("H:mm") }
    val res = LocalResources.current
    val food = state.food
    val days = food.days
    var selectedDay by remember(state.range, days.size) { mutableStateOf<Int?>(null) }
    // The latest day with meals, until one is picked.
    val shownDay = (selectedDay ?: days.indexOfLast { it.meals.isNotEmpty() }.takeIf { it >= 0 } ?: days.lastIndex)
        .takeIf { it in days.indices }
    val day = shownDay?.let { days[it] }
    MetricCard(Icons.Meal, stringResource(R.string.food_title), stringResource(R.string.food_subtitle), modifier, onLog = onLog) {
        Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
            Figure(food.averageCarbohydrate?.let { Math.round(it).toString() } ?: "—", stringResource(R.string.food_average_carbohydrate),
                unit = stringResource(R.string.food_unit_grams))
            Figure(food.meals.toString(), stringResource(R.string.food_meals_caption), small = true)
        }
        if (food.meals == 0) {
            EmptyChart(stringResource(R.string.food_empty), 235.dp)
        } else {
            val bars = days.map { d -> listOfNotNull(d.carbohydrate?.takeIf { it > 0 }?.let { BarSegment(it.toFloat(), RabbitColors.BackgroundPrimary) }) }
            val most = days.maxOf { it.carbohydrate ?: 0.0 }.toFloat()
            val axis = ChartAxis.nice(0f, maxOf(most, 50f))
            ChartPanel(padding = PaddingValues(horizontal = 21.dp, vertical = 20.dp)) {
                BarChart(bars, dayLabels(days.map { it.date }), axis, { res.getString(R.string.nutrient_amount_grams, it.roundToInt().toString()) },
                    Modifier.height(215.dp), selected = shownDay, onSelect = { selectedDay = it }, selection = BarSelection.Fade, markEmpty = true,
                    revealKey = listOf(LocalPageEnterKey.current, state.range), revealDelay = RabbitMotion.CHART_STAGGER)
            }
        }
        val dayMeals = day?.meals.orEmpty()
        Summary(
            day?.let { dayLabel(it.date) } ?: dayLabel(state.today),
            if (day == null || dayMeals.isEmpty()) stringResource(R.string.food_none)
            else stringResource(R.string.food_day_carbohydrate,
                amountText(day.carbohydrate ?: 0.0, Nutrient.CARBOHYDRATE, day.carbohydrateIncomplete)!!.resolve()),
            figures = listOf(
                stringResource(R.string.insights_fraction, days.count { it.meals.isNotEmpty() }, days.size) to stringResource(R.string.food_days_with),
                (food.averageCaffeine?.let { amountText(it, Nutrient.CAFFEINE)!!.resolve() } ?: "—") to stringResource(R.string.food_average_caffeine),
                dayMeals.size.toString() to stringResource(R.string.food_meals_that_day),
            ),
            rows = dayMeals.map { m ->
                time.format(m.time.atZone(zone)) + UiText.SEPARATOR + m.title.resolve() to
                    listOfNotNull(
                        amountText(m.carbohydrate, Nutrient.CARBOHYDRATE, m.carbohydrateIncomplete)?.resolve()
                            ?: stringResource(R.string.food_carbohydrate_unknown),
                        m.caffeine?.let { amountText(it, Nutrient.CAFFEINE, m.caffeineIncomplete)!!.resolve() },
                    ).joinToString(UiText.SEPARATOR)
            },
        )

        Text(stringResource(R.string.food_after_meals), style = RabbitType.CardLabel, color = RabbitColors.ForegroundSecondary,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(vertical = 10.dp))
        // Worked out by the server; the phone only keeps the meals that began on the range's days.
        val after = remember(mealResponses.comparison, days) {
            mealResponses.comparison?.let { afterMeals(it, days.map { d -> d.date }, Instant.now(), zone) }
        }
        val responses = after?.responses.orEmpty().filter { day != null && it.start.atZone(zone).toLocalDate() == day.date }
        var selectedMeal by remember(day?.date, responses.size) { mutableStateOf<Int?>(null) }
        // The day's latest meal with readings either side, until one is picked.
        val shownMeal = (selectedMeal ?: responses.indexOfLast { it.status == ResponseStatus.COMPLETE }.takeIf { it >= 0 } ?: responses.lastIndex)
            .takeIf { it in responses.indices }
        val response = shownMeal?.let { responses[it] }
        // The chart's points: the 5-minute steps with a value (minutes after the first food to mmol/L).
        val curve = response?.curve.orEmpty().mapNotNull { (minute, mmol) -> mmol?.let { minute to it } }
        var selectedPoint by remember(response?.session?.sessionID) { mutableStateOf<Int?>(null) }
        when {
            !mealResponses.configured -> EmptyChart(stringResource(R.string.food_after_set_up), 200.dp)
            after == null -> EmptyChart(stringResource(when (mealResponses.error) {
                null -> R.string.food_after_loading
                MealResponsesError.KEY -> R.string.food_after_key
                MealResponsesError.UNAVAILABLE -> R.string.food_after_unavailable
                MealResponsesError.FAILED -> R.string.food_after_failed
            }), 200.dp)
            // Meals on the phone that the server doesn't have yet (not uploaded), or none at all.
            response == null -> EmptyChart(stringResource(if (dayMeals.isEmpty()) R.string.food_after_none else R.string.food_after_not_uploaded), 200.dp)
            curve.size < 2 -> EmptyChart(
                stringResource(if (response.status == ResponseStatus.IN_PROGRESS) R.string.food_after_in_progress else R.string.food_after_no_readings),
                200.dp)
            else -> {
                val span = AFTER_MINUTES.toFloat()
                val points = curve.map { (minute, mmol) -> minute / span to unit.fromMmol(mmol).toFloat() }
                // A gap in the readings stays a gap.
                val breaks = curve.indices.filter { it > 0 && curve[it].first - curve[it - 1].first > 5 }.toSet()
                val values = curve.map { it.second }
                val axis = ChartAxis.nice(unit.fromMmol(values.min()).toFloat(), unit.fromMmol(values.max()).toFloat())
                val peakIndex = curve.indices.maxByOrNull { curve[it].second }
                val labels = listOf(
                    0f to stringResource(R.string.food_axis_meal),
                    60 / span to stringResource(R.string.food_axis_hours, 1),
                    120 / span to stringResource(R.string.food_axis_hours, 2),
                    1f to stringResource(R.string.food_axis_hours, 3),
                )
                ChartPanel {
                    LineChart(points, labels, axis, { v -> unit.format(unit.toMmol(v.toDouble())) }, Modifier.height(200.dp),
                        selected = selectedPoint ?: peakIndex, onSelect = { selectedPoint = it },
                        revealKey = listOf(LocalPageEnterKey.current, response.session.sessionID), revealDelay = 0, breaks = breaks)
                }
            }
        }
        if (response != null) {
            // A point picked on the chart: its glucose and how long after the first food it was.
            val point = selectedPoint?.let { curve.getOrNull(it) }
            Summary(
                time.format(response.start.atZone(zone)) + UiText.SEPARATOR + response.session.name,
                when {
                    point != null -> stringResource(R.string.food_after_point, unit.withUnit(point.second).resolve(), offsetText(point.first.toFloat()))
                    response.status == ResponseStatus.IN_PROGRESS -> stringResource(R.string.food_after_in_progress_short)
                    response.status == ResponseStatus.NOT_ENOUGH_READINGS -> stringResource(R.string.food_after_no_readings_short)
                    response.rise != null && response.timeToPeak != null ->
                        stringResource(R.string.food_after_value, riseText(unit, response.rise), stringResource(unit.label), durationText(response.timeToPeak!!).resolve())
                    else -> stringResource(R.string.food_after_no_readings_short)
                },
                figures = listOf(
                    (response.baseline?.let(unit::format) ?: "—") to stringResource(R.string.food_before),
                    (response.peak?.let(unit::format) ?: "—") to stringResource(R.string.food_highest),
                    (response.timeToPeak?.let { durationText(it).resolve() } ?: "—") to stringResource(R.string.food_time_to_highest),
                ),
                rows = listOfNotNull(response.nextMealAfter?.let {
                    stringResource(R.string.food_after_overlap, durationText(it).resolve()) to ""
                }),
            )
            if (responses.size > 1) MealPicker(responses, shownMeal, unit, time, zone) { selectedMeal = it }
        }
        Summary(
            stringResource(R.string.food_after_period),
            stringResource(R.string.food_period_meals, after?.withGlucose ?: 0, after?.meals ?: 0),
            figures = listOf(
                (after?.typicalRise?.let { riseText(unit, it) } ?: "—") to stringResource(R.string.food_typical_rise),
                (after?.typicalTimeToPeak?.let { durationText(it).resolve() } ?: "—") to stringResource(R.string.food_typical_time),
            ),
        )
        CardNote(stringResource(R.string.food_note))
    }
}

/**
 * Insulin from the pump: each whole day's basal and bolus units, as Glooko calculated them. Selecting a day shows its
 * figures. In automated mode only daily totals are known, so there's nothing here about when basal was given.
 */
@Composable
private fun InsulinCard(state: InsightsState, pump: PumpState, modifier: Modifier) {
    val insulin = remember(pump.dailyTotals, state.days) { insulinInsights(pump.dailyTotals, state.days.map { it.date }) }
    var selected by remember(state.range, insulin.days.size) { mutableStateOf<Int?>(null) }
    val shown = (selected ?: insulin.days.indexOfLast { it.total != null }).takeIf { it in insulin.days.indices }
    MetricCard(Icons.Insulin, stringResource(R.string.insulin_title), stringResource(R.string.insulin_subtitle), modifier) {
        Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
            Figure(insulin.averageTotal?.let { amount(it, 1) } ?: "—", stringResource(R.string.insulin_average_total), unit = stringResource(R.string.insulin_unit))
            Figure(insulin.averageBasal?.let { amount(it, 1) } ?: "—", stringResource(R.string.insulin_average_basal), small = true)
            Figure(insulin.averageBolus?.let { amount(it, 1) } ?: "—", stringResource(R.string.insulin_average_bolus), small = true)
        }
        if (insulin.daysWithTotals == 0) {
            EmptyChart(stringResource(R.string.insulin_empty), 235.dp)
        } else {
            val bars = insulin.days.map { day ->
                when {
                    day.total == null -> emptyList()
                    day.basal != null && day.bolus != null -> listOf(
                        BarSegment(day.basal.toFloat(), RabbitColors.BackgroundPrimary),
                        BarSegment(day.bolus.toFloat(), RabbitColors.AccentPrimary),
                    )
                    // A total without its split.
                    else -> listOf(BarSegment(day.total.toFloat(), RabbitColors.ForegroundMiddleGrey))
                }
            }
            val axis = ChartAxis.nice(0f, maxOf(insulin.days.maxOf { it.total ?: 0.0 }.toFloat(), 1f))
            ChartPanel(padding = PaddingValues(horizontal = 21.dp, vertical = 20.dp)) {
                BarChart(bars, dayLabels(insulin.days.map { it.date }), axis, { amount(it.toDouble(), 1) }, Modifier.height(215.dp),
                    selected = shown, onSelect = { selected = it }, selection = BarSelection.Fade, markEmpty = true,
                    revealKey = listOf(LocalPageEnterKey.current, state.range), revealDelay = RabbitMotion.CHART_STAGGER)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                ChartKey(RabbitColors.BackgroundPrimary, stringResource(R.string.insulin_basal))
                ChartKey(RabbitColors.AccentPrimary, stringResource(R.string.insulin_bolus))
            }
        }
        val day = shown?.let { insulin.days[it] }
        Summary(
            dayLabel(day?.date ?: state.today),
            day?.total?.let { unitsText(it).resolve() } ?: stringResource(R.string.insulin_no_total),
            listOf(
                (day?.basal?.let { amount(it, 2) } ?: "—") to stringResource(R.string.insulin_basal),
                (day?.bolus?.let { amount(it, 2) } ?: "—") to stringResource(R.string.insulin_bolus),
                stringResource(R.string.insights_fraction, insulin.daysWithTotals, insulin.days.size) to stringResource(R.string.insulin_days_with),
            ),
        )
        pump.dataUntil?.let { CardNote(stringResource(R.string.pump_data_until, untilText(it, state.today))) }
        CardNote(stringResource(R.string.insulin_note))
    }
}

/** The selected day's meals, to pick which one the after-meal chart shows; each with its rise and time to the highest. */
@Composable
private fun MealPicker(
    responses: List<SessionResponse>,
    selected: Int?,
    unit: com.this_way_up.rabbit.settings.GlucoseUnit,
    time: DateTimeFormatter,
    zone: ZoneId,
    onSelect: (Int) -> Unit,
) {
    ChartPanel(padding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)) {
        Column {
            responses.forEachIndexed { i, r ->
                val isSelected = i == selected
                val detail = when (r.status) {
                    ResponseStatus.COMPLETE -> listOfNotNull(r.rise?.let { riseText(unit, it) }, r.timeToPeak?.let { durationText(it).resolve() })
                        .joinToString(UiText.SEPARATOR)
                    ResponseStatus.IN_PROGRESS -> stringResource(R.string.food_after_in_progress_short)
                    ResponseStatus.NOT_ENOUGH_READINGS -> stringResource(R.string.food_after_no_readings_short)
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.food_show_meal)) { onSelect(i) }
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(time.format(r.start.atZone(zone)) + UiText.SEPARATOR + r.session.name,
                        style = RabbitType.CardCaption,
                        color = if (isSelected) RabbitColors.ForegroundSecondary else RabbitColors.ForegroundDarkGrey,
                        modifier = Modifier.weight(1f))
                    Text(detail, style = RabbitType.CardCaption,
                        color = if (isSelected) RabbitColors.ForegroundSecondary else RabbitColors.ForegroundMiddleGrey,
                        textAlign = TextAlign.End)
                }
            }
        }
    }
}

/** "+3.3" or "−0.4": a change in glucose, in the chosen unit. */
private fun riseText(unit: com.this_way_up.rabbit.settings.GlucoseUnit, mmol: Double): String =
    (if (mmol < 0) "−" else "+") + unit.format(abs(mmol))

/** "30 min before", "45 min after": a point's time relative to the meal. */
@Composable
private fun offsetText(minutes: Float): String {
    val m = abs(minutes).roundToInt()
    val span = durationText(Duration.ofMinutes(m.toLong())).resolve()
    return stringResource(if (minutes < 0) R.string.food_offset_before else R.string.food_offset_after, span)
}

/** The Heart Rate card's two views. */
private enum class HeartView(@StringRes val label: Int) { READINGS(R.string.heart_view_readings), RANGES(R.string.heart_view_ranges) }

/**
 * Heart rate: the line of readings, or (with the Ranges toggle) rounded bars from each bucket's lowest to highest
 * reading: 5-minute buckets for 3 hours, 30-minute for 24 hours and a day each for 7 days. Selecting a bar shows its
 * minimum, maximum and average below.
 */
@Composable
private fun HeartRateCard(state: InsightsState, onSelectWindow: (HeartRateWindow) -> Unit, modifier: Modifier) {
    val zone = ZoneId.systemDefault()
    val time = remember { DateTimeFormatter.ofPattern("HH:mm") }
    val weekday = remember { DateTimeFormatter.ofPattern("EEE", Locale.getDefault()) }
    val dayFormat = remember { DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()) }
    val series = state.heartRate
    val points = series?.points.orEmpty()
    val ranges = series?.ranges.orEmpty()
    val uiPrefs = UiPreferences.getInstance(LocalContext.current)
    var view by remember { mutableStateOf(uiPrefs.get(UiPreferences.HEART_RATE_VIEW, HeartView.READINGS)) }
    // The selected point or bar; the latest by default, and reset when the window or data changes.
    var selected by remember(series) { mutableStateOf<Int?>(null) }
    var selectedRange by remember(series) { mutableStateOf<Int?>(null) }
    val shown = (selected ?: points.lastIndex).takeIf { it in points.indices }
    val shownRange = (selectedRange ?: ranges.indexOfLast { it.average != null }).takeIf { it in ranges.indices && ranges[it].average != null }

    MetricCard(Icons.Heart, stringResource(R.string.heart_rate_title), stringResource(R.string.heart_rate_subtitle), modifier) {
        Figure(state.latestResting?.toString() ?: "—", stringResource(R.string.heart_rate_resting_caption), unit = stringResource(R.string.unit_bpm),
            modifier = Modifier.padding(vertical = 10.dp))
        SegmentedControl(HeartRateWindow.entries, state.heartRateWindow, { stringResource(it.label) }, onSelectWindow)
        SegmentedControl(HeartView.entries, view, { stringResource(if (it == HeartView.RANGES) state.heartRateWindow.rangeLabel else it.label) },
            { view = it; uiPrefs.put(UiPreferences.HEART_RATE_VIEW, it) })

        val revealKey = listOf(LocalPageEnterKey.current, state.range, state.heartRateWindow, view)
        if (series == null || points.isEmpty()) {
            EmptyChart(stringResource(R.string.heart_rate_empty), 258.dp)
        } else if (view == HeartView.READINGS) {
            val spanMillis = Duration.between(series.start, series.end).toMillis().toFloat()
            val chartPoints = points.map { Duration.between(series.start, it.time).toMillis() / spanMillis to it.beatsPerMinute.toFloat() }
            val labels = if (state.heartRateWindow != HeartRateWindow.WEEK) {
                // Four times a third of the span apart: every hour for 3 hours, every 8 hours for 24.
                val step = Duration.between(series.start, series.end).dividedBy(3)
                (0..3).map { i -> i / 3f to time.format(series.start.plus(step.multipliedBy(i.toLong())).coerceAtMost(series.end).atZone(zone)) }
            } else {
                (0..6).map { i -> (i + 0.5f) / 7f to weekday.format(series.start.plus(Duration.ofDays(i.toLong())).atZone(zone)) }
            }
            val axis = ChartAxis.nice((series.minimum ?: 60L).toFloat(), (series.maximum ?: 100L).toFloat())
            ChartPanel {
                LineChart(chartPoints, labels, axis, { it.roundToInt().toString() }, Modifier.height(218.dp),
                    selected = shown, onSelect = { selected = it },
                    revealKey = revealKey, revealDelay = 0)
            }
        } else {
            val axis = ChartAxis.nice((series.minimum ?: 60L).toFloat(), (series.maximum ?: 100L).toFloat())
            // About four labels: every hour for 3 hours, every 8 hours for 24, each day for 7 days.
            val every = if (state.heartRateWindow == HeartRateWindow.WEEK) 1 else (ranges.size / 3).coerceAtLeast(1)
            val labels = ranges.mapIndexed { i, r ->
                when {
                    state.heartRateWindow == HeartRateWindow.WEEK -> weekday.format(r.start.atZone(zone))
                    i % every == 0 -> time.format(r.start.atZone(zone))
                    else -> ""
                }
            }
            ChartPanel {
                RangeBarChart(
                    ranges.map { r -> if (r.minimum != null && r.maximum != null) r.minimum.toFloat() to r.maximum.toFloat() else null },
                    ranges.map { it.average?.toFloat() },
                    labels, axis, { it.roundToInt().toString() }, Modifier.height(218.dp),
                    selected = shownRange, onSelect = { selectedRange = it },
                    revealKey = revealKey, revealDelay = 0,
                )
            }
        }

        if (view == HeartView.RANGES && series != null && points.isNotEmpty()) {
            val range = shownRange?.let { ranges[it] }
            Summary(
                range?.let {
                    if (state.heartRateWindow == HeartRateWindow.WEEK) dayFormat.format(it.start.atZone(zone))
                    else stringResource(R.string.insights_time_range, time.format(it.start.atZone(zone)), time.format(it.end.atZone(zone)))
                } ?: dayLabel(state.today),
                stringResource(range?.average?.let { R.string.heart_rate_average } ?: R.string.heart_rate_value, range?.average?.toString() ?: "—"),
                listOf(
                    (range?.minimum?.toString() ?: "—") to stringResource(R.string.summary_minimum),
                    (range?.maximum?.toString() ?: "—") to stringResource(R.string.summary_maximum),
                    (range?.average?.toString() ?: "—") to stringResource(R.string.summary_average),
                ),
            )
        } else {
            val point = shown?.let { points[it] }
            Summary(
                point?.let {
                    if (state.heartRateWindow != HeartRateWindow.WEEK) time.format(it.time.atZone(zone))
                    else "${weekday.format(it.time.atZone(zone))} ${time.format(it.time.atZone(zone))}"
                } ?: dayLabel(state.today),
                stringResource(R.string.heart_rate_value, point?.beatsPerMinute?.toString() ?: "—"),
                listOf(
                    (series?.minimum?.toString() ?: "—") to stringResource(R.string.summary_minimum),
                    (series?.maximum?.toString() ?: "—") to stringResource(R.string.summary_maximum),
                    (state.latestResting?.toString() ?: "—") to stringResource(R.string.summary_resting),
                ),
            )
        }
    }
}

@Composable
private fun SleepCard(state: InsightsState, modifier: Modifier) {
    var selected by remember(state.range, state.days) { mutableStateOf<Int?>(null) }
    val shown = selected ?: state.days.indexOfLast { it.sleep != null }.takeIf { it >= 0 }
    val res = LocalResources.current
    MetricCard(Icons.Sleep, stringResource(R.string.sleep_title), stringResource(R.string.sleep_subtitle), modifier) {
        Figure(state.averageSleep?.let { durationText(it).resolve() } ?: "—", stringResource(R.string.sleep_average))
        if (state.days.none { it.sleep != null }) {
            EmptyChart(stringResource(R.string.sleep_empty), 270.dp)
        } else {
            val bars = state.days.map { day ->
                val s = day.sleep
                if (s == null) emptyList() else listOf(
                    BarSegment(hours(s.deep), RabbitColors.BackgroundPrimary),
                    BarSegment(hours(s.light), RabbitColors.ForegroundMiddleGrey),
                    BarSegment(hours(s.rem), RabbitColors.AccentPrimary),
                    BarSegment(hours(s.awake), RabbitColors.AccentSecondary),
                )
            }
            val longest = bars.maxOf { stack -> stack.sumOf { it.value.toDouble() } }.toFloat()
            val axis = ChartAxis.nice(0f, maxOf(longest, 1f), intervals = 3)
            ChartPanel(padding = PaddingValues(horizontal = 21.dp, vertical = 20.dp)) {
                BarChart(bars, dayLabels(state.days.map { it.date }), axis, { res.getString(R.string.axis_hours, it.roundToInt()) }, Modifier.height(230.dp),
                    selected = shown, onSelect = { selected = it }, selection = BarSelection.Fade,
                    revealKey = listOf(LocalPageEnterKey.current, state.range), revealDelay = RabbitMotion.CHART_STAGGER)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            ChartKey(RabbitColors.BackgroundPrimary, stringResource(R.string.sleep_stage_deep))
            ChartKey(RabbitColors.ForegroundMiddleGrey, stringResource(R.string.sleep_stage_light))
            ChartKey(RabbitColors.AccentPrimary, stringResource(R.string.sleep_stage_rem))
            ChartKey(RabbitColors.AccentSecondary, stringResource(R.string.sleep_stage_awake))
        }
        val night = shown?.let { state.days.getOrNull(it) }
        val sleep = night?.sleep
        Summary(
            night?.let { dayLabel(it.date) } ?: dayLabel(state.today),
            sleep?.let { stringResource(R.string.sleep_asleep, durationText(it.asleep).resolve()) } ?: stringResource(R.string.sleep_none),
            listOf(
                (sleep?.let { durationText(it.deep).resolve() } ?: "—") to stringResource(R.string.sleep_stage_deep),
                (sleep?.let { durationText(it.rem).resolve() } ?: "—") to stringResource(R.string.sleep_stage_rem),
                (sleep?.let { durationText(it.awake).resolve() } ?: "—") to stringResource(R.string.sleep_stage_awake),
            ),
        )
    }
}

/** A key from the design: an 11 dp dot and its label in a light grey outline. */
@Composable
private fun ChartKey(color: Color, label: String) {
    Row(
        Modifier
            .border(1.dp, RabbitColors.BackgroundMiddleGrey, RabbitShapes.Small)
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(11.dp)
                .clip(RabbitShapes.Pill)
                .background(color),
        )
        Text(label, style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary)
    }
}

@Composable
private fun ActivityCard(state: InsightsState, modifier: Modifier) {
    val numbers = NumberFormat.getIntegerInstance()
    var selected by remember(state.range, state.days) { mutableStateOf<Int?>(null) }
    val shown = selected ?: state.days.indexOfLast { it.steps != null }.takeIf { it >= 0 }
    val res = LocalResources.current
    MetricCard(Icons.Exercise, stringResource(R.string.activity_title), stringResource(R.string.activity_subtitle), modifier) {
        Figure(state.averageSteps?.let { shortSteps(res, it) } ?: "—", stringResource(R.string.activity_average))
        if (state.days.all { it.steps == null }) {
            EmptyChart(stringResource(R.string.activity_empty), 235.dp)
        } else {
            val bars = state.days.map { day -> listOfNotNull(day.steps?.let { BarSegment(it.toFloat(), RabbitColors.BackgroundPrimary) }) }
            val most = state.days.maxOf { it.steps ?: 0L }.toFloat()
            val axis = ChartAxis.nice(0f, maxOf(most, state.stepGoal.toFloat()))
            // Extra room above the top tick, as in the design.
            ChartPanel(padding = PaddingValues(horizontal = 23.dp, vertical = 10.dp)) {
                BarChart(bars, dayLabels(state.days.map { it.date }), axis, { shortAxisSteps(res, it) }, Modifier.height(215.dp),
                    selected = shown, onSelect = { selected = it }, selection = BarSelection.Grey,
                    goal = state.stepGoal.toFloat(), headroom = 40.dp,
                    revealKey = listOf(LocalPageEnterKey.current, state.range), revealDelay = 2 * RabbitMotion.CHART_STAGGER)
            }
        }
        val day = shown?.let { state.days.getOrNull(it) }
        Summary(
            day?.let { dayLabel(it.date) } ?: dayLabel(state.today),
            stringResource(R.string.activity_steps_value, day?.steps?.let { numbers.format(it) } ?: "—"),
            listOf(
                (state.totalSteps?.let { numbers.format(it) } ?: "—") to stringResource(R.string.activity_period_total),
                stringResource(R.string.insights_fraction, state.daysAtGoal, state.days.size) to stringResource(R.string.summary_days_at_goal),
                shortSteps(res, state.stepGoal) to stringResource(R.string.summary_daily_goal),
            ),
        )
    }
}

/** The Exercise card's bar and key colours, per group. */
private val ExerciseCategory.colour: Color
    get() = when (this) {
        ExerciseCategory.WALKING -> RabbitColors.ForegroundDarkGrey
        ExerciseCategory.RUNNING -> RabbitColors.BackgroundPrimary
        ExerciseCategory.CYCLING -> RabbitColors.ForegroundMiddleGrey
        ExerciseCategory.SWIMMING -> RabbitColors.AccentSecondary
        ExerciseCategory.STRENGTH -> RabbitColors.AccentPrimary
        ExerciseCategory.OTHER -> RabbitColors.ForegroundLightGrey
    }

/**
 * Exercise sessions by day: minutes stacked by group, the selected day's workouts with
 * their distance and calories, and how many days had any. Logged Activity entries count as "Other".
 */
@Composable
private fun ExerciseCard(state: InsightsState, onLog: () -> Unit, modifier: Modifier) {
    val zone = ZoneId.systemDefault()
    val time = remember { DateTimeFormatter.ofPattern("H:mm") }
    val days = state.activityDays
    val workouts = days.flatMap { it.workouts }
    var selected by remember(state.range, days) { mutableStateOf<Int?>(null) }
    val shown = (selected ?: days.lastIndex).takeIf { it in days.indices }
    val totalMinutes = workouts.sumOf { it.minutes }
    val res = LocalResources.current
    MetricCard(Icons.Exercise, stringResource(R.string.exercise_title), stringResource(R.string.exercise_subtitle), modifier, onLog = onLog) {
        Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
            Figure(durationText(Duration.ofMinutes(totalMinutes)).resolve(), stringResource(R.string.exercise_total))
            Figure(workouts.size.toString(), stringResource(R.string.exercise_sessions_caption), small = true)
        }
        if (workouts.isEmpty()) {
            EmptyChart(stringResource(R.string.exercise_empty), 235.dp)
        } else {
            val bars = days.map { day ->
                ExerciseCategory.entries.mapNotNull { category ->
                    day.workouts.filter { it.category == category }.sumOf { it.minutes }
                        .takeIf { it > 0 }?.let { BarSegment(it.toFloat(), category.colour) }
                }
            }
            val most = days.maxOf { it.exerciseMinutes }.toFloat()
            val axis = ChartAxis.nice(0f, maxOf(most, 60f))
            ChartPanel(padding = PaddingValues(horizontal = 21.dp, vertical = 20.dp)) {
                BarChart(bars, dayLabels(days.map { it.date }), axis, { res.getString(R.string.duration_minutes, it.roundToInt()) }, Modifier.height(215.dp),
                    selected = shown, onSelect = { selected = it }, selection = BarSelection.Fade, markEmpty = true,
                    revealKey = listOf(LocalPageEnterKey.current, state.range), revealDelay = 3 * RabbitMotion.CHART_STAGGER)
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (category in ExerciseCategory.entries) ChartKey(category.colour, stringResource(category.label))
        }
        val day = shown?.let { days[it] }
        val dayWorkouts = day?.workouts.orEmpty()
        Summary(
            day?.let { dayLabel(it.date) } ?: dayLabel(state.today),
            if (dayWorkouts.isEmpty()) stringResource(R.string.exercise_none)
            else stringResource(R.string.exercise_day_summary, stringResource(R.string.exercise_minutes, day!!.exerciseMinutes.toString()),
                pluralStringResource(R.plurals.exercise_sessions, dayWorkouts.size, dayWorkouts.size)),
            figures = listOf(
                stringResource(R.string.insights_fraction, days.count { it.workouts.isNotEmpty() }, days.size) to stringResource(R.string.exercise_days_with),
                (workouts.mapNotNull { it.meters }.takeIf { it.isNotEmpty() }?.sum()?.let { distanceText(it).resolve() } ?: "—") to stringResource(R.string.exercise_distance),
                (workouts.mapNotNull { it.kilocalories }.takeIf { it.isNotEmpty() }?.sum()?.let { energyText(it).resolve() } ?: "—") to stringResource(R.string.exercise_calories),
            ),
            rows = dayWorkouts.map { w ->
                w.label.resolve() + UiText.SEPARATOR + time.format(w.start.atZone(zone)) to
                    listOfNotNull(stringResource(R.string.exercise_minutes, w.minutes.toString()),
                        w.meters?.let { distanceText(it).resolve() }, w.kilocalories?.let { energyText(it).resolve() })
                        .joinToString(UiText.SEPARATOR)
            },
        )
        CardNote(stringResource(R.string.exercise_note))
    }
}

/**
 * Water by day: bars against your daily goal (Settings → Water Goal), the selected day's
 * drinks, and how many days had any. Drinks from Health Connect (e.g. a smart bottle) and logged Water both count.
 */
@Composable
private fun WaterCard(state: InsightsState, onLog: () -> Unit, modifier: Modifier) {
    val zone = ZoneId.systemDefault()
    val time = remember { DateTimeFormatter.ofPattern("H:mm") }
    val numbers = NumberFormat.getIntegerInstance()
    val days = state.activityDays
    val drinks = days.flatMap { it.drinks }
    val loggedDays = days.filter { it.drinks.isNotEmpty() }
    var selected by remember(state.range, days) { mutableStateOf<Int?>(null) }
    val shown = (selected ?: days.lastIndex).takeIf { it in days.indices }
    val goal = state.waterGoal
    val res = LocalResources.current
    MetricCard(Icons.Water, stringResource(R.string.water_title), stringResource(R.string.water_subtitle), modifier, onLog = onLog) {
        Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
            Figure(
                loggedDays.takeIf { it.isNotEmpty() }?.let { numbers.format(Math.round(it.sumOf { d -> d.waterMilliliters } / it.size)) } ?: "—",
                stringResource(R.string.water_average), unit = stringResource(R.string.unit_ml),
            )
            Figure(drinks.size.toString(), stringResource(R.string.water_entries), small = true)
        }
        if (drinks.isEmpty()) {
            EmptyChart(stringResource(R.string.water_empty), 235.dp)
        } else {
            val bars = days.map { day -> listOfNotNull(day.waterMilliliters.takeIf { it > 0 }?.let { BarSegment(it.toFloat(), RabbitColors.BackgroundPrimary) }) }
            val most = days.maxOf { it.waterMilliliters }.toFloat()
            val axis = ChartAxis.nice(0f, maxOf(most, goal.toFloat(), 1_000f))
            ChartPanel(padding = PaddingValues(horizontal = 23.dp, vertical = 10.dp)) {
                BarChart(bars, dayLabels(days.map { it.date }), axis, { shortVolume(res, it) }, Modifier.height(215.dp),
                    selected = shown, onSelect = { selected = it }, selection = BarSelection.Fade, markEmpty = true,
                    goal = goal.toFloat(), headroom = 40.dp,
                    revealKey = listOf(LocalPageEnterKey.current, state.range), revealDelay = 4 * RabbitMotion.CHART_STAGGER)
            }
        }
        val day = shown?.let { days[it] }
        val dayDrinks = day?.drinks.orEmpty()
        Summary(
            day?.let { dayLabel(it.date) } ?: dayLabel(state.today),
            if (dayDrinks.isEmpty()) stringResource(R.string.water_none)
            else stringResource(R.string.water_recorded, numbers.format(Math.round(day!!.waterMilliliters))),
            figures = listOf(
                stringResource(R.string.insights_fraction, loggedDays.size, days.size) to stringResource(R.string.water_days_with),
                days.count { it.waterMilliliters >= goal }.toString() to stringResource(R.string.summary_days_at_goal),
                shortVolume(res, goal.toFloat()) to stringResource(R.string.summary_daily_goal),
            ),
            // A smart bottle can record many sips, so only the latest eight are listed.
            rows = dayDrinks.takeLast(8).reversed().map { d ->
                time.format(d.time.atZone(zone)) to
                    stringResource(if (d.logged) R.string.water_drink_logged else R.string.water_drink, numbers.format(Math.round(d.milliliters)))
            } + if (dayDrinks.size > 8) listOf(stringResource(R.string.water_earlier, dayDrinks.size - 8) to "") else emptyList(),
        )
        CardNote(stringResource(R.string.water_note))
    }
}

/** A card's small grey footnote. */
@Composable
private fun CardNote(text: String) {
    Text(text, style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.padding(horizontal = 10.dp))
}

/** Water axis and goal labels: "500", "1.5L", "2L". */
private fun shortVolume(res: Resources, milliliters: Float): String =
    if (milliliters < 1_000f) milliliters.roundToInt().toString()
    else res.getString(R.string.volume_litres,
        if (milliliters % 1_000f == 0f) (milliliters / 1_000f).roundToInt().toString()
        else String.format(Locale.getDefault(), "%.1f", milliliters / 1_000f))

/** Ketone readings logged from the sheet, as separate dots over the range (gaps mean no reading). */
@Composable
private fun KetonesCard(state: InsightsState, onLog: () -> Unit, modifier: Modifier) {
    val events = state.events
    val readings = events.ketones
    // The selected reading; the latest by default.
    var selected by remember(readings) { mutableStateOf<Int?>(null) }
    val shown = (selected ?: readings.lastIndex).takeIf { it in readings.indices }
    MetricCard(Icons.Ketones, stringResource(R.string.ketones_title), stringResource(R.string.ketones_subtitle), modifier, onLog = onLog) {
        Figure(readings.size.toString(), stringResource(R.string.ketones_count))
        if (readings.isEmpty()) {
            EmptyChart(stringResource(R.string.ketones_empty), 260.dp)
        } else {
            val span = Duration.between(events.start, events.end).toMillis().toFloat().coerceAtLeast(1f)
            val points = readings.map { Duration.between(events.start, it.time).toMillis() / span to it.value.toFloat() }
            val axis = ChartAxis.nice(0f, maxOf(readings.maxOf { it.value }.toFloat(), 0.6f))
            ChartPanel {
                LineChart(points, periodLabels(events, stringResource(R.string.chart_axis_now)), axis, { String.format(Locale.getDefault(), "%.1f", it) }, Modifier.height(218.dp),
                    selected = shown, onSelect = { selected = it }, dots = true,
                    revealKey = listOf(LocalPageEnterKey.current, state.range), revealDelay = 3 * RabbitMotion.CHART_STAGGER)
            }
        }
        val reading = shown?.let { readings[it] }
        Summary(
            reading?.let { momentLabel(it.time) } ?: dayLabel(state.today),
            stringResource(R.string.timeline_ketones_value, reading?.let { ketoneText(it.value) } ?: "—"),
            listOf(
                (readings.minOfOrNull { it.value }?.let(::ketoneText) ?: "—") to stringResource(R.string.summary_lowest),
                (readings.maxOfOrNull { it.value }?.let(::ketoneText) ?: "—") to stringResource(R.string.summary_highest),
                (events.latestKetone?.let { ketoneText(it.value) } ?: "—") to stringResource(R.string.summary_latest),
            ),
        )
    }
}

/** Mood check-ins from the sheet: how often each mood came up in the range, and the latest one with its note. */
@Composable
private fun MoodCard(state: InsightsState, onLog: () -> Unit, modifier: Modifier) {
    val moods = state.events.moods
    MetricCard(Icons.MoodCalm, stringResource(R.string.mood_title), stringResource(R.string.mood_subtitle), modifier, onLog = onLog) {
        Figure(moods.size.toString(), stringResource(R.string.mood_count))
        if (moods.isEmpty()) {
            EmptyChart(stringResource(R.string.mood_empty), 260.dp)
        } else {
            ChartPanel {
                MoodBreakdown(state.events.moodCounts, revealKey = listOf(LocalPageEnterKey.current, state.range))
            }
        }
        val latest = moods.lastOrNull()
        Summary(
            latest?.let { momentLabel(it.time) } ?: dayLabel(state.today),
            latest?.mood?.label?.let { stringResource(it) } ?: stringResource(R.string.mood_none),
            note = latest?.note,
        )
    }
}

/** One row per mood, most to least positive: its icon and name, a bar for its share, and the count. */
@Composable
private fun MoodBreakdown(counts: Map<Mood, Int>, revealKey: Any?) {
    // The bars grow in from the left as the chart reveals; only their drawing reads the animation.
    val reveal = rememberChartReveal(revealKey, 4 * RabbitMotion.CHART_STAGGER)
    val most = (counts.values.maxOrNull() ?: 0).coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (mood in Mood.entries) {
            val count = counts[mood] ?: 0
            val name = stringResource(mood.label)
            val description = stringResource(R.string.mood_count_description, name, count)
            Row(
                Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { contentDescription = description },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(mood.icon, contentDescription = null, modifier = Modifier.size(20.dp),
                    tint = if (count > 0) RabbitColors.ForegroundSecondary else RabbitColors.ForegroundMiddleGrey)
                Text(name, style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary, modifier = Modifier.width(76.dp))
                Box(
                    Modifier
                        .weight(1f)
                        .height(10.dp)
                        .drawBehind {
                            val corner = CornerRadius(size.height / 2f)
                            drawRoundRect(RabbitColors.ForegroundLightGrey, cornerRadius = corner)
                            val width = size.width * count / most * reveal.value
                            if (count > 0 && width > 0f) {
                                drawRoundRect(RabbitColors.BackgroundPrimary, size = Size(maxOf(width, size.height), size.height), cornerRadius = corner)
                            }
                        },
                )
                Text(count.toString(), style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary,
                    textAlign = TextAlign.End, modifier = Modifier.width(24.dp))
            }
        }
    }
}

/** Illness periods from the sheet: a track across the range with a band for each period, then the latest ones. */
@Composable
private fun IllnessCard(state: InsightsState, onLog: () -> Unit, modifier: Modifier) {
    val events = state.events
    val episodes = events.illness
    MetricCard(Icons.Illness, stringResource(R.string.illness_title), stringResource(R.string.illness_subtitle), modifier, onLog = onLog) {
        Figure(episodes.size.toString(), stringResource(R.string.illness_count))
        if (episodes.isEmpty()) {
            EmptyChart(stringResource(R.string.illness_empty), 200.dp)
        } else {
            ChartPanel {
                IllnessTrack(events, revealKey = listOf(LocalPageEnterKey.current, state.range))
                // The latest three, newest first.
                for (episode in episodes.asReversed().take(3)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(episodeDates(episode), style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary,
                            modifier = Modifier.weight(1f))
                        Text(spanText(episode.duration(events.end)).resolve(), style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey)
                    }
                }
            }
        }
        val latest = episodes.lastOrNull()
        Summary(
            latest?.let { if (it.end == null) stringResource(R.string.illness_active_since, momentLabel(it.start))
                else stringResource(R.string.illness_resolved_on, momentLabel(it.end)) } ?: dayLabel(state.today),
            latest?.let { spanText(it.duration(events.end)).resolve() } ?: stringResource(R.string.illness_none),
            note = latest?.note,
        )
    }
}

/**
 * The range as a grey track, with a band for each illness period: dark grey once resolved, black while active.
 * The bands grow in from their start as the chart reveals. Dates sit under the ends.
 */
@Composable
private fun IllnessTrack(events: EventInsights, revealKey: Any?) {
    val reveal = rememberChartReveal(revealKey, 5 * RabbitMotion.CHART_STAGGER)
    val span = Duration.between(events.start, events.end).toMillis().toFloat().coerceAtLeast(1f)
    fun fraction(time: Instant) = (Duration.between(events.start, time).toMillis() / span).coerceIn(0f, 1f)
    val bands = events.illness.map { Triple(fraction(it.start), fraction(it.end ?: events.end), it.end == null) }
    val description = pluralStringResource(R.plurals.illness_periods_description, events.illness.size, events.illness.size)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(14.dp)
                .semantics { contentDescription = description }
                .drawBehind {
                    val corner = CornerRadius(size.height / 2f)
                    drawRoundRect(RabbitColors.ForegroundLightGrey, cornerRadius = corner)
                    for ((from, to, active) in bands) {
                        // At least a dot wide, so a short period still shows.
                        val width = maxOf(size.width * (to - from), size.height) * reveal.value
                        if (width <= 0f) continue
                        val left = (size.width * from).coerceAtMost(size.width - width)
                        drawRoundRect(
                            if (active) RabbitColors.BackgroundPrimary else RabbitColors.ForegroundDarkGrey,
                            topLeft = Offset(left, 0f),
                            size = Size(width, size.height),
                            cornerRadius = corner,
                        )
                    }
                },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(shortDate(events.start), style = RabbitType.Axis, color = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.chart_axis_now), style = RabbitType.Axis, color = RabbitColors.ForegroundMiddleGrey)
        }
    }
}

/** "12 Oct – 14 Oct", or "14 Oct – now" while active. */
@Composable
private fun episodeDates(episode: IllnessEpisode): String =
    stringResource(R.string.illness_dates, shortDate(episode.start), episode.end?.let(::shortDate) ?: stringResource(R.string.illness_dates_now))

/** "14 Oct". */
private fun shortDate(time: Instant): String =
    DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()).format(time.atZone(ZoneId.systemDefault()))

/** "Thu 15 Oct, 8:30": when a reading or check-in was logged. */
private fun momentLabel(time: Instant): String =
    DateTimeFormatter.ofPattern("EEE d MMM, H:mm", Locale.getDefault()).format(time.atZone(ZoneId.systemDefault()))

/** X labels for a chart spanning the range: its first date, the middle, and "Now". */
private fun periodLabels(events: EventInsights, now: String): List<Pair<Float, String>> {
    val mid = events.start.plus(Duration.between(events.start, events.end).dividedBy(2))
    return listOf(0f to shortDate(events.start), 0.5f to shortDate(mid), 1f to now)
}

/** The design's Back to Top: a 64 dp black circle with the up arrow. A thin outline keeps it visible on black. */
@Composable
private fun BackToTop(onClick: () -> Unit) {
    Box(
        Modifier
            .size(64.dp)
            .clip(RabbitShapes.Pill)
            .background(RabbitColors.BackgroundPrimary)
            .border(1.dp, RabbitColors.ForegroundDarkGrey, RabbitShapes.Pill)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.back_to_top), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Up, contentDescription = stringResource(R.string.back_to_top), tint = RabbitColors.ForegroundPrimary, modifier = Modifier.size(40.dp))
    }
}

/**
 * Scrolls to [target] on the motion curve, taking longer the further it goes: 500 ms for a short hop up to
 * 1,000 ms for the length of the page, so jumping to a card reads as travel rather than a jump.
 */
private suspend fun ScrollState.smoothScrollTo(target: Int, density: Float) {
    val distanceDp = kotlin.math.abs(target - value) / density
    val duration = (500 + distanceDp * 0.25f).roundToInt().coerceIn(RabbitMotion.SCROLL_MIN, RabbitMotion.SCROLL_MAX)
    animateScrollTo(target, tween(duration, easing = RabbitMotion.ContentEase))
}

/** "Thursday, 15 October." */
private fun dayLabel(date: LocalDate): String = dateText(date)

/** Weekday initials for a week; for longer ranges, the first, middle and last dates. */
private fun dayLabels(dates: List<LocalDate>): List<String> {
    if (dates.size <= 7) return dates.map { it.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault()) }
    val format = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
    return dates.mapIndexed { i, d -> if (i == 0 || i == dates.lastIndex || i == dates.lastIndex / 2) format.format(d) else "" }
}

private fun hours(duration: Duration) = duration.toMinutes() / 60f

/** Step axis labels: "0", "5k", "10k". */
private fun shortAxisSteps(res: Resources, value: Float): String =
    if (value < 1_000f) value.roundToInt().toString()
    else res.getString(R.string.number_thousands,
        if (value % 1_000f == 0f) (value / 1_000f).roundToInt().toString()
        else String.format(Locale.getDefault(), "%.1f", value / 1_000f))

/** "8.4k" from 8,432; plain numbers under 1,000. */
private fun shortSteps(res: Resources, steps: Long): String =
    if (steps < 1_000) steps.toString()
    else res.getString(R.string.number_thousands, String.format(Locale.getDefault(), "%.1f", steps / 1_000.0))
