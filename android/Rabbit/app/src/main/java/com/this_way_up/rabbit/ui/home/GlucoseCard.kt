package com.this_way_up.rabbit.ui.home

import com.this_way_up.rabbit.events.TimelineEvent
import com.this_way_up.rabbit.pump.untilText
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.health.glucose.GlucosePrediction
import com.this_way_up.rabbit.health.glucose.GlucoseReading
import com.this_way_up.rabbit.health.glucose.GlucoseTrend
import com.this_way_up.rabbit.ui.components.CardHeader
import com.this_way_up.rabbit.ui.components.SegmentedControl
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.settings.LocalAppSettings
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.text
import com.this_way_up.rabbit.text.plural

/**
 * The Latest Glucose card from the Figma Home frame: label and arrow to Insights' Glucose Trends, the latest value,
 * its age and trend, the timescale, the graph and its key. 20 dp padding and 20 dp between items.
 *
 * The label, value and unit boxes run from the capitals' top to the baseline (see RabbitType), so the spacers
 * around them are the gaps you see.
 */
@Composable
fun GlucoseCard(
    latest: GlucoseReading?,
    readings: List<GlucoseReading>,
    predictions: List<GlucosePrediction>,
    trend: GlucoseTrend?,
    window: GlucoseWindow,
    now: Instant,
    onSelectWindow: (GlucoseWindow) -> Unit,
    markers: List<TimelineEvent> = emptyList(),
    periods: List<GlucoseChartPeriod> = emptyList(),
    /** With an insulin pump: how far its data reaches, shown under the key. */
    pumpDataUntil: Instant? = null,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(LocalContentColor provides RabbitColors.ForegroundSecondary) {
        Column(
            modifier
                .fillMaxWidth()
                .clip(RabbitShapes.Card)
                .background(RabbitColors.BackgroundSecondary)
                .padding(20.dp),
        ) {
            CardHeader(stringResource(R.string.glucose_latest), onOpen = onOpenDetails, openLabel = stringResource(R.string.glucose_open_trends))

            // The header row ends 10 dp above the digits' top.
            Spacer(Modifier.height(10.dp))

            val unit = LocalAppSettings.current.glucoseUnit
            Row {
                Text(
                    latest?.let { unit.format(it.mmolPerLitre) } ?: "—",
                    style = RabbitType.GlucoseValue,
                    color = RabbitColors.ForegroundSecondary,
                    modifier = Modifier.alignByBaseline(),
                )
                // In the design the unit follows the value directly; this is the last digit's letter spacing.
                Spacer(Modifier.width(5.dp))
                Text(
                    stringResource(unit.label),
                    style = RabbitType.GlucoseUnit,
                    color = RabbitColors.ForegroundMiddleGrey,
                    modifier = Modifier.alignByBaseline(),
                )
            }

            // The value's baseline to the caption row's top.
            Spacer(Modifier.height(29.dp))

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    latest?.let { ageText(it.time, now).resolve() } ?: stringResource(R.string.glucose_no_data),
                    style = RabbitType.CardCaption,
                    color = RabbitColors.ForegroundMiddleGrey,
                    modifier = Modifier.weight(1f),
                )
                if (trend != null) {
                    Icon(trend.icon, contentDescription = null, tint = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(trend.label), style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey)
                }
            }

            Spacer(Modifier.height(20.dp))
            WindowSelector(window, onSelectWindow)
            Spacer(Modifier.height(20.dp))
            GlucoseChart(
                readings,
                predictions,
                window,
                now,
                Modifier
                    .fillMaxWidth()
                    .height(306.dp),
                markers = markers,
                periods = periods,
            )
            Spacer(Modifier.height(20.dp))
            ChartKey()
            if (pumpDataUntil != null) {
                Text(
                    stringResource(R.string.pump_data_until, untilText(pumpDataUntil, now.atZone(ZoneId.systemDefault()).toLocalDate())),
                    style = RabbitType.CardCaption,
                    color = RabbitColors.ForegroundMiddleGrey,
                    modifier = Modifier.padding(horizontal = 10.dp),
                )
            }
        }
    }
}

/** The key under the graph: a solid black line for Glucose, a dashed Accent Primary line for Forecast. */
@Composable
private fun ChartKey() {
    Row(
        Modifier.padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KeyLine(RabbitColors.ForegroundSecondary, dashed = false)
        Text(stringResource(R.string.glucose_key_glucose), style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary)
        Spacer(Modifier.width(10.dp))
        KeyLine(RabbitColors.AccentPrimary, dashed = true)
        Text(stringResource(R.string.glucose_key_forecast), style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary)
    }
}

@Composable
private fun KeyLine(color: Color, dashed: Boolean) {
    Canvas(Modifier.size(width = 40.dp, height = 6.dp)) {
        drawLine(
            color,
            Offset(size.height / 2, size.height / 2),
            Offset(size.width - size.height / 2, size.height / 2),
            strokeWidth = size.height,
            cap = StrokeCap.Round,
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 10.dp.toPx())) else null,
        )
    }
}

/** The design's 42 dp timescale: four options on a light grey pill, with the sliding white highlight. */
@Composable
private fun WindowSelector(selected: GlucoseWindow, onSelect: (GlucoseWindow) -> Unit) {
    SegmentedControl(GlucoseWindow.entries, selected, { stringResource(it.label) }, onSelect)
}

private val GlucoseTrend.icon: ImageVector
    @Composable get() = when (this) {
        GlucoseTrend.RISING_FAST, GlucoseTrend.RISING -> Icons.TrendingUp
        GlucoseTrend.STEADY -> Icons.TrendingFlat
        GlucoseTrend.FALLING, GlucoseTrend.FALLING_FAST -> Icons.TrendingDown
    }

private val GlucoseTrend.label: Int
    get() = when (this) {
        GlucoseTrend.RISING_FAST -> R.string.trend_rising_fast
        GlucoseTrend.RISING -> R.string.trend_rising
        GlucoseTrend.STEADY -> R.string.trend_steady
        GlucoseTrend.FALLING -> R.string.trend_falling
        GlucoseTrend.FALLING_FAST -> R.string.trend_falling_fast
    }

internal fun ageText(time: Instant, now: Instant): UiText {
    val minutes = Duration.between(time, now).toMinutes().coerceAtLeast(0).toInt()
    return when {
        minutes < 1 -> text(R.string.glucose_age_now)
        minutes < 60 -> plural(R.plurals.glucose_age_minutes, minutes)
        else -> plural(R.plurals.glucose_age_hours, minutes / 60)
    }
}
